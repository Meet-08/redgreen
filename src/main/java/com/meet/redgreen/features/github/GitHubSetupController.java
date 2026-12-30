package com.meet.redgreen.features.github;

import com.meet.redgreen.features.auth.AuthDtos.InstallationSummary;
import com.meet.redgreen.features.auth.AuthService;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubDtos.RepositorySummary;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/github")
@RequiredArgsConstructor
public class GitHubSetupController {

    private final AppProperties properties;
    private final GitHubInstallationRepository installationRepository;
    private final GitHubUserTokenService gitHubUserTokenService;
    private final GitHubApiClient gitHubApiClient;

    @GetMapping("/setup")
    public ResponseEntity<Void> setup(
            @RequestParam(name = "installation_id", required = false) String installationId,
            @RequestParam(name = "setup_action", required = false) String setupAction
    ) {
        String target;
        if ("request".equalsIgnoreCase(setupAction)) {
            target = properties.frontendUrl() + "/setup/pending";
        } else if ("install".equalsIgnoreCase(setupAction) || "update".equalsIgnoreCase(setupAction)) {
            Long parsedId = AuthService.parsePendingInstallId(installationId);
            if (parsedId != null) {
                target = "/api/v1/auth/github/login?pending_install_id=" + parsedId;
            } else {
                target = properties.frontendUrl() + "/dashboard";
            }
        } else {
            target = properties.frontendUrl() + "/dashboard";
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(target))
                .build();
    }

    @GetMapping("/installations")
    public List<InstallationSummary> listInstallations(@AuthenticationPrincipal SessionPrincipal principal) {
        return installationRepository.findLinkedByUserId(principal.userId());
    }

    @GetMapping("/installations/{installationId}/repositories")
    public List<RepositorySummary> listRepositories(
            @AuthenticationPrincipal SessionPrincipal principal,
            @PathVariable("installationId") String installationId
    ) {
        UUID installationUuid;
        try {
            installationUuid = UUID.fromString(installationId);
        } catch (IllegalArgumentException e) {
            throw new AppException.NotFound("Installation");
        }

        InstallationRecord installation = installationRepository
                .findLinkedByUserIdAndId(principal.userId(), installationUuid)
                .orElseThrow(() -> new AppException.NotFound("Installation"));

        if (GitHubInstallationRepository.STATUS_SUSPENDED.equals(installation.status())) {
            throw new AppException.Conflict("GitHub App installation is suspended");
        }

        // Use the user's encrypted ghu_ token so GitHub enforces user-level repository permissions.
        // Never mint an unrestricted ghs_ installation token to list repositories.
        return gitHubUserTokenService.executeWithUserToken(
                principal.sessionId(),
                userToken -> gitHubApiClient.fetchUserInstallationRepositories(userToken, installation.installationId())
        ).stream()
                .map(repo -> new RepositorySummary(
                        repo.id(),
                        repo.fullName(),
                        repo.defaultBranch(),
                        repo.isPrivate(),
                        repo.canPush()
                ))
                .toList();
    }
}
