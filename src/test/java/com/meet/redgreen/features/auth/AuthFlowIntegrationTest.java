package com.meet.redgreen.features.auth;

import com.meet.redgreen.features.auth.AuthDtos.OAuthContext;
import com.meet.redgreen.features.auth.AuthDtos.UserProfile;
import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionJdbcRepository;
import com.meet.redgreen.features.github.GitHubApiClient;
import com.meet.redgreen.features.github.GitHubDtos.GitHubAccount;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.GitHubRepository;
import com.meet.redgreen.features.github.GitHubDtos.GitHubUser;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubDtos.RepositorySummary;
import com.meet.redgreen.features.github.GitHubInstallationJdbcRepository;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.github.GitHubSetupController;
import com.meet.redgreen.features.github.GitHubUserTokenService;
import com.meet.redgreen.util.CookieUtils;
import com.meet.redgreen.util.TokenCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AuthFlowIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final String TEST_ENCRYPTION_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private AppProperties properties;
    private ObjectMapper objectMapper;
    private MockRestServiceServer apiServer;
    private MockRestServiceServer oauthServer;
    private UserRepository userRepository;
    private SessionRepository sessionRepository;
    private SessionJdbcRepository sessionJdbcRepository;
    private TokenCipher tokenCipher;
    private GitHubInstallationRepository installationRepository;
    private GitHubInstallationJdbcRepository installationJdbcRepository;
    private GitHubApiClient gitHubApiClient;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        properties = new AppProperties(
                new AppProperties.GitHub(
                        42L, "client-id", "client-secret", "webhook-secret",
                        null, "dummy", "https://api.github.com", "https://github.com", "redgreen-app"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                TEST_ENCRYPTION_KEY,
                new AppProperties.Session(Duration.ofDays(30), Duration.ofDays(15), Duration.ofDays(90))
        );
        tokenCipher = new TokenCipher(TEST_ENCRYPTION_KEY);
        objectMapper = new ObjectMapper();

        RestClient.Builder apiBuilder = RestClient.builder().baseUrl("https://api.github.com");
        apiServer = MockRestServiceServer.bindTo(apiBuilder).build();
        RestClient apiClient = apiBuilder.build();

        RestClient.Builder oauthBuilder = RestClient.builder().baseUrl("https://github.com");
        oauthServer = MockRestServiceServer.bindTo(oauthBuilder).build();
        RestClient oauthClient = oauthBuilder.build();

        gitHubApiClient = new GitHubApiClient(apiClient, oauthClient, properties);
        userRepository = mock(UserRepository.class);
        sessionRepository = mock(SessionRepository.class);
        sessionJdbcRepository = mock(SessionJdbcRepository.class);
        installationRepository = mock(GitHubInstallationRepository.class);
        installationJdbcRepository = mock(GitHubInstallationJdbcRepository.class);

        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        when(txTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        authService = new AuthService(
                properties,
                gitHubApiClient,
                userRepository,
                sessionRepository,
                sessionJdbcRepository,
                installationRepository,
                installationJdbcRepository,
                tokenCipher,
                objectMapper,
                txTemplate,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void callbackWithBadOrMissingStateClearsCookieAndRedirectsOAuthState() {
        String encoded = CookieUtils.encodeOAuthContext(
                new OAuthContext("expected-state", "verifier", null), objectMapper
        );
        AuthService.CallbackResult mismatch = authService.handleCallback("code", "wrong-state", null, encoded);
        assertThat(mismatch.redirectUrl()).isEqualTo("http://localhost:3000/login?error=oauth_state");
        assertThat(mismatch.clearOAuthCookie().getMaxAge()).isEqualTo(Duration.ZERO);
        assertThat(mismatch.sessionCookie()).isNull();

        AuthService.CallbackResult missing = authService.handleCallback("code", "any", null, null);
        assertThat(missing.redirectUrl()).isEqualTo("http://localhost:3000/login?error=oauth_state");
        assertThat(missing.clearOAuthCookie().getMaxAge()).isEqualTo(Duration.ZERO);
        assertThat(missing.sessionCookie()).isNull();
    }

    @Test
    void callbackHandlesGitHubHttp200BadVerificationCodeWithoutCreatingSession() {
        oauthServer.expect(method(HttpMethod.POST))
                .andExpect(requestTo("https://github.com/login/oauth/access_token"))
                .andRespond(withSuccess("{\"error\":\"bad_verification_code\"}", MediaType.APPLICATION_JSON));

        String encoded = CookieUtils.encodeOAuthContext(
                new OAuthContext("state-ok", "verifier-ok", null), objectMapper
        );
        AuthService.CallbackResult result = authService.handleCallback("bad-code", "state-ok", null, encoded);

        assertThat(result.redirectUrl()).isEqualTo("http://localhost:3000/login?error=oauth_failed");
        assertThat(result.sessionCookie()).isNull();
        verify(sessionJdbcRepository, never()).insertSessionWithTokens(
                any(), any(), anyString(), any(), any(), any(), any(), any(), any()
        );
        oauthServer.verify();
    }

    @Test
    void callbackBlocksPendingInstallIdHijackAndCompletesWithNullEmailOn403() {
        oauthServer.expect(method(HttpMethod.POST))
                .andExpect(requestTo("https://github.com/login/oauth/access_token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"ghu_test_token\",\"expires_in\":28800,\"refresh_token\":\"ghr_test_token\",\"refresh_token_expires_in\":15897600,\"token_type\":\"bearer\"}",
                        MediaType.APPLICATION_JSON
                ));

        apiServer.expect(requestTo("https://api.github.com/user"))
                .andRespond(withSuccess(
                        "{\"id\":101,\"login\":\"alice\",\"name\":\"Alice\",\"avatar_url\":\"https://img/a\"}",
                        MediaType.APPLICATION_JSON
                ));
        apiServer.expect(requestTo("https://api.github.com/user/emails"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        apiServer.expect(requestTo("https://api.github.com/user/installations?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "installations": [
                            {
                              "id": 555,
                              "account": {"id": 900, "login": "alice", "type": "User"}
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        UUID userId = UUID.randomUUID();
        UUID installUuid = UUID.randomUUID();
        when(userRepository.upsertByGitHubUserId(eq(101L), eq("alice"), eq("Alice"), isNull(), eq("https://img/a"), eq(NOW)))
                .thenReturn(new User(userId, 101L, "alice", "Alice", null, "https://img/a", NOW, NOW, NOW));
        when(installationJdbcRepository.upsertInstallation(555L, 900L, "alice", "USER", "ACTIVE"))
                .thenReturn(Optional.of(new InstallationRecord(installUuid, 555L, 900L, "alice", "USER", "ACTIVE")));

        // User claims victim's pending_install_id = 999999, which is NOT in /user/installations
        String encoded = CookieUtils.encodeOAuthContext(
                new OAuthContext("state-ok", "verifier-ok", 999999L), objectMapper
        );
        AuthService.CallbackResult result = authService.handleCallback("good-code", "state-ok", null, encoded);

        assertThat(result.redirectUrl()).isEqualTo("http://localhost:3000/dashboard");
        assertThat(result.sessionCookie()).isNotNull();
        assertThat(result.sessionCookie().getName()).isEqualTo(CookieUtils.SESSION_COOKIE);
        ArgumentCaptor<UUID> sessionIdCaptor = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<byte[]> accessEncCaptor = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<byte[]> refreshEncCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(sessionJdbcRepository).insertSessionWithTokens(
                sessionIdCaptor.capture(),
                eq(userId),
                anyString(),
                eq(NOW.plus(Duration.ofDays(30))),
                eq(NOW),
                accessEncCaptor.capture(),
                eq(NOW.plusSeconds(28800L)),
                refreshEncCaptor.capture(),
                eq(NOW.plusSeconds(15897600L))
        );
        UUID persistedSessionId = sessionIdCaptor.getValue();
        assertThat(tokenCipher.decrypt(persistedSessionId, accessEncCaptor.getValue())).isEqualTo("ghu_test_token");
        assertThat(tokenCipher.decrypt(persistedSessionId, refreshEncCaptor.getValue())).isEqualTo("ghr_test_token");
        oauthServer.verify();
        apiServer.verify();
    }

    @Test
    void logoutDeletesSessionAndClearsCookie() {
        UUID sessionId = UUID.randomUUID();
        SessionPrincipal principal = new SessionPrincipal(
                UUID.randomUUID(), 101L, "alice", "Alice", null, null, NOW,
                sessionId, NOW, NOW.plus(Duration.ofDays(30)), SessionPrincipal.AuthMethod.COOKIE
        );
        ResponseCookie cleared = authService.logout(principal);
        verify(sessionRepository).deleteById(sessionId);
        assertThat(cleared.getName()).isEqualTo(CookieUtils.SESSION_COOKIE);
        assertThat(cleared.getMaxAge()).isEqualTo(Duration.ZERO);
    }

    @Test
    void repositoryBrowsingReturns404WhenUserNotLinkedToInstallation() {
        UUID userId = UUID.randomUUID();
        UUID targetInstallUuid = UUID.randomUUID();
        when(installationRepository.findLinkedByUserIdAndId(userId, targetInstallUuid))
                .thenReturn(Optional.empty());

        GitHubSetupController controller = new GitHubSetupController(
                properties, installationRepository, mock(GitHubUserTokenService.class), gitHubApiClient
        );
        SessionPrincipal principal = new SessionPrincipal(
                userId, 101L, "alice", "Alice", null, null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), SessionPrincipal.AuthMethod.COOKIE
        );

        assertThatThrownBy(() -> controller.listRepositories(principal, targetInstallUuid.toString()))
                .isInstanceOf(AppException.NotFound.class);
    }

    @Test
    void repositoryBrowsingUsesUserScopedEndpointInsteadOfUnrestrictedInstallationToken() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID installUuid = UUID.randomUUID();
        InstallationRecord orgInstall = new InstallationRecord(
                installUuid, 555L, 900L, "acme", "ORGANIZATION", GitHubInstallationRepository.STATUS_ACTIVE
        );
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(orgInstall));

        GitHubUserTokenService tokenService = mock(GitHubUserTokenService.class);
        when(tokenService.executeWithUserToken(eq(sessionId), any()))
                .thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    java.util.function.Function<String, Object> fn = inv.getArgument(1);
                    return fn.apply("ghu_scoped_user_token");
                });

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {"id": 77, "full_name": "acme/allowed-repo", "default_branch": "main", "private": true}
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        GitHubSetupController controller = new GitHubSetupController(
                properties, installationRepository, tokenService, gitHubApiClient
        );
        SessionPrincipal principal = new SessionPrincipal(
                userId, 101L, "alice", "Alice", null, null, NOW,
                sessionId, NOW, NOW.plus(Duration.ofDays(30)), SessionPrincipal.AuthMethod.COOKIE
        );

        List<RepositorySummary> repos = controller.listRepositories(principal, installUuid.toString());
        assertThat(repos).containsExactly(new RepositorySummary(77L, "acme/allowed-repo", "main", true, false));
        apiServer.verify();
    }

    @Test
    void loginUrlOmitsScopeAndIncludesPkceChallenge() {
        AuthService.LoginStart start = authService.startLogin("12345");
        assertThat(start.authorizeUrl())
                .startsWith("https://github.com/login/oauth/authorize")
                .contains("code_challenge_method=S256")
                .contains("code_challenge=")
                .doesNotContain("scope=");
        assertThat(start.oauthContextCookie().getPath()).isEqualTo("/api/v1/auth/github/callback");
        assertThat(start.oauthContextCookie().getMaxAge()).isEqualTo(Duration.ofMinutes(10));
        assertThat(start.oauthContextCookie().isHttpOnly()).isTrue();
    }
}
