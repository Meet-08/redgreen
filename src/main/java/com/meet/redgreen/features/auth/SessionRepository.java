package com.meet.redgreen.features.auth;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface SessionRepository extends ListCrudRepository<UserSession, UUID> {

    @Query("""
            SELECT s.id AS session_id,
                   s.created_at AS session_created_at,
                   s.expires_at AS session_expires_at,
                   u.id AS user_id,
                   u.github_user_id,
                   u.github_login,
                   u.display_name,
                   u.email,
                   u.avatar_url,
                   u.last_login_at
            FROM user_sessions s
            JOIN users u ON u.id = s.user_id
            WHERE s.token_hash = :tokenHash
              AND s.expires_at > :now
            """)
    Optional<SessionWithUser> findActiveWithUserByTokenHash(
            @Param("tokenHash") String tokenHash,
            @Param("now") Instant now
    );

    @Modifying
    @Query("UPDATE user_sessions SET expires_at = :expiresAt WHERE id = :sessionId")
    void updateExpiry(@Param("sessionId") UUID sessionId, @Param("expiresAt") Instant expiresAt);

    record SessionWithUser(
            UUID userId,
            long githubUserId,
            String githubLogin,
            String displayName,
            String email,
            String avatarUrl,
            Instant lastLoginAt,
            UUID sessionId,
            Instant sessionCreatedAt,
            Instant sessionExpiresAt
    ) {
        public SessionPrincipal toPrincipal(SessionPrincipal.AuthMethod authMethod) {
            return new SessionPrincipal(
                    userId,
                    githubUserId,
                    githubLogin,
                    displayName,
                    email,
                    avatarUrl,
                    lastLoginAt,
                    sessionId,
                    sessionCreatedAt,
                    sessionExpiresAt,
                    authMethod
            );
        }
    }
}
