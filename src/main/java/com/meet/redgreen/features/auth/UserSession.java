package com.meet.redgreen.features.auth;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.util.UUID;

@Table("user_sessions")
public record UserSession(
        @Id UUID id,
        UUID userId,
        String tokenHash,
        Instant expiresAt,
        Instant createdAt
) {
}
