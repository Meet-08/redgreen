package com.meet.redgreen.features.auth;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.util.UUID;

@Table("users")
public record User(
        @Id UUID id,
        long githubUserId,
        String githubLogin,
        String displayName,
        String email,
        String avatarUrl,
        Instant lastLoginAt,
        Instant createdAt,
        Instant updatedAt
) {
    public AuthDtos.UserProfile toProfile() {
        return new AuthDtos.UserProfile(id, githubUserId, githubLogin, displayName, email, avatarUrl, lastLoginAt);
    }
}
