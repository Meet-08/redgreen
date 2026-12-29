package com.meet.redgreen.features.auth;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AuthDtos {

    public record OAuthContext(
            String state,
            String codeVerifier,
            Long pendingInstallId
    ) {
    }

    public record InstallationSummary(
            UUID id,
            long installationId,
            long accountId,
            String accountLogin,
            String accountType,
            String status
    ) {
    }

    public record UserProfile(
            UUID id,
            long githubUserId,
            String githubLogin,
            String displayName,
            String email,
            String avatarUrl,
            Instant lastLoginAt
    ) {
    }

    public record MeResponse(
            UserProfile user,
            List<InstallationSummary> installations
    ) {
    }
}
