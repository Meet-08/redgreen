package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.AuthService;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubDtos.WebhookPayload;
import com.meet.redgreen.features.github.GitHubDtos.WebhookRepoRef;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.util.CryptoUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubWebhookService {

    private final AppProperties properties;
    private final GitHubInstallationRepository installationRepository;
    private final GitHubInstallationJdbcRepository installationJdbcRepository;
    private final ProjectJdbcRepository projectJdbcRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public void handleWebhook(String event, String signatureHeader, byte[] rawBody) {
        if (!CryptoUtils.verifyGitHubSignature(properties.github().webhookSecret(), rawBody, signatureHeader)) {
            throw new AppException.Unauthorized();
        }

        if ("ping".equals(event)) {
            log.info("Received GitHub webhook ping");
            return;
        }

        if ((!"installation".equals(event) && !"installation_repositories".equals(event))) {
            log.debug("Ignoring unhandled GitHub webhook event={}", event);
            return;
        }

        WebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, WebhookPayload.class);
        } catch (RuntimeException e) {
            log.warn("Failed to parse GitHub webhook payload for event={}", event, e);
            throw new AppException.BadRequest("Invalid webhook payload");
        }

        if (payload == null || payload.installation() == null || payload.installation().id() <= 0) {
            log.warn("GitHub webhook event={} missing installation metadata", event);
            return;
        }

        if ("installation".equals(event)) {
            handleInstallationEvent(payload.action(), payload.installation());
        } else {
            handleInstallationRepositoriesEvent(payload);
        }
    }

    private void handleInstallationEvent(String action, GitHubInstallation installation) {
        if (action == null) {
            return;
        }
        switch (action) {
            case "created" -> upsertFromWebhook(installation, GitHubInstallationRepository.STATUS_ACTIVE);
            case "deleted" -> {
                Optional<UUID> existingUuid = installationRepository.findByInstallationId(installation.id())
                        .map(GitHubInstallationEntity::id);
                existingUuid.ifPresent(projectJdbcRepository::lockInstallationForProjects);
                Optional<InstallationRecord> deleted = upsertFromWebhook(
                        installation,
                        GitHubInstallationRepository.STATUS_DELETED
                );
                if (deleted.isEmpty()) {
                    installationRepository.updateStatusIfNotDeleted(
                            installation.id(),
                            GitHubInstallationRepository.STATUS_DELETED
                    );
                }
                Optional<UUID> installationUuid = deleted.map(InstallationRecord::id).or(() -> existingUuid);
                int deactivated = installationUuid
                        .map(uuid -> {
                            if (existingUuid.isEmpty()) {
                                projectJdbcRepository.lockInstallationForProjects(uuid);
                            }
                            return projectJdbcRepository.deactivateByInstallationId(uuid);
                        })
                        .orElse(0);
                log.info("Marked GitHub installation {} as DELETED (deactivatedProjects={})",
                        installation.id(), deactivated);
            }
            case "suspend" -> {
                int updated = installationRepository.updateStatusIfNotDeleted(
                        installation.id(),
                        GitHubInstallationRepository.STATUS_SUSPENDED
                );
                if (updated == 0) {
                    upsertFromWebhook(installation, GitHubInstallationRepository.STATUS_SUSPENDED);
                }
                log.info("Processed suspend webhook for GitHub installation {}", installation.id());
            }
            case "unsuspend" -> {
                int updated = installationRepository.updateStatusIfNotDeleted(
                        installation.id(),
                        GitHubInstallationRepository.STATUS_ACTIVE
                );
                if (updated == 0) {
                    upsertFromWebhook(installation, GitHubInstallationRepository.STATUS_ACTIVE);
                }
                log.info("Processed unsuspend webhook for GitHub installation {}", installation.id());
            }
            case "new_permissions_accepted" ->
                    log.info("Processed new_permissions_accepted for GitHub installation {}", installation.id());
            default -> log.debug("Ignoring unhandled installation action={}", action);
        }
    }

    private void handleInstallationRepositoriesEvent(WebhookPayload payload) {
        String action = payload.action();
        GitHubInstallation installation = payload.installation();
        if ("added".equals(action)) {
            String derivedStatus = installation.suspendedAt() != null
                    ? GitHubInstallationRepository.STATUS_SUSPENDED
                    : GitHubInstallationRepository.STATUS_ACTIVE;
            upsertFromWebhook(installation, derivedStatus);
        } else if ("removed".equals(action)) {
            List<Long> removedRepoIds = payload.repositoriesRemoved() == null
                    ? List.of()
                    : payload.repositoriesRemoved().stream()
                    .filter(ref -> ref != null && ref.id() > 0)
                    .map(WebhookRepoRef::id)
                    .distinct()
                    .toList();
            int deactivated = 0;
            if (!removedRepoIds.isEmpty()) {
                Optional<UUID> installationUuid = installationRepository
                        .findByInstallationId(installation.id())
                        .map(GitHubInstallationEntity::id);
                if (installationUuid.isPresent()) {
                    UUID uuid = installationUuid.get();
                    projectJdbcRepository.lockInstallationForProjects(uuid);
                    projectJdbcRepository.bumpRepoRemovalVersion(uuid);
                    deactivated = projectJdbcRepository.deactivateByInstallationIdAndRepoIds(
                            uuid,
                            removedRepoIds
                    );
                }
            }
            log.info("Processed installation_repositories.removed for GitHub installation {} (removedRepos={}, deactivatedProjects={})",
                    installation.id(), removedRepoIds.size(), deactivated);
        } else {
            log.debug("Ignoring unhandled installation_repositories action={}", action);
        }
    }

    private Optional<InstallationRecord> upsertFromWebhook(GitHubInstallation installation, String status) {
        if (installation.account() == null || installation.account().id() <= 0) {
            return Optional.empty();
        }
        String accountType = AuthService.normalizeAccountType(installation.account().type());
        String accountLogin = installation.account().login() == null ? "" : installation.account().login();
        return installationJdbcRepository.upsertInstallation(
                installation.id(),
                installation.account().id(),
                accountLogin,
                accountType,
                status
        );
    }
}
