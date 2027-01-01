package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubDtos.InstallationTokenResponse;
import com.meet.redgreen.util.GitHubJwtUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GitHubAppService {

    private final GitHubInstallationRepository installationRepository;
    private final GitHubJwtUtils gitHubJwtUtils;
    private final GitHubApiClient gitHubApiClient;
    private final AppProperties properties;

    /**
     * Mints a short-lived ghs_ installation access token on demand.
     * Never cached, persisted, or logged so revoked/suspended installations take effect immediately.
     */
    public InstallationTokenResponse mintInstallationToken(
            UUID installationUuid,
            Long githubRepoId,
            Map<String, String> permissions
    ) {
        if (githubRepoId == null || githubRepoId <= 0) throw new AppException.BadRequest("Repository required");
        InstallationRecord installation = installationRepository.findById(installationUuid)
                .map(GitHubInstallationEntity::toRecord)
                .orElseThrow(() -> new AppException.NotFound("Installation"));
        return mintForRecord(installation, githubRepoId, permissions);
    }

    public InstallationTokenResponse mintForRecord(
            InstallationRecord installation,
            Long githubRepoId,
            Map<String, String> permissions
    ) {
        if (!GitHubInstallationRepository.STATUS_ACTIVE.equals(installation.status())) {
            throw new AppException.Conflict("GitHub App installation is " + installation.status().toLowerCase());
        }
        String appJwt = gitHubJwtUtils.createAppJwt(properties.github().appId());
        return gitHubApiClient.createInstallationAccessToken(
                appJwt,
                installation.installationId(),
                githubRepoId,
                permissions
        );
    }
}
