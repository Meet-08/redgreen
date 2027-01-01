package com.meet.redgreen.features.github;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class GitHubDtos {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OAuthTokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") Long expiresIn,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("refresh_token_expires_in") Long refreshTokenExpiresIn,
            String error,
            @JsonProperty("error_description") String errorDescription
    ) {
        @Override
        public String toString() {
            return "OAuthTokenResponse[tokenType=" + tokenType
                    + ", expiresIn=" + expiresIn
                    + ", refreshTokenExpiresIn=" + refreshTokenExpiresIn
                    + ", hasAccessToken=" + (accessToken != null && !accessToken.isBlank())
                    + ", hasRefreshToken=" + (refreshToken != null && !refreshToken.isBlank())
                    + ", error=" + error + "]";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubUser(
            long id,
            String login,
            String name,
            @JsonProperty("avatar_url") String avatarUrl
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubEmail(
            String email,
            boolean primary,
            boolean verified
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubAccount(
            long id,
            String login,
            String type
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubInstallation(
            long id,
            GitHubAccount account,
            @JsonProperty("suspended_at") Instant suspendedAt
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserInstallationsResponse(
            @JsonProperty("total_count") int totalCount,
            List<GitHubInstallation> installations
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubRepositoryPermissions(
            Boolean admin,
            Boolean maintain,
            Boolean push,
            Boolean triage,
            Boolean pull
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitHubRepository(
            long id,
            @JsonProperty("full_name") String fullName,
            @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("private") boolean isPrivate,
            GitHubRepositoryPermissions permissions
    ) {
        public boolean canPush() {
            return permissions != null && Boolean.TRUE.equals(permissions.push());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InstallationRepositoriesResponse(
            @JsonProperty("total_count") int totalCount,
            List<GitHubRepository> repositories
    ) {
    }

    public record RepositorySummary(
            long githubRepoId,
            String fullName,
            String defaultBranch,
            boolean isPrivate,
            boolean canPush
    ) {
    }

    public record InstallationTokenRequest(
            @JsonProperty("repository_ids") List<Long> repositoryIds,
            Map<String, String> permissions
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InstallationTokenResponse(
            String token,
            @JsonProperty("expires_at") Instant expiresAt
    ) {
        @Override public String toString() { return "InstallationTokenResponse[redacted]"; }
    }

    public record InstallationRecord(
            UUID id,
            long installationId,
            long accountId,
            String accountLogin,
            String accountType,
            String status
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookRepoRef(
            long id,
            @JsonProperty("full_name") String fullName
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookPayload(
            String action,
            GitHubInstallation installation,
            @JsonProperty("repositories_added") List<WebhookRepoRef> repositoriesAdded,
            @JsonProperty("repositories_removed") List<WebhookRepoRef> repositoriesRemoved
    ) {
    }
}
