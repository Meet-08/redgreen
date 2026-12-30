package com.meet.redgreen.features.github;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionJdbcRepository;
import com.meet.redgreen.features.auth.SessionJdbcRepository.EncryptedGitHubTokens;
import com.meet.redgreen.features.github.GitHubApiClient.GitHubTokenUnauthorizedException;
import com.meet.redgreen.features.github.GitHubDtos.OAuthTokenResponse;
import com.meet.redgreen.util.CryptoUtils;
import com.meet.redgreen.util.TokenCipher;
import com.meet.redgreen.util.TokenCipher.TokenDecryptionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Provides decrypted per-session GitHub user access tokens (ghu_) for outbound API calls
 * and coordinates single-use refresh token (ghr_) rotation safely across threads and replicas.
 * <p>
 * Never logs, persists in plaintext, or returns GitHub tokens to API callers.
 * On any refresh failure, clears all 4 token columns and commits the clear before throwing
 * {@link AppException.ReauthRequired} (HTTP 401 JSON — never a 302 redirect).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubUserTokenService {

    static final Duration EXPIRY_SKEW = Duration.ofMinutes(2);

    private final SessionJdbcRepository sessionJdbcRepository;
    private final GitHubApiClient gitHubApiClient;
    private final TokenCipher tokenCipher;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public <T> T executeWithUserToken(UUID sessionId, Function<String, T> action) {
        String accessToken = getValidAccessToken(sessionId);
        try {
            return action.apply(accessToken);
        } catch (GitHubTokenUnauthorizedException firstUnauthorized) {
            String refreshed = refreshUnderLock(sessionId, accessToken);
            try {
                return action.apply(refreshed);
            } catch (GitHubTokenUnauthorizedException secondUnauthorized) {
                log.warn("GitHub rejected refreshed user token for sessionId={}; clearing stored tokens", sessionId);
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                throw new AppException.ReauthRequired();
            }
        }
    }

    String getValidAccessToken(UUID sessionId) {
        Instant now = Instant.now(clock);
        EncryptedGitHubTokens tokens = sessionJdbcRepository.findEncryptedTokens(sessionId, now)
                .orElseThrow(AppException.ReauthRequired::new);

        if (tokens.accessTokenEnc() != null && !isExpiringOrExpired(tokens.accessTokenExpiresAt(), now)) {
            try {
                return tokenCipher.decrypt(sessionId, tokens.accessTokenEnc());
            } catch (TokenDecryptionException e) {
                log.warn("Failed to decrypt stored GitHub access token for sessionId={}; clearing tokens", sessionId);
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                throw new AppException.ReauthRequired();
            }
        }
        return refreshUnderLock(sessionId, null);
    }

    private String refreshUnderLock(UUID sessionId, String rejectedAccessToken) {
        // Return a result object instead of throwing inside the transaction so clearing the
        // 4 columns on refresh failure is always committed rather than rolled back.
        RefreshOutcome outcome = transactionTemplate.execute(status -> {
            sessionJdbcRepository.acquireRefreshLock(sessionId);
            Instant now = Instant.now(clock);

            Optional<EncryptedGitHubTokens> currentOpt =
                    sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, now);
            if (currentOpt.isEmpty()) {
                return RefreshOutcome.failure();
            }
            EncryptedGitHubTokens current = currentOpt.get();

            // Double-checked read: another thread/replica may have already rotated while we waited.
            if (current.accessTokenEnc() != null && !isExpiringOrExpired(current.accessTokenExpiresAt(), now)) {
                try {
                    String currentAccess = tokenCipher.decrypt(sessionId, current.accessTokenEnc());
                    if (rejectedAccessToken == null
                            || !CryptoUtils.constantTimeEquals(currentAccess, rejectedAccessToken)) {
                        return RefreshOutcome.success(currentAccess);
                    }
                } catch (TokenDecryptionException e) {
                    log.warn("Stored GitHub access token failed authentication for sessionId={}; clearing tokens",
                            sessionId);
                    sessionJdbcRepository.clearGitHubTokens(sessionId);
                    return RefreshOutcome.failure();
                }
            }

            if (current.refreshTokenEnc() == null) {
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                return RefreshOutcome.failure();
            }
            if (current.refreshTokenExpiresAt() != null && !now.isBefore(current.refreshTokenExpiresAt())) {
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                return RefreshOutcome.failure();
            }

            String refreshToken;
            try {
                refreshToken = tokenCipher.decrypt(sessionId, current.refreshTokenEnc());
            } catch (TokenDecryptionException e) {
                log.warn("Stored GitHub refresh token failed authentication for sessionId={}; clearing tokens",
                        sessionId);
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                return RefreshOutcome.failure();
            }

            OAuthTokenResponse response;
            try {
                response = gitHubApiClient.refreshUserAccessToken(refreshToken);
            } catch (RuntimeException e) {
                log.warn("GitHub token refresh failed for sessionId={}; clearing stored tokens", sessionId);
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                return RefreshOutcome.failure();
            }

            // GitHub OAuth returns HTTP 200 with {"error":"..."} on invalid/reused refresh tokens.
            if (response == null
                    || (response.error() != null && !response.error().isBlank())
                    || response.accessToken() == null
                    || response.accessToken().isBlank()) {
                String errorCode = response == null || response.error() == null
                        ? "missing_access_token"
                        : response.error();
                log.warn("GitHub token refresh rejected for sessionId={} with error={}; clearing stored tokens",
                        sessionId, errorCode);
                sessionJdbcRepository.clearGitHubTokens(sessionId);
                return RefreshOutcome.failure();
            }

            String newAccessToken = response.accessToken();
            Instant newAccessExpiresAt = computeExpiry(now, response.expiresIn());
            byte[] newAccessEnc = tokenCipher.encrypt(sessionId, newAccessToken);

            // Never keep a spent single-use ghr_; only store a replacement if GitHub returned one.
            byte[] newRefreshEnc = null;
            Instant newRefreshExpiresAt = null;
            if (response.refreshToken() != null && !response.refreshToken().isBlank()) {
                newRefreshEnc = tokenCipher.encrypt(sessionId, response.refreshToken());
                newRefreshExpiresAt = computeExpiry(now, response.refreshTokenExpiresIn());
            }

            sessionJdbcRepository.updateGitHubTokens(
                    sessionId,
                    newAccessEnc,
                    newAccessExpiresAt,
                    newRefreshEnc,
                    newRefreshExpiresAt
            );
            return RefreshOutcome.success(newAccessToken);
        });

        if (outcome == null || outcome.accessToken() == null) {
            throw new AppException.ReauthRequired();
        }
        return outcome.accessToken();
    }

    public static Instant computeExpiry(Instant now, Long expiresInSeconds) {
        if (expiresInSeconds == null || expiresInSeconds <= 0) {
            return null;
        }
        return now.plusSeconds(expiresInSeconds);
    }

    private static boolean isExpiringOrExpired(Instant expiresAt, Instant now) {
        return expiresAt != null && !now.plus(EXPIRY_SKEW).isBefore(expiresAt);
    }

    private record RefreshOutcome(String accessToken) {
        static RefreshOutcome success(String accessToken) {
            return new RefreshOutcome(accessToken);
        }

        static RefreshOutcome failure() {
            return new RefreshOutcome(null);
        }

        @Override
        public String toString() {
            return "RefreshOutcome[hasToken=" + (accessToken != null) + "]";
        }
    }
}
