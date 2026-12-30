package com.meet.redgreen.features.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * JdbcClient repository for session creation with pre-assigned UUID (required so TokenCipher
 * AAD = session_id bytes matches the persisted row) and encrypted GitHub token lifecycle queries.
 */
@Repository
@RequiredArgsConstructor
public class SessionJdbcRepository {

    private static final RowMapper<EncryptedGitHubTokens> TOKEN_MAPPER = (rs, rowNum) -> {
        byte[] accessEnc = rs.getBytes("github_access_token_enc");
        OffsetDateTime accessExp = rs.getObject("github_access_token_expires_at", OffsetDateTime.class);
        byte[] refreshEnc = rs.getBytes("github_refresh_token_enc");
        OffsetDateTime refreshExp = rs.getObject("github_refresh_token_expires_at", OffsetDateTime.class);
        return new EncryptedGitHubTokens(
                accessEnc,
                accessExp == null ? null : accessExp.toInstant(),
                refreshEnc,
                refreshExp == null ? null : refreshExp.toInstant()
        );
    };

    private final JdbcClient jdbcClient;

    public void insertSessionWithTokens(
            UUID sessionId,
            UUID userId,
            String tokenHash,
            Instant expiresAt,
            Instant createdAt,
            byte[] accessTokenEnc,
            Instant accessTokenExpiresAt,
            byte[] refreshTokenEnc,
            Instant refreshTokenExpiresAt
    ) {
        jdbcClient.sql("""
                        INSERT INTO user_sessions (
                            id,
                            user_id,
                            token_hash,
                            expires_at,
                            created_at,
                            github_access_token_enc,
                            github_access_token_expires_at,
                            github_refresh_token_enc,
                            github_refresh_token_expires_at
                        )
                        VALUES (
                            :id,
                            :userId,
                            :tokenHash,
                            :expiresAt,
                            :createdAt,
                            :accessTokenEnc,
                            :accessTokenExpiresAt,
                            :refreshTokenEnc,
                            :refreshTokenExpiresAt
                        )
                        """)
                .param("id", sessionId)
                .param("userId", userId)
                .param("tokenHash", tokenHash)
                .param("expiresAt", toTimestampParam(expiresAt))
                .param("createdAt", toTimestampParam(createdAt))
                .param("accessTokenEnc", toBinaryParam(accessTokenEnc))
                .param("accessTokenExpiresAt", toTimestampParam(accessTokenExpiresAt))
                .param("refreshTokenEnc", toBinaryParam(refreshTokenEnc))
                .param("refreshTokenExpiresAt", toTimestampParam(refreshTokenExpiresAt))
                .update();
    }

    /**
     * Transaction-scoped advisory lock keyed on sessionId so single-use ghr_ refresh rotation
     * is strictly serialized across threads and replicas.
     */
    public void acquireRefreshLock(UUID sessionId) {
        jdbcClient.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "user_sessions:gh_refresh:" + sessionId)
                .query(Integer.class)
                .single();
    }

    public Optional<EncryptedGitHubTokens> findEncryptedTokens(UUID sessionId, Instant now) {
        return jdbcClient.sql("""
                        SELECT github_access_token_enc,
                               github_access_token_expires_at,
                               github_refresh_token_enc,
                               github_refresh_token_expires_at
                        FROM user_sessions
                        WHERE id = :sessionId
                          AND expires_at > :now
                        """)
                .param("sessionId", sessionId)
                .param("now", toTimestampParam(now))
                .query(TOKEN_MAPPER)
                .optional();
    }

    public Optional<EncryptedGitHubTokens> findEncryptedTokensForUpdate(UUID sessionId, Instant now) {
        return jdbcClient.sql("""
                        SELECT github_access_token_enc,
                               github_access_token_expires_at,
                               github_refresh_token_enc,
                               github_refresh_token_expires_at
                        FROM user_sessions
                        WHERE id = :sessionId
                          AND expires_at > :now
                        FOR UPDATE
                        """)
                .param("sessionId", sessionId)
                .param("now", toTimestampParam(now))
                .query(TOKEN_MAPPER)
                .optional();
    }

    public void updateGitHubTokens(
            UUID sessionId,
            byte[] accessTokenEnc,
            Instant accessTokenExpiresAt,
            byte[] refreshTokenEnc,
            Instant refreshTokenExpiresAt
    ) {
        jdbcClient.sql("""
                        UPDATE user_sessions
                        SET github_access_token_enc = :accessTokenEnc,
                            github_access_token_expires_at = :accessTokenExpiresAt,
                            github_refresh_token_enc = :refreshTokenEnc,
                            github_refresh_token_expires_at = :refreshTokenExpiresAt
                        WHERE id = :sessionId
                        """)
                .param("sessionId", sessionId)
                .param("accessTokenEnc", toBinaryParam(accessTokenEnc))
                .param("accessTokenExpiresAt", toTimestampParam(accessTokenExpiresAt))
                .param("refreshTokenEnc", toBinaryParam(refreshTokenEnc))
                .param("refreshTokenExpiresAt", toTimestampParam(refreshTokenExpiresAt))
                .update();
    }

    public void clearGitHubTokens(UUID sessionId) {
        jdbcClient.sql("""
                        UPDATE user_sessions
                        SET github_access_token_enc = NULL,
                            github_access_token_expires_at = NULL,
                            github_refresh_token_enc = NULL,
                            github_refresh_token_expires_at = NULL
                        WHERE id = :sessionId
                        """)
                .param("sessionId", sessionId)
                .update();
    }

    private static SqlParameterValue toBinaryParam(byte[] value) {
        return new SqlParameterValue(Types.BINARY, value);
    }

    private static SqlParameterValue toTimestampParam(Instant value) {
        return new SqlParameterValue(
                Types.TIMESTAMP_WITH_TIMEZONE,
                value == null ? null : OffsetDateTime.ofInstant(value, ZoneOffset.UTC)
        );
    }

    public record EncryptedGitHubTokens(
            byte[] accessTokenEnc,
            Instant accessTokenExpiresAt,
            byte[] refreshTokenEnc,
            Instant refreshTokenExpiresAt
    ) {
        @Override
        public String toString() {
            return "EncryptedGitHubTokens[hasAccessToken=" + (accessTokenEnc != null)
                    + ", accessTokenExpiresAt=" + accessTokenExpiresAt
                    + ", hasRefreshToken=" + (refreshTokenEnc != null)
                    + ", refreshTokenExpiresAt=" + refreshTokenExpiresAt + "]";
        }
    }
}
