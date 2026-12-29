package com.meet.redgreen.features.auth;

import java.time.Instant;
import java.util.UUID;

public record SessionPrincipal(
        UUID userId,
        long githubUserId,
        String githubLogin,
        String displayName,
        String email,
        String avatarUrl,
        Instant lastLoginAt,
        UUID sessionId,
        Instant sessionCreatedAt,
        Instant sessionExpiresAt,
        AuthMethod authMethod
) {
    public enum AuthMethod {
        COOKIE,
        BEARER
    }
}
