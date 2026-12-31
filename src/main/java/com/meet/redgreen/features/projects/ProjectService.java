package com.meet.redgreen.features.projects;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.github.GitHubApiClient;
import com.meet.redgreen.features.github.GitHubDtos.GitHubRepository;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.github.GitHubUserTokenService;
import com.meet.redgreen.features.openobserve.OtlpStreamResolverService;
import com.meet.redgreen.features.projects.ProjectDtos.CreateProjectRequest;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectCreatedResponse;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.projects.ProjectDtos.RotateKeyResponse;
import com.meet.redgreen.features.projects.ProjectJdbcRepository.LinkedInstallationState;
import com.meet.redgreen.util.CryptoUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    static final int MAX_NAME_LENGTH = 120;
    static final int MAX_SLUG_LENGTH = 80;
    static final int MAX_STREAM_LENGTH = 120;
    static final int MAX_EMAIL_LENGTH = 255;
    static final int MAX_REPO_FULL_NAME_LENGTH = 255;
    static final int MAX_DEFAULT_BRANCH_LENGTH = 120;
    static final int API_KEY_PREFIX_RANDOM_BYTES = 4; // 'rg_live_' (8) + 8 hex = 16 chars (VARCHAR(16))
    static final int API_KEY_SECRET_BYTES = 32;
    static final int SUFFIX_RANDOM_BYTES = 4; // 8 lowercase hex chars

    private static final int MAX_CREATE_ATTEMPTS = 2;
    private static final String API_KEY_PREFIX_TAG = "rg_live_";
    private static final String STREAM_PREFIX = "rg_";
    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern STREAM_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_]*$");
    private static final Pattern REPO_FULL_NAME_PATTERN = Pattern.compile("^[^/\\s]+/[^/\\s]+$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+\\.[^@\\s\\p{Cntrl}]+$");
    private static final Pattern NON_ALNUM_RUN = Pattern.compile("[^a-z0-9]+");

    private final ProjectRepository projectRepository;
    private final ProjectJdbcRepository projectJdbcRepository;
    private final GitHubInstallationRepository installationRepository;
    private final GitHubUserTokenService gitHubUserTokenService;
    private final GitHubApiClient gitHubApiClient;
    private final OtlpStreamResolverService otlpStreamResolverService;
    private final TransactionTemplate transactionTemplate;

    public ProjectCreatedResponse createProject(SessionPrincipal principal, CreateProjectRequest request) {
        if (request == null) {
            throw new AppException.BadRequest("Request body is required");
        }
        if (request.installationId() == null) {
            throw new AppException.BadRequest("installationId is required");
        }
        if (request.githubRepoId() == null || request.githubRepoId() <= 0) {
            throw new AppException.BadRequest("githubRepoId must be a positive integer");
        }

        String alertEmail = resolveAndValidateAlertEmail(request.alertEmail(), principal.email());
        String requestedSlug = validateOptionalSlug(request.slug());
        String requestedName = validateOptionalName(request.name());

        for (int attempt = 0; attempt < MAX_CREATE_ATTEMPTS; attempt++) {
            InstallationRecord installation = loadActiveLinkedInstallation(principal.userId(), request.installationId());
            long snapshotVersion = requireActiveInstallationState(principal.userId(), installation.id())
                    .repoRemovalVersion();

            GitHubRepository repo = verifyRepoPushAccess(principal, installation, request.githubRepoId());
            String repoFullName = validateRepoFullName(repo);
            String defaultBranch = validateDefaultBranch(repo);

            String name = requestedName != null ? requestedName : deriveNameFromRepo(repoFullName);
            String slug = requestedSlug != null ? requestedSlug : generateSlug(name);
            String openobserveStream = generateOpenObserveStream(name);
            GeneratedApiKey generatedKey = generateApiKey();

            ProjectCreatedResponse createdResponse = transactionTemplate.execute(status -> {
                projectJdbcRepository.lockInstallationForProjects(installation.id());
                LinkedInstallationState currentState =
                        requireActiveInstallationState(principal.userId(), installation.id());
                if (currentState.repoRemovalVersion() != snapshotVersion) {
                    return null;
                }
                if (projectRepository.existsByGithubRepoId(repo.id())) {
                    throw new AppException.Conflict("Repository is already connected as a project");
                }
                ProjectSummary created = projectJdbcRepository.insertProject(
                        slug,
                        name,
                        generatedKey.prefix(),
                        generatedKey.hash(),
                        installation.id(),
                        repo.id(),
                        repoFullName,
                        defaultBranch,
                        alertEmail,
                        openobserveStream,
                        principal.userId()
                );
                return new ProjectCreatedResponse(created, generatedKey.plaintextKey());
            });

            if (createdResponse != null) {
                ProjectSummary created = createdResponse.project();
                log.info("Created project id={} repo={} defaultBranch={} prefix={}",
                        created.id(), created.repoFullName(), created.defaultBranch(), created.apiKeyPrefix());
                return createdResponse;
            }
            log.info("Retrying project creation after concurrent repository removal for installationUuid={} repoId={}",
                    installation.id(), repo.id());
        }

        throw new AppException.Conflict("Repository access changed while connecting; please try again");
    }

    /**
     * V1 authorization: restrict listing strictly to projects created by the authenticated user.
     * Prevents users who lost org repository access from reading other team members' projects.
     */
    public List<ProjectSummary> listProjects(SessionPrincipal principal) {
        return projectJdbcRepository.findSummariesByCreatedByUserId(principal.userId());
    }

    public RotateKeyResponse rotateApiKey(SessionPrincipal principal, String rawProjectId) {
        UUID projectId = parseUuidOrNotFound(rawProjectId, "Project");
        ProjectSummary project = projectJdbcRepository
                .findSummaryByIdAndCreatedByUserId(projectId, principal.userId())
                .orElseThrow(() -> new AppException.NotFound("Project"));

        if (!project.isActive()) {
            throw new AppException.Conflict("Cannot rotate API key for an inactive project");
        }

        InstallationRecord installation =
                loadActiveLinkedInstallation(principal.userId(), project.githubInstallationId());
        verifyRepoPushAccess(principal, installation, project.githubRepoId());

        GeneratedApiKey generatedKey = generateApiKey();
        int updated = projectJdbcRepository.rotateApiKey(
                project.id(),
                principal.userId(),
                generatedKey.prefix(),
                generatedKey.hash()
        );
        if (updated == 0) {
            throw new AppException.Conflict("Cannot rotate API key for an inactive project");
        }
        otlpStreamResolverService.evictByStream(project.openobserveStream());
        log.info("Rotated API key for project id={} newPrefix={}", project.id(), generatedKey.prefix());
        return new RotateKeyResponse(project.id(), generatedKey.prefix(), generatedKey.plaintextKey());
    }

    public ProjectSummary deactivateProject(SessionPrincipal principal, String rawProjectId) {
        UUID projectId = parseUuidOrNotFound(rawProjectId, "Project");
        ProjectSummary project = projectJdbcRepository
                .findSummaryByIdAndCreatedByUserId(projectId, principal.userId())
                .orElseThrow(() -> new AppException.NotFound("Project"));

        if (!project.isActive()) {
            return project;
        }
        projectJdbcRepository.deactivateByIdAndCreatedByUserId(project.id(), principal.userId());
        otlpStreamResolverService.evictByStream(project.openobserveStream());
        log.info("Deactivated project id={} repo={}", project.id(), project.repoFullName());
        return projectJdbcRepository.findSummaryByIdAndCreatedByUserId(project.id(), principal.userId())
                .orElseThrow(() -> new AppException.NotFound("Project"));
    }

    /**
     * Permanently deletes a project owned by the caller (cascades incidents/fix_runs).
     * Requires the project to already be inactive (is_active = false).
     */
    public void deleteProject(SessionPrincipal principal, String rawProjectId) {
        UUID projectId = parseUuidOrNotFound(rawProjectId, "Project");
        ProjectSummary project = projectJdbcRepository
                .findSummaryByIdAndCreatedByUserId(projectId, principal.userId())
                .orElseThrow(() -> new AppException.NotFound("Project"));

        if (project.isActive()) {
            throw new AppException.Conflict("Deactivate the project before deleting it");
        }
        int deleted = projectJdbcRepository.deleteInactiveByIdAndCreatedByUserId(project.id(), principal.userId());
        if (deleted == 0) {
            throw new AppException.Conflict("Deactivate the project before deleting it");
        }
        otlpStreamResolverService.evictByStream(project.openobserveStream());
        log.info("Deleted inactive project id={} repo={}", project.id(), project.repoFullName());
    }

    private LinkedInstallationState requireActiveInstallationState(UUID userId, UUID installationUuid) {
        LinkedInstallationState state = projectJdbcRepository
                .findLinkedInstallationState(userId, installationUuid)
                .orElseThrow(() -> new AppException.NotFound("Installation"));
        if (GitHubInstallationRepository.STATUS_SUSPENDED.equals(state.status())) {
            throw new AppException.Conflict("GitHub App installation is suspended");
        }
        if (!GitHubInstallationRepository.STATUS_ACTIVE.equals(state.status())) {
            throw new AppException.NotFound("Installation");
        }
        return state;
    }

    private InstallationRecord loadActiveLinkedInstallation(UUID userId, UUID installationUuid) {
        InstallationRecord installation = installationRepository
                .findLinkedByUserIdAndId(userId, installationUuid)
                .orElseThrow(() -> new AppException.NotFound("Installation"));
        if (GitHubInstallationRepository.STATUS_SUSPENDED.equals(installation.status())) {
            throw new AppException.Conflict("GitHub App installation is suspended");
        }
        if (!GitHubInstallationRepository.STATUS_ACTIVE.equals(installation.status())) {
            throw new AppException.NotFound("Installation");
        }
        return installation;
    }

    /**
     * Re-verifies live via the user's decrypted ghu_ token that the user can still access
     * the installation and repository AND holds permissions.push == true.
     * Cleans up stale user_github_installations links when GitHub returns 403/404.
     */
    private GitHubRepository verifyRepoPushAccess(
            SessionPrincipal principal,
            InstallationRecord installation,
            long githubRepoId
    ) {
        List<GitHubRepository> repos;
        try {
            repos = gitHubUserTokenService.executeWithUserToken(
                    principal.sessionId(),
                    userToken -> gitHubApiClient.fetchUserInstallationRepositories(
                            userToken,
                            installation.installationId()
                    )
            );
        } catch (AppException.NotFound e) {
            installationRepository.deleteUserLink(principal.userId(), installation.id());
            log.info("Removed stale user_github_installations link userId={} installationUuid={}",
                    principal.userId(), installation.id());
            throw new AppException.NotFound("Installation");
        }

        GitHubRepository repo = repos.stream()
                .filter(r -> r.id() == githubRepoId)
                .findFirst()
                .orElseThrow(() -> new AppException.NotFound("Repository"));

        if (!repo.canPush()) {
            throw new AppException.Forbidden("Push permission on this repository is required");
        }
        return repo;
    }

    static GeneratedApiKey generateApiKey() {
        String prefix = API_KEY_PREFIX_TAG + CryptoUtils.randomHex(API_KEY_PREFIX_RANDOM_BYTES);
        String secret = CryptoUtils.randomTokenBase64Url(API_KEY_SECRET_BYTES);
        String plaintextKey = prefix + "_" + secret;
        String hash = CryptoUtils.sha256Hex(plaintextKey);
        return new GeneratedApiKey(prefix, plaintextKey, hash);
    }

    static String generateSlug(String name) {
        String suffix = CryptoUtils.randomHex(SUFFIX_RANDOM_BYTES);
        int maxBaseLen = MAX_SLUG_LENGTH - 1 - suffix.length();
        String base = normalizeIdentifier(name, "-", maxBaseLen);
        if (base.isEmpty()) {
            base = "project";
        }
        String slug = base + "-" + suffix;
        if (!SLUG_PATTERN.matcher(slug).matches()) {
            throw new IllegalStateException("Generated invalid slug");
        }
        return slug;
    }

    static String generateOpenObserveStream(String name) {
        String suffix = CryptoUtils.randomHex(SUFFIX_RANDOM_BYTES);
        int maxBaseLen = MAX_STREAM_LENGTH - STREAM_PREFIX.length() - 1 - suffix.length();
        String base = normalizeIdentifier(name, "_", maxBaseLen);
        String stream = base.isEmpty()
                ? STREAM_PREFIX + suffix
                : STREAM_PREFIX + base + "_" + suffix;
        if (!STREAM_PATTERN.matcher(stream).matches()) {
            throw new IllegalStateException("Generated invalid OpenObserve stream");
        }
        return stream;
    }

    private static String normalizeIdentifier(String input, String separator, int maxLength) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String normalized = NON_ALNUM_RUN.matcher(input.toLowerCase(Locale.ROOT)).replaceAll(separator);
        normalized = trimSeparator(normalized, separator);
        if (normalized.length() > maxLength) {
            normalized = trimSeparator(normalized.substring(0, maxLength), separator);
        }
        return normalized;
    }

    private static String trimSeparator(String value, String separator) {
        int start = 0;
        int end = value.length();
        char sep = separator.charAt(0);
        while (start < end && value.charAt(start) == sep) {
            start++;
        }
        while (end > start && value.charAt(end - 1) == sep) {
            end--;
        }
        return value.substring(start, end);
    }

    private static String validateOptionalName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return null;
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new AppException.BadRequest("name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    private static String validateOptionalSlug(String rawSlug) {
        if (rawSlug == null || rawSlug.isBlank()) {
            return null;
        }
        String trimmed = rawSlug.trim();
        if (trimmed.length() > MAX_SLUG_LENGTH || !SLUG_PATTERN.matcher(trimmed).matches()) {
            throw new AppException.BadRequest("slug must match ^[a-z0-9]+(?:-[a-z0-9]+)*$ and be at most "
                    + MAX_SLUG_LENGTH + " characters");
        }
        return trimmed;
    }

    private static String resolveAndValidateAlertEmail(String requestedEmail, String fallbackEmail) {
        String candidate = (requestedEmail != null && !requestedEmail.isBlank())
                ? requestedEmail.trim()
                : (fallbackEmail == null ? null : fallbackEmail.trim());
        if (candidate == null || candidate.isBlank()) {
            throw new AppException.BadRequest("alertEmail is required");
        }
        if (candidate.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(candidate).matches()) {
            throw new AppException.BadRequest("alertEmail must be a valid email address");
        }
        return candidate;
    }

    private static String validateRepoFullName(GitHubRepository repo) {
        String fullName = repo.fullName() == null ? null : repo.fullName().trim();
        if (fullName == null
                || fullName.length() > MAX_REPO_FULL_NAME_LENGTH
                || !REPO_FULL_NAME_PATTERN.matcher(fullName).matches()) {
            throw new AppException.Internal("GitHub repository " + repo.id() + " returned invalid full_name");
        }
        return fullName;
    }

    private static String validateDefaultBranch(GitHubRepository repo) {
        String defaultBranch = repo.defaultBranch() == null ? null : repo.defaultBranch().trim();
        if (defaultBranch == null || defaultBranch.isBlank()) {
            throw new AppException.Internal("GitHub repository " + repo.id() + " returned blank default_branch");
        }
        if (defaultBranch.length() > MAX_DEFAULT_BRANCH_LENGTH) {
            throw new AppException.BadRequest(
                    "Repository default branch must be at most " + MAX_DEFAULT_BRANCH_LENGTH + " characters");
        }
        return defaultBranch;
    }

    private static String deriveNameFromRepo(String repoFullName) {
        int slash = repoFullName.indexOf('/');
        String shortName = slash >= 0 && slash + 1 < repoFullName.length()
                ? repoFullName.substring(slash + 1)
                : repoFullName;
        return shortName.length() > MAX_NAME_LENGTH ? shortName.substring(0, MAX_NAME_LENGTH) : shortName;
    }

    private static UUID parseUuidOrNotFound(String rawId, String item) {
        try {
            return UUID.fromString(rawId);
        } catch (IllegalArgumentException e) {
            throw new AppException.NotFound(item);
        }
    }

    record GeneratedApiKey(String prefix, String plaintextKey, String hash) {
        @Override
        public String toString() {
            return "GeneratedApiKey[prefix=" + prefix + ", plaintextKey=[REDACTED], hash=[REDACTED]]";
        }
    }
}
