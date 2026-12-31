package com.meet.redgreen.features.projects;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.auth.SessionPrincipal.AuthMethod;
import com.meet.redgreen.features.github.GitHubApiClient;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.github.GitHubUserTokenService;
import com.meet.redgreen.features.openobserve.OtlpStreamResolverService;
import com.meet.redgreen.features.projects.ProjectDtos.CreateProjectRequest;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectCreatedResponse;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.projects.ProjectDtos.RotateKeyResponse;
import com.meet.redgreen.features.projects.ProjectJdbcRepository.LinkedInstallationState;
import com.meet.redgreen.util.CryptoUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProjectServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-30T15:00:00Z");

    private UUID userId;
    private UUID sessionId;
    private UUID installUuid;
    private SessionPrincipal principal;
    private InstallationRecord activeInstall;

    private ProjectRepository projectRepository;
    private ProjectJdbcRepository projectJdbcRepository;
    private GitHubInstallationRepository installationRepository;
    private GitHubUserTokenService tokenService;
    private OtlpStreamResolverService otlpStreamResolverService;
    private TransactionTemplate transactionTemplate;
    private MockRestServiceServer apiServer;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
        installUuid = UUID.randomUUID();
        principal = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                sessionId, NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        activeInstall = new InstallationRecord(
                installUuid, 555L, 900L, "acme", "ORGANIZATION", GitHubInstallationRepository.STATUS_ACTIVE
        );

        projectRepository = mock(ProjectRepository.class);
        projectJdbcRepository = mock(ProjectJdbcRepository.class);
        installationRepository = mock(GitHubInstallationRepository.class);
        tokenService = mock(GitHubUserTokenService.class);
        otlpStreamResolverService = mock(OtlpStreamResolverService.class);
        transactionTemplate = mock(TransactionTemplate.class);

        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        when(projectJdbcRepository.findLinkedInstallationState(userId, installUuid))
                .thenReturn(Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 0L)));

        when(tokenService.executeWithUserToken(eq(sessionId), any()))
                .thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    Function<String, Object> fn = inv.getArgument(1);
                    return fn.apply("ghu_live_token");
                });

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
        GitHubApiClient apiClient = new GitHubApiClient(
                apiBuilder.build(),
                RestClient.builder().baseUrl("https://github.com").build(),
                properties
        );

        service = new ProjectService(
                projectRepository,
                projectJdbcRepository,
                installationRepository,
                tokenService,
                apiClient,
                otlpStreamResolverService,
                transactionTemplate
        );
    }

    @Test
    void createProjectVerifiesPushPermissionStoresGitHubDefaultBranchAndReturnsKeyOnce() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));
        when(projectRepository.existsByGithubRepoId(77L)).thenReturn(false);

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders-api",
                              "default_branch": "develop",
                              "private": true,
                              "permissions": { "admin": false, "maintain": false, "push": true, "triage": true, "pull": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        when(projectJdbcRepository.insertProject(
                anyString(), anyString(), anyString(), anyString(),
                eq(installUuid), eq(77L), eq("acme/orders-api"), eq("develop"),
                eq("alice@acme.com"), anyString(), eq(userId)
        )).thenAnswer(inv -> new ProjectSummary(
                UUID.randomUUID(),
                inv.getArgument(0),
                inv.getArgument(1),
                inv.getArgument(2),
                inv.getArgument(4),
                inv.getArgument(5),
                inv.getArgument(6),
                inv.getArgument(7),
                inv.getArgument(8),
                inv.getArgument(9),
                true,
                inv.getArgument(10),
                NOW,
                NOW
        ));

        ProjectCreatedResponse response = service.createProject(
                principal,
                new CreateProjectRequest(installUuid, 77L, "Orders API!", null, null)
        );

        assertThat(response.project().repoFullName()).isEqualTo("acme/orders-api");
        assertThat(response.project().defaultBranch()).isEqualTo("develop");
        assertThat(response.project().alertEmail()).isEqualTo("alice@acme.com");
        assertThat(response.project().name()).isEqualTo("Orders API!");
        assertThat(response.project().slug()).matches("^[a-z0-9]+(?:-[a-z0-9]+)*$").hasSizeLessThanOrEqualTo(80);
        assertThat(response.project().openobserveStream()).matches("^[a-z0-9][a-z0-9_]*$").hasSizeLessThanOrEqualTo(120);
        assertThat(response.project().apiKeyPrefix()).matches("^rg_live_[0-9a-f]{8}$").hasSize(16);
        assertThat(response.apiKey()).startsWith(response.project().apiKeyPrefix() + "_");
        assertThat(response.toString()).doesNotContain(response.apiKey()).contains("[REDACTED]");

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        verify(projectJdbcRepository).insertProject(
                anyString(), anyString(), eq(response.project().apiKeyPrefix()), hashCaptor.capture(),
                eq(installUuid), eq(77L), eq("acme/orders-api"), eq("develop"),
                eq("alice@acme.com"), anyString(), eq(userId)
        );
        assertThat(hashCaptor.getValue()).isEqualTo(CryptoUtils.sha256Hex(response.apiKey()));
        InOrder order = inOrder(projectJdbcRepository);
        order.verify(projectJdbcRepository).lockInstallationForProjects(installUuid);
        order.verify(projectJdbcRepository).findLinkedInstallationState(userId, installUuid);
        order.verify(projectJdbcRepository).insertProject(
                anyString(), anyString(), anyString(), anyString(),
                eq(installUuid), eq(77L), eq("acme/orders-api"), eq("develop"),
                eq("alice@acme.com"), anyString(), eq(userId)
        );
        apiServer.verify();
    }

    @Test
    void createProjectAbortsWhenInstallationDeletedBeforeLockedInsert() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));
        when(projectJdbcRepository.findLinkedInstallationState(userId, installUuid))
                .thenReturn(
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 0L)),
                        Optional.empty()
                );

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders-api",
                              "default_branch": "main",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.NotFound.class);

        verify(projectJdbcRepository).lockInstallationForProjects(installUuid);
        verify(projectJdbcRepository, never()).insertProject(
                any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), any(), any()
        );
        apiServer.verify();
    }

    @Test
    void createProjectRetriesGitHubCheckWhenRepoRemovalVersionChangesAndFailsIfRemoved() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));
        when(projectJdbcRepository.findLinkedInstallationState(userId, installUuid))
                .thenReturn(
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 0L)),
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 1L)),
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 1L))
                );

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders-api",
                              "default_branch": "main",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));
        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 0,
                          "repositories": []
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.NotFound.class);

        verify(projectJdbcRepository).lockInstallationForProjects(installUuid);
        verify(projectJdbcRepository, never()).insertProject(
                any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), any(), any()
        );
        apiServer.verify();
    }

    @Test
    void createProjectReturnsConflictWhenRepoRemovalVersionKeepsChanging() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));
        when(projectJdbcRepository.findLinkedInstallationState(userId, installUuid))
                .thenReturn(
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 0L)),
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 1L)),
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 1L)),
                        Optional.of(new LinkedInstallationState(GitHubInstallationRepository.STATUS_ACTIVE, 2L))
                );

        String repoJson = """
                {
                  "total_count": 1,
                  "repositories": [
                    {
                      "id": 77,
                      "full_name": "acme/orders-api",
                      "default_branch": "main",
                      "private": true,
                      "permissions": { "push": true }
                    }
                  ]
                }
                """;
        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess(repoJson, MediaType.APPLICATION_JSON));
        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess(repoJson, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.Conflict.class);

        verify(projectJdbcRepository, never()).insertProject(
                any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), any(), any()
        );
        apiServer.verify();
    }

    @Test
    void createProjectRejectsWhenPushPermissionIsFalseOrMissing() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/readonly-repo",
                              "default_branch": "main",
                              "private": true,
                              "permissions": { "admin": false, "maintain": false, "push": false, "triage": false, "pull": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Readonly", null, "ops@acme.com")
        )).isInstanceOf(AppException.Forbidden.class);

        apiServer.verify();
        verify(projectJdbcRepository, never()).insertProject(
                any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), any(), any()
        );
    }

    @Test
    void createProjectRejectsWhenPermissionsObjectIsNull() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            { "id": 77, "full_name": "acme/no-perms", "default_branch": "main", "private": true }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "No Perms", null, "ops@acme.com")
        )).isInstanceOf(AppException.Forbidden.class);
        apiServer.verify();
    }

    @Test
    void createProjectDeletesStaleInstallationLinkOnGitHub403Or404() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.NotFound.class);

        verify(installationRepository).deleteUserLink(userId, installUuid);
        apiServer.verify();
    }

    @Test
    void createProjectReturns404WhenRepoMissingFromUserAccessibleRepos() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 99,
                              "full_name": "acme/other",
                              "default_branch": "main",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.NotFound.class);

        verify(installationRepository, never()).deleteUserLink(any(), any());
        apiServer.verify();
    }

    @Test
    void createProjectFailsOnSuspendedInstallationAndDuplicateRepo() {
        InstallationRecord suspended = new InstallationRecord(
                installUuid, 555L, 900L, "acme", "ORGANIZATION", GitHubInstallationRepository.STATUS_SUSPENDED
        );
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.Conflict.class);

        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));
        when(projectRepository.existsByGithubRepoId(77L)).thenReturn(true);

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders",
                              "default_branch": "main",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.Conflict.class);
        apiServer.verify();
    }

    @Test
    void createProjectFailsFastWhenGitHubDefaultBranchIsBlank() {
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders",
                              "default_branch": "   ",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "ops@acme.com")
        )).isInstanceOf(AppException.Internal.class);
        apiServer.verify();
    }

    @Test
    void createProjectValidatesInputsBeforeCallingGitHub() {
        SessionPrincipal noEmail = new SessionPrincipal(
                userId, 101L, "alice", "Alice", null, null, NOW,
                sessionId, NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );

        assertThatThrownBy(() -> service.createProject(
                noEmail, new CreateProjectRequest(installUuid, 77L, "Orders", null, null)
        )).isInstanceOf(AppException.BadRequest.class);

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", "BAD_SLUG!", "ops@acme.com")
        )).isInstanceOf(AppException.BadRequest.class);

        assertThatThrownBy(() -> service.createProject(
                principal, new CreateProjectRequest(installUuid, 77L, "Orders", null, "not-an-email")
        )).isInstanceOf(AppException.BadRequest.class);

        verifyNoInteractionsSafe();
    }

    @Test
    void listProjectsRestrictsToCreatedByUserId() {
        ProjectSummary summary = sampleSummary(UUID.randomUUID(), true);
        when(projectJdbcRepository.findSummariesByCreatedByUserId(userId)).thenReturn(List.of(summary));

        assertThat(service.listProjects(principal)).containsExactly(summary);
        verify(projectJdbcRepository).findSummariesByCreatedByUserId(userId);
    }

    @Test
    void rotateApiKeyVerifiesPushAccessUpdatesHashAndRedactsToString() {
        UUID projectId = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(projectId, userId))
                .thenReturn(Optional.of(sampleSummary(projectId, true)));
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders-api",
                              "default_branch": "develop",
                              "private": true,
                              "permissions": { "push": true }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        when(projectJdbcRepository.rotateApiKey(eq(projectId), eq(userId), anyString(), anyString()))
                .thenReturn(1);

        RotateKeyResponse response = service.rotateApiKey(principal, projectId.toString());
        assertThat(response.projectId()).isEqualTo(projectId);
        assertThat(response.apiKeyPrefix()).matches("^rg_live_[0-9a-f]{8}$").hasSize(16);
        assertThat(response.apiKey()).startsWith(response.apiKeyPrefix() + "_");
        assertThat(response.toString()).doesNotContain(response.apiKey()).contains("[REDACTED]");

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        verify(projectJdbcRepository).rotateApiKey(eq(projectId), eq(userId), eq(response.apiKeyPrefix()), hashCaptor.capture());
        verify(otlpStreamResolverService).evictByStream("rg_orders_api_deadbeef");
        assertThat(hashCaptor.getValue()).isEqualTo(CryptoUtils.sha256Hex(response.apiKey()));
        apiServer.verify();
    }

    @Test
    void rotateApiKeyRejectsInvalidUuidUnownedProjectInactiveProjectAndLostPushAccess() {
        assertThatThrownBy(() -> service.rotateApiKey(principal, "not-a-uuid"))
                .isInstanceOf(AppException.NotFound.class);

        UUID otherProject = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(otherProject, userId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.rotateApiKey(principal, otherProject.toString()))
                .isInstanceOf(AppException.NotFound.class);

        UUID inactiveProject = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(inactiveProject, userId))
                .thenReturn(Optional.of(sampleSummary(inactiveProject, false)));
        assertThatThrownBy(() -> service.rotateApiKey(principal, inactiveProject.toString()))
                .isInstanceOf(AppException.Conflict.class);

        UUID activeProject = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(activeProject, userId))
                .thenReturn(Optional.of(sampleSummary(activeProject, true)));
        when(installationRepository.findLinkedByUserIdAndId(userId, installUuid))
                .thenReturn(Optional.of(activeInstall));

        apiServer.expect(requestTo("https://api.github.com/user/installations/555/repositories?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {
                          "total_count": 1,
                          "repositories": [
                            {
                              "id": 77,
                              "full_name": "acme/orders-api",
                              "default_branch": "develop",
                              "private": true,
                              "permissions": { "push": false }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.rotateApiKey(principal, activeProject.toString()))
                .isInstanceOf(AppException.Forbidden.class);
        apiServer.verify();
    }

    @Test
    void deactivateProjectIsScopedAndIdempotent() {
        assertThatThrownBy(() -> service.deactivateProject(principal, "not-a-uuid"))
                .isInstanceOf(AppException.NotFound.class);

        UUID otherProject = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(otherProject, userId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deactivateProject(principal, otherProject.toString()))
                .isInstanceOf(AppException.NotFound.class);

        UUID alreadyInactiveId = UUID.randomUUID();
        ProjectSummary alreadyInactive = sampleSummary(alreadyInactiveId, false);
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(alreadyInactiveId, userId))
                .thenReturn(Optional.of(alreadyInactive));
        assertThat(service.deactivateProject(principal, alreadyInactiveId.toString()))
                .isEqualTo(alreadyInactive);
        verify(projectJdbcRepository, never()).deactivateByIdAndCreatedByUserId(alreadyInactiveId, userId);

        UUID activeId = UUID.randomUUID();
        ProjectSummary active = sampleSummary(activeId, true);
        ProjectSummary deactivated = sampleSummary(activeId, false);
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(activeId, userId))
                .thenReturn(Optional.of(active), Optional.of(deactivated));
        when(projectJdbcRepository.deactivateByIdAndCreatedByUserId(activeId, userId)).thenReturn(1);

        assertThat(service.deactivateProject(principal, activeId.toString()).isActive()).isFalse();
        verify(projectJdbcRepository).deactivateByIdAndCreatedByUserId(activeId, userId);
        verify(otlpStreamResolverService).evictByStream("rg_orders_api_deadbeef");
    }

    @Test
    void deleteProjectRequiresInactiveStateAndOwnership() {
        assertThatThrownBy(() -> service.deleteProject(principal, "not-a-uuid"))
                .isInstanceOf(AppException.NotFound.class);

        UUID otherProject = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(otherProject, userId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteProject(principal, otherProject.toString()))
                .isInstanceOf(AppException.NotFound.class);

        UUID activeId = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(activeId, userId))
                .thenReturn(Optional.of(sampleSummary(activeId, true)));
        assertThatThrownBy(() -> service.deleteProject(principal, activeId.toString()))
                .isInstanceOf(AppException.Conflict.class)
                .hasMessageContaining("Deactivate");
        verify(projectJdbcRepository, never()).deleteInactiveByIdAndCreatedByUserId(any(), any());

        UUID inactiveId = UUID.randomUUID();
        when(projectJdbcRepository.findSummaryByIdAndCreatedByUserId(inactiveId, userId))
                .thenReturn(Optional.of(sampleSummary(inactiveId, false)));
        when(projectJdbcRepository.deleteInactiveByIdAndCreatedByUserId(inactiveId, userId)).thenReturn(1);

        service.deleteProject(principal, inactiveId.toString());
        verify(projectJdbcRepository).deleteInactiveByIdAndCreatedByUserId(inactiveId, userId);
        verify(otlpStreamResolverService).evictByStream("rg_orders_api_deadbeef");
    }

    @Test
    void identifiersAlwaysSatisfyPostgresCheckConstraints() {
        String longUnicode = "🔥".repeat(5) + "  Very Long Service Name! --- With / Symbols @@@ " + "x".repeat(200);
        String slug = ProjectService.generateSlug(longUnicode);
        String stream = ProjectService.generateOpenObserveStream(longUnicode);

        assertThat(slug).matches("^[a-z0-9]+(?:-[a-z0-9]+)*$").hasSizeLessThanOrEqualTo(80);
        assertThat(stream).matches("^[a-z0-9][a-z0-9_]*$").hasSizeLessThanOrEqualTo(120);

        String onlySymbols = "!!!---🔥🔥🔥";
        assertThat(ProjectService.generateSlug(onlySymbols))
                .matches("^project-[0-9a-f]{8}$");
        assertThat(ProjectService.generateOpenObserveStream(onlySymbols))
                .matches("^rg_[0-9a-f]{8}$");
    }

    private ProjectSummary sampleSummary(UUID projectId, boolean isActive) {
        return new ProjectSummary(
                projectId,
                "orders-api-deadbeef",
                "Orders API",
                "rg_live_a1b2c3d4",
                installUuid,
                77L,
                "acme/orders-api",
                "develop",
                "alice@acme.com",
                "rg_orders_api_deadbeef",
                isActive,
                userId,
                NOW,
                NOW
        );
    }

    private void verifyNoInteractionsSafe() {
        verify(tokenService, never()).executeWithUserToken(any(), any());
        verify(installationRepository, never()).findLinkedByUserIdAndId(any(), any());
    }
}
