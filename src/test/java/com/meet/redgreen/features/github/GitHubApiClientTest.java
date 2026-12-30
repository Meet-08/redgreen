package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.GitHubRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GitHubApiClientTest {

    private MockRestServiceServer apiServer;
    private GitHubApiClient client;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties(
                new AppProperties.GitHub(
                        42L, "client-id", "client-secret", "webhook-secret",
                        null, "dummy", "https://api.github.com", "https://github.com", "redgreen-app"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                Base64.getEncoder().encodeToString(new byte[32]),
                new AppProperties.Session(Duration.ofDays(30), Duration.ofDays(15), Duration.ofDays(90))
        );
        RestClient.Builder apiBuilder = RestClient.builder().baseUrl("https://api.github.com");
        apiServer = MockRestServiceServer.bindTo(apiBuilder).build();
        client = new GitHubApiClient(apiBuilder.build(), RestClient.builder().baseUrl("https://github.com").build(), properties);
    }

    @Test
    void fetchInstallationRepositoriesReadsBeyondTenPages() {
        int totalCount = 1050;
        for (int page = 1; page <= 11; page++) {
            int start = (page - 1) * 100 + 1;
            int end = Math.min(page * 100, totalCount);
            String reposJson = IntStream.rangeClosed(start, end)
                    .mapToObj(i -> "{\"id\":" + i + ",\"full_name\":\"org/repo-" + i + "\",\"default_branch\":\"main\",\"private\":true}")
                    .collect(Collectors.joining(","));
            apiServer.expect(requestTo("https://api.github.com/installation/repositories?per_page=100&page=" + page))
                    .andRespond(withSuccess(
                            "{\"total_count\":" + totalCount + ",\"repositories\":[" + reposJson + "]}",
                            MediaType.APPLICATION_JSON
                    ));
        }

        List<GitHubRepository> repos = client.fetchInstallationRepositories("ghs_test");
        assertThat(repos).hasSize(totalCount);
        assertThat(repos.getLast().id()).isEqualTo(totalCount);
        apiServer.verify();
    }

    @Test
    void fetchInstallationRepositoriesThrowsWhenExceedingSafetyLimit() {
        for (int page = 1; page <= 100; page++) {
            int start = (page - 1) * 100 + 1;
            int end = page * 100;
            String reposJson = IntStream.rangeClosed(start, end)
                    .mapToObj(i -> "{\"id\":" + i + ",\"full_name\":\"org/repo-" + i + "\",\"default_branch\":\"main\",\"private\":false}")
                    .collect(Collectors.joining(","));
            apiServer.expect(requestTo("https://api.github.com/installation/repositories?per_page=100&page=" + page))
                    .andRespond(withSuccess(
                            "{\"total_count\":10500,\"repositories\":[" + reposJson + "]}",
                            MediaType.APPLICATION_JSON
                    ));
        }

        assertThatThrownBy(() -> client.fetchInstallationRepositories("ghs_test"))
                .isInstanceOf(AppException.Internal.class)
                .hasMessageContaining("pagination safety limit");
        apiServer.verify();
    }

    @Test
    void fetchUserInstallationsReadsBeyondTenPages() {
        int totalCount = 1050;
        for (int page = 1; page <= 11; page++) {
            int start = (page - 1) * 100 + 1;
            int end = Math.min(page * 100, totalCount);
            String itemsJson = IntStream.rangeClosed(start, end)
                    .mapToObj(i -> "{\"id\":" + i + ",\"account\":{\"id\":" + (1000 + i) + ",\"login\":\"org-" + i + "\",\"type\":\"Organization\"}}")
                    .collect(Collectors.joining(","));
            apiServer.expect(requestTo("https://api.github.com/user/installations?per_page=100&page=" + page))
                    .andRespond(withSuccess(
                            "{\"total_count\":" + totalCount + ",\"installations\":[" + itemsJson + "]}",
                            MediaType.APPLICATION_JSON
                    ));
        }

        List<GitHubInstallation> installations = client.fetchUserInstallations("ghu_test");
        assertThat(installations).hasSize(totalCount);
        apiServer.verify();
    }
}
