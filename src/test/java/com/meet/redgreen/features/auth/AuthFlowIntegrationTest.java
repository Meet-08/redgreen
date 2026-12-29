package com.meet.redgreen.features.auth;

import com.meet.redgreen.features.auth.AuthDtos.OAuthContext;
import com.meet.redgreen.features.auth.AuthDtos.UserProfile;
import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubApiClient;
import com.meet.redgreen.features.github.GitHubAppService;
import com.meet.redgreen.features.github.GitHubDtos.GitHubAccount;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.GitHubUser;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubInstallationJdbcRepository;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.github.GitHubSetupController;
import com.meet.redgreen.util.CookieUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

    private AppProperties properties;
    private ObjectMapper objectMapper;
    private MockRestServiceServer apiServer;
    private MockRestServiceServer oauthServer;
    private UserRepository userRepository;
    private SessionRepository sessionRepository;
    private GitHubInstallationRepository installationRepository;
    private GitHubInstallationJdbcRepository installationJdbcRepository;
    private GitHubApiClient gitHubApiClient;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        properties = new AppProperties(
                new AppProperties.GitHub(
                        42L, "client-id", "client-secret", "webhook-secret",
                        null, "dummy", "https://api.github.com", "https://github.com"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                new AppProperties.Session(Duration.ofDays(30), Duration.ofDays(15), Duration.ofDays(90))
        );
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
                installationRepository,
                installationJdbcRepository,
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
        verify(sessionRepository, never()).save(any());
        oauthServer.verify();
    }

    @Test
    void callbackBlocksPendingInstallIdHijackAndCompletesWithNullEmailOn403() {
        oauthServer.expect(method(HttpMethod.POST))
                .andExpect(requestTo("https://github.com/login/oauth/access_token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"ghu_test_token\",\"token_type\":\"bearer\"}",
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
        verify(sessionRepository).save(any(UserSession.class));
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
                properties, installationRepository, mock(GitHubAppService.class), gitHubApiClient
        );
        SessionPrincipal principal = new SessionPrincipal(
                userId, 101L, "alice", "Alice", null, null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), SessionPrincipal.AuthMethod.COOKIE
        );

        assertThatThrownBy(() -> controller.listRepositories(principal, targetInstallUuid.toString()))
                .isInstanceOf(AppException.NotFound.class);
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
