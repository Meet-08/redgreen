package com.meet.redgreen.features.github;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionJdbcRepository;
import com.meet.redgreen.features.auth.SessionJdbcRepository.EncryptedGitHubTokens;
import com.meet.redgreen.features.github.GitHubApiClient.GitHubTokenUnauthorizedException;
import com.meet.redgreen.features.github.GitHubDtos.OAuthTokenResponse;
import com.meet.redgreen.util.TokenCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GitHubUserTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final String TEST_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private SessionJdbcRepository sessionJdbcRepository;
    private GitHubApiClient gitHubApiClient;
    private TokenCipher tokenCipher;
    private GitHubUserTokenService service;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        sessionJdbcRepository = mock(SessionJdbcRepository.class);
        gitHubApiClient = mock(GitHubApiClient.class);
        tokenCipher = new TokenCipher(TEST_KEY);
        sessionId = UUID.randomUUID();

        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        when(txTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        service = new GitHubUserTokenService(
                sessionJdbcRepository,
                gitHubApiClient,
                tokenCipher,
                txTemplate,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void returnsValidDecryptedAccessTokenWithoutRefreshing() {
        EncryptedGitHubTokens stored = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_valid"),
                NOW.plus(Duration.ofHours(4)),
                tokenCipher.encrypt(sessionId, "ghr_valid"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(stored));

        String result = service.executeWithUserToken(sessionId, token -> "used:" + token);

        assertThat(result).isEqualTo("used:ghu_valid");
        verify(gitHubApiClient, never()).refreshUserAccessToken(any());
        verify(sessionJdbcRepository, never()).acquireRefreshLock(any());
    }

    @Test
    void rotatesSingleUseRefreshTokenUnderAdvisoryLockWithSessionAad() {
        EncryptedGitHubTokens expired = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_old"),
                NOW.minus(Duration.ofMinutes(1)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(gitHubApiClient.refreshUserAccessToken("ghr_old")).thenReturn(new OAuthTokenResponse(
                "ghu_new", "bearer", 28800L, "ghr_new", 15897600L, null, null
        ));

        String result = service.executeWithUserToken(sessionId, token -> "used:" + token);
        assertThat(result).isEqualTo("used:ghu_new");

        InOrder order = inOrder(sessionJdbcRepository, gitHubApiClient);
        order.verify(sessionJdbcRepository).acquireRefreshLock(sessionId);
        order.verify(sessionJdbcRepository).findEncryptedTokensForUpdate(sessionId, NOW);
        order.verify(gitHubApiClient).refreshUserAccessToken("ghr_old");

        ArgumentCaptor<byte[]> newAccessCaptor = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<byte[]> newRefreshCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(sessionJdbcRepository).updateGitHubTokens(
                eq(sessionId),
                newAccessCaptor.capture(),
                eq(NOW.plusSeconds(28800L)),
                newRefreshCaptor.capture(),
                eq(NOW.plusSeconds(15897600L))
        );
        assertThat(tokenCipher.decrypt(sessionId, newAccessCaptor.getValue())).isEqualTo("ghu_new");
        assertThat(tokenCipher.decrypt(sessionId, newRefreshCaptor.getValue())).isEqualTo("ghr_new");
    }

    @Test
    void doesNotKeepSpentRefreshTokenWhenGitHubOmitsReplacement() {
        EncryptedGitHubTokens expired = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_old"),
                NOW.minus(Duration.ofMinutes(1)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(gitHubApiClient.refreshUserAccessToken("ghr_old")).thenReturn(new OAuthTokenResponse(
                "ghu_new", "bearer", 28800L, null, null, null, null
        ));

        service.executeWithUserToken(sessionId, token -> token);

        verify(sessionJdbcRepository).updateGitHubTokens(
                eq(sessionId), any(byte[].class), eq(NOW.plusSeconds(28800L)), isNull(), isNull()
        );
    }

    @Test
    void doubleCheckedLockReusesTokenRefreshedByAnotherThreadOrReplica() {
        EncryptedGitHubTokens expired = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_old"),
                NOW.minus(Duration.ofMinutes(1)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        EncryptedGitHubTokens refreshedByPeer = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_peer"),
                NOW.plus(Duration.ofHours(8)),
                tokenCipher.encrypt(sessionId, "ghr_peer"),
                NOW.plus(Duration.ofDays(180))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(refreshedByPeer));

        String result = service.executeWithUserToken(sessionId, token -> "used:" + token);

        assertThat(result).isEqualTo("used:ghu_peer");
        verify(gitHubApiClient, never()).refreshUserAccessToken(any());
    }

    @Test
    void clearsAllFourColumnsAndThrowsReauthOnHttp200ErrorPayload() {
        EncryptedGitHubTokens expired = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_old"),
                NOW.minus(Duration.ofMinutes(1)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(gitHubApiClient.refreshUserAccessToken("ghr_old")).thenReturn(new OAuthTokenResponse(
                null, null, null, null, null, "bad_refresh_token", "invalid"
        ));

        assertThatThrownBy(() -> service.executeWithUserToken(sessionId, token -> token))
                .isInstanceOf(AppException.ReauthRequired.class)
                .satisfies(ex -> assertThat(((AppException) ex).code())
                        .isEqualTo(AppException.ReauthRequired.CODE));

        verify(sessionJdbcRepository).clearGitHubTokens(sessionId);
    }

    @Test
    void clearsAllFourColumnsAndThrowsReauthOnBlankAccessToken() {
        EncryptedGitHubTokens expired = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_old"),
                NOW.minus(Duration.ofMinutes(1)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(expired));
        when(gitHubApiClient.refreshUserAccessToken("ghr_old")).thenReturn(new OAuthTokenResponse(
                "   ", "bearer", 28800L, "ghr_new", 15897600L, null, null
        ));

        assertThatThrownBy(() -> service.executeWithUserToken(sessionId, token -> token))
                .isInstanceOf(AppException.ReauthRequired.class);

        verify(sessionJdbcRepository).clearGitHubTokens(sessionId);
    }

    @Test
    void clearsTokensOnDecryptionFailure() {
        byte[] corrupted = new byte[40];
        corrupted[0] = TokenCipher.VERSION_1;
        EncryptedGitHubTokens stored = new EncryptedGitHubTokens(
                corrupted,
                NOW.plus(Duration.ofHours(4)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.executeWithUserToken(sessionId, token -> token))
                .isInstanceOf(AppException.ReauthRequired.class);

        verify(sessionJdbcRepository).clearGitHubTokens(sessionId);
        verify(gitHubApiClient, never()).refreshUserAccessToken(any());
    }

    @Test
    void retriesOnceOn401AndClearsIfRefreshedTokenAlsoGets401() {
        EncryptedGitHubTokens stored = new EncryptedGitHubTokens(
                tokenCipher.encrypt(sessionId, "ghu_revoked"),
                NOW.plus(Duration.ofHours(4)),
                tokenCipher.encrypt(sessionId, "ghr_old"),
                NOW.plus(Duration.ofDays(30))
        );
        when(sessionJdbcRepository.findEncryptedTokens(sessionId, NOW)).thenReturn(Optional.of(stored));
        when(sessionJdbcRepository.findEncryptedTokensForUpdate(sessionId, NOW)).thenReturn(Optional.of(stored));
        when(gitHubApiClient.refreshUserAccessToken("ghr_old")).thenReturn(new OAuthTokenResponse(
                "ghu_still_bad", "bearer", 28800L, "ghr_new", 15897600L, null, null
        ));

        assertThatThrownBy(() -> service.executeWithUserToken(sessionId, token -> {
            throw new GitHubTokenUnauthorizedException();
        })).isInstanceOf(AppException.ReauthRequired.class);

        verify(gitHubApiClient).refreshUserAccessToken("ghr_old");
        verify(sessionJdbcRepository).clearGitHubTokens(sessionId);
    }
}
