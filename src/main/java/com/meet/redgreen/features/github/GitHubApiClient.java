package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.GitHubEmail;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.GitHubRepository;
import com.meet.redgreen.features.github.GitHubDtos.GitHubUser;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRepositoriesResponse;
import com.meet.redgreen.features.github.GitHubDtos.InstallationTokenRequest;
import com.meet.redgreen.features.github.GitHubDtos.InstallationTokenResponse;
import com.meet.redgreen.features.github.GitHubDtos.OAuthTokenResponse;
import com.meet.redgreen.features.github.GitHubDtos.UserInstallationsResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class GitHubApiClient {

    private static final int PER_PAGE = 100;
    private static final int MAX_PAGES = 100;

    private final RestClient apiClient;
    private final RestClient oauthClient;
    private final AppProperties properties;

    public GitHubApiClient(
            @Qualifier("githubApiRestClient") RestClient apiClient,
            @Qualifier("githubOAuthRestClient") RestClient oauthClient,
            AppProperties properties
    ) {
        this.apiClient = apiClient;
        this.oauthClient = oauthClient;
        this.properties = properties;
    }

    public OAuthTokenResponse exchangeCodeForToken(String code, String codeVerifier, String redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", properties.github().clientId());
        form.add("client_secret", properties.github().clientSecret());
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        form.add("code_verifier", codeVerifier);

        try {
            OAuthTokenResponse response = oauthClient.post()
                    .uri("/login/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(OAuthTokenResponse.class);
            if (response == null) {
                throw new AppException.Internal("GitHub OAuth token exchange returned empty body");
            }
            return response;
        } catch (RestClientResponseException e) {
            log.error("GitHub OAuth token exchange failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub OAuth token exchange HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub OAuth token exchange failed", e);
            throw new AppException.Internal("GitHub OAuth token exchange failed");
        }
    }

    public OAuthTokenResponse refreshUserAccessToken(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", properties.github().clientId());
        form.add("client_secret", properties.github().clientSecret());
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);

        try {
            OAuthTokenResponse response = oauthClient.post()
                    .uri("/login/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(OAuthTokenResponse.class);
            if (response == null) {
                throw new AppException.Internal("GitHub OAuth token refresh returned empty body");
            }
            return response;
        } catch (RestClientResponseException e) {
            log.error("GitHub OAuth token refresh failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub OAuth token refresh HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub OAuth token refresh failed", e);
            throw new AppException.Internal("GitHub OAuth token refresh failed");
        }
    }

    public GitHubUser fetchUser(String userAccessToken) {
        try {
            GitHubUser user = apiClient.get()
                    .uri("/user")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAccessToken)
                    .retrieve()
                    .body(GitHubUser.class);
            if (user == null || user.id() <= 0 || user.login() == null || user.login().isBlank()) {
                throw new AppException.Internal("GitHub /user returned invalid payload");
            }
            return user;
        } catch (RestClientResponseException e) {
            log.error("GitHub /user failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub /user HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub /user call failed", e);
            throw new AppException.Internal("GitHub /user call failed");
        }
    }

    public String fetchPrimaryVerifiedEmail(String userAccessToken) {
        try {
            List<GitHubEmail> emails = apiClient.get()
                    .uri("/user/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAccessToken)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (emails == null || emails.isEmpty()) {
                return null;
            }
            return emails.stream()
                    .filter(e -> e.primary() && e.verified() && e.email() != null && !e.email().isBlank())
                    .map(GitHubEmail::email)
                    .findFirst()
                    .or(() -> emails.stream()
                            .filter(e -> e.verified() && e.email() != null && !e.email().isBlank())
                            .map(GitHubEmail::email)
                            .findFirst())
                    .orElse(null);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.FORBIDDEN.value()
                    || e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                log.warn("GitHub /user/emails returned {}; proceeding without email", e.getStatusCode().value());
                return null;
            }
            log.error("GitHub /user/emails failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub /user/emails HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub /user/emails call failed", e);
            throw new AppException.Internal("GitHub /user/emails call failed");
        }
    }

    public List<GitHubInstallation> fetchUserInstallations(String userAccessToken) {
        List<GitHubInstallation> result = new ArrayList<>();
        try {
            for (int page = 1; ; page++) {
                if (page > MAX_PAGES) {
                    throw new AppException.Internal(
                            "GitHub /user/installations exceeded pagination safety limit (" + MAX_PAGES + " pages)");
                }
                int currentPage = page;
                UserInstallationsResponse response = apiClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .path("/user/installations")
                                .queryParam("per_page", PER_PAGE)
                                .queryParam("page", currentPage)
                                .build())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAccessToken)
                        .retrieve()
                        .body(UserInstallationsResponse.class);
                if (response == null || response.installations() == null || response.installations().isEmpty()) {
                    break;
                }
                result.addAll(response.installations());
                if (result.size() >= response.totalCount() || response.installations().size() < PER_PAGE) {
                    break;
                }
            }
            return result;
        } catch (AppException e) {
            throw e;
        } catch (RestClientResponseException e) {
            log.error("GitHub /user/installations failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub /user/installations HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub /user/installations call failed", e);
            throw new AppException.Internal("GitHub /user/installations call failed");
        }
    }

    public InstallationTokenResponse createInstallationAccessToken(
            String appJwt,
            long githubInstallationId,
            Long githubRepoId,
            Map<String, String> permissions
    ) {
        List<Long> repoIds = githubRepoId == null ? null : List.of(githubRepoId);
        InstallationTokenRequest requestBody = new InstallationTokenRequest(repoIds, permissions);
        try {
            InstallationTokenResponse response = apiClient.post()
                    .uri("/app/installations/{installationId}/access_tokens", githubInstallationId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + appJwt)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(InstallationTokenResponse.class);
            if (response == null || response.token() == null || response.token().isBlank()) {
                throw new AppException.Internal("GitHub installation token minting returned empty token");
            }
            return response;
        } catch (RestClientResponseException e) {
            log.error("GitHub installation token mint failed with status {} for installationId={}",
                    e.getStatusCode().value(), githubInstallationId);
            throw new AppException.Internal("GitHub installation token mint HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub installation token mint failed for installationId={}", githubInstallationId, e);
            throw new AppException.Internal("GitHub installation token mint failed");
        }
    }

    public List<GitHubRepository> fetchUserInstallationRepositories(
            String userAccessToken,
            long githubInstallationId
    ) {
        List<GitHubRepository> result = new ArrayList<>();
        try {
            for (int page = 1; ; page++) {
                if (page > MAX_PAGES) {
                    throw new AppException.Internal(
                            "GitHub /user/installations/{id}/repositories exceeded pagination safety limit ("
                                    + MAX_PAGES + " pages)");
                }
                int currentPage = page;
                InstallationRepositoriesResponse response = apiClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .path("/user/installations/{installationId}/repositories")
                                .queryParam("per_page", PER_PAGE)
                                .queryParam("page", currentPage)
                                .build(githubInstallationId))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAccessToken)
                        .retrieve()
                        .body(InstallationRepositoriesResponse.class);
                if (response == null || response.repositories() == null || response.repositories().isEmpty()) {
                    break;
                }
                result.addAll(response.repositories());
                if (result.size() >= response.totalCount() || response.repositories().size() < PER_PAGE) {
                    break;
                }
            }
            return result;
        } catch (AppException e) {
            throw e;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == HttpStatus.UNAUTHORIZED.value()) {
                throw new GitHubTokenUnauthorizedException();
            }
            if (status == HttpStatus.FORBIDDEN.value() || status == HttpStatus.NOT_FOUND.value()) {
                throw new AppException.NotFound("Installation");
            }
            log.error("GitHub /user/installations/{}/repositories failed with status {}", githubInstallationId, status);
            throw new AppException.Internal("GitHub /user/installations/{id}/repositories HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub /user/installations/{}/repositories call failed", githubInstallationId, e);
            throw new AppException.Internal("GitHub /user/installations/{id}/repositories call failed");
        }
    }

    public List<GitHubRepository> fetchInstallationRepositories(String installationToken) {
        List<GitHubRepository> result = new ArrayList<>();
        try {
            for (int page = 1; ; page++) {
                if (page > MAX_PAGES) {
                    throw new AppException.Internal(
                            "GitHub /installation/repositories exceeded pagination safety limit (" + MAX_PAGES + " pages)");
                }
                int currentPage = page;
                InstallationRepositoriesResponse response = apiClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .path("/installation/repositories")
                                .queryParam("per_page", PER_PAGE)
                                .queryParam("page", currentPage)
                                .build())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + installationToken)
                        .retrieve()
                        .body(InstallationRepositoriesResponse.class);
                if (response == null || response.repositories() == null || response.repositories().isEmpty()) {
                    break;
                }
                result.addAll(response.repositories());
                if (result.size() >= response.totalCount() || response.repositories().size() < PER_PAGE) {
                    break;
                }
            }
            return result;
        } catch (AppException e) {
            throw e;
        } catch (RestClientResponseException e) {
            log.error("GitHub /installation/repositories failed with status {}", e.getStatusCode().value());
            throw new AppException.Internal("GitHub /installation/repositories HTTP error");
        } catch (RestClientException e) {
            log.error("GitHub /installation/repositories call failed", e);
            throw new AppException.Internal("GitHub /installation/repositories call failed");
        }
    }

    public static final class GitHubTokenUnauthorizedException extends RuntimeException {
        public GitHubTokenUnauthorizedException() {
            super("GitHub rejected user access token with 401");
        }
    }
}
