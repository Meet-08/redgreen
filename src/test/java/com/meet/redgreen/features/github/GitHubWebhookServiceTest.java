package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.util.CryptoUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GitHubWebhookServiceTest {

    private static final String SECRET = "super-secret-webhook";

    private InMemoryStore store;
    private GitHubInstallationRepository repository;
    private ProjectJdbcRepository projectJdbcRepository;
    private GitHubWebhookService service;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(
                new AppProperties.GitHub(
                        1L, "client-id", "client-secret", SECRET,
                        null, "dummy-base64", "https://api.github.com", "https://github.com", "redgreen-app"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                Base64.getEncoder().encodeToString(new byte[32]),
                new AppProperties.Session(null, null, null)
        );
        store = new InMemoryStore();
        repository = mock(GitHubInstallationRepository.class);
        projectJdbcRepository = mock(ProjectJdbcRepository.class);
        when(repository.updateStatusIfNotDeleted(anyLong(), anyString()))
                .thenAnswer(inv -> store.updateStatusIfNotDeleted(inv.getArgument(0), inv.getArgument(1)));
        when(repository.findByInstallationId(anyLong()))
                .thenAnswer(inv -> store.findByInstallationId(inv.getArgument(0))
                        .map(r -> new GitHubInstallationEntity(
                                r.id(), r.installationId(), r.accountId(),
                                r.accountLogin(), r.accountType(), r.status(), null, null
                        )));

        service = new GitHubWebhookService(
                props, repository, store.asJdbcRepository(), projectJdbcRepository, new ObjectMapper()
        );
    }

    @Test
    void invalidSignatureThrowsUnauthorized() {
        byte[] body = "{\"zen\":\"keep it logically awesome\"}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.handleWebhook("ping", "sha256=" + "a".repeat(64), body))
                .isInstanceOf(AppException.Unauthorized.class);
        assertThatThrownBy(() -> service.handleWebhook("ping", null, body))
                .isInstanceOf(AppException.Unauthorized.class);
    }

    @Test
    void deletedInstallationCannotBeResurrectedByUnsuspend() {
        byte[] created = installationPayload("created", 100L, 42L, "acme", "Organization");
        byte[] deleted = installationPayload("deleted", 100L, 42L, "acme", "Organization");
        byte[] unsuspend = installationPayload("unsuspend", 100L, 42L, "acme", "Organization");

        service.handleWebhook("installation", sign(created), created);
        assertThat(store.findByInstallationId(100L)).get()
                .extracting(InstallationRecord::status).isEqualTo("ACTIVE");

        service.handleWebhook("installation", sign(deleted), deleted);
        assertThat(store.findByInstallationId(100L)).get()
                .extracting(InstallationRecord::status).isEqualTo("DELETED");

        service.handleWebhook("installation", sign(unsuspend), unsuspend);
        assertThat(store.findByInstallationId(100L)).get()
                .extracting(InstallationRecord::status).isEqualTo("DELETED");
    }

    @Test
    void outOfOrderReinstallRetiresOlderAndIgnoresStaleLowerId() {
        byte[] newer = installationPayload("created", 200L, 77L, "octo", "User");
        byte[] stale = installationPayload("created", 100L, 77L, "octo", "User");
        byte[] newest = installationPayload("created", 300L, 77L, "octo", "User");

        service.handleWebhook("installation", sign(newer), newer);
        service.handleWebhook("installation", sign(stale), stale);

        assertThat(store.findByInstallationId(200L)).get()
                .extracting(InstallationRecord::status).isEqualTo("ACTIVE");
        assertThat(store.findByInstallationId(100L)).isEmpty();

        service.handleWebhook("installation", sign(newest), newest);
        assertThat(store.findByInstallationId(200L)).get()
                .extracting(InstallationRecord::status).isEqualTo("DELETED");
        assertThat(store.findByInstallationId(300L)).get()
                .extracting(InstallationRecord::status).isEqualTo("ACTIVE");
        assertThat(store.countNonDeletedForAccount(77L)).isEqualTo(1);
    }

    @Test
    void unknownEventReturnsCleanly() {
        byte[] body = "{\"action\":\"opened\"}".getBytes(StandardCharsets.UTF_8);
        assertThatCode(() -> service.handleWebhook("issues", sign(body), body))
                .doesNotThrowAnyException();
    }

    @Test
    void deletedInstallationDeactivatesLinkedProjectsByInternalUuid() {
        byte[] created = installationPayload("created", 500L, 42L, "acme", "Organization");
        byte[] deleted = installationPayload("deleted", 500L, 42L, "acme", "Organization");

        service.handleWebhook("installation", sign(created), created);
        UUID internalUuid = store.findByInstallationId(500L).orElseThrow().id();

        service.handleWebhook("installation", sign(deleted), deleted);
        InOrder order = inOrder(projectJdbcRepository);
        order.verify(projectJdbcRepository).lockInstallationForProjects(internalUuid);
        order.verify(projectJdbcRepository).deactivateByInstallationId(internalUuid);
    }

    @Test
    void deletedInstallationWithoutAccountStillDeactivatesExistingInstallationProjects() {
        byte[] created = installationPayload("created", 501L, 43L, "acme", "Organization");
        service.handleWebhook("installation", sign(created), created);
        UUID internalUuid = store.findByInstallationId(501L).orElseThrow().id();

        byte[] deletedNoAccount = """
                {
                  "action": "deleted",
                  "installation": { "id": 501 }
                }
                """.getBytes(StandardCharsets.UTF_8);
        service.handleWebhook("installation", sign(deletedNoAccount), deletedNoAccount);

        assertThat(store.findByInstallationId(501L)).get()
                .extracting(InstallationRecord::status).isEqualTo("DELETED");
        verify(projectJdbcRepository).deactivateByInstallationId(internalUuid);
    }

    @Test
    void repositoriesRemovedDeactivatesMatchingProjectsWithDistinctPositiveIds() {
        byte[] created = installationPayload("created", 600L, 44L, "acme", "Organization");
        service.handleWebhook("installation", sign(created), created);
        UUID internalUuid = store.findByInstallationId(600L).orElseThrow().id();

        byte[] removed = """
                {
                  "action": "removed",
                  "installation": { "id": 600 },
                  "repositories_removed": [
                    { "id": 10, "full_name": "acme/a" },
                    { "id": 10, "full_name": "acme/a" },
                    { "id": 20, "full_name": "acme/b" },
                    { "id": 0, "full_name": "acme/bad" }
                  ]
                }
                """.getBytes(StandardCharsets.UTF_8);
        service.handleWebhook("installation_repositories", sign(removed), removed);

        InOrder order = inOrder(projectJdbcRepository);
        order.verify(projectJdbcRepository).lockInstallationForProjects(internalUuid);
        order.verify(projectJdbcRepository).bumpRepoRemovalVersion(internalUuid);
        order.verify(projectJdbcRepository).deactivateByInstallationIdAndRepoIds(internalUuid, List.of(10L, 20L));
    }

    @Test
    void repositoriesRemovedWithEmptyOrUnknownInstallationSkipsDeactivation() {
        byte[] emptyRemoved = """
                {
                  "action": "removed",
                  "installation": { "id": 700 },
                  "repositories_removed": []
                }
                """.getBytes(StandardCharsets.UTF_8);
        service.handleWebhook("installation_repositories", sign(emptyRemoved), emptyRemoved);
        verifyNoInteractions(projectJdbcRepository);

        byte[] unknownInstall = """
                {
                  "action": "removed",
                  "installation": { "id": 99999 },
                  "repositories_removed": [{ "id": 10, "full_name": "ghost/repo" }]
                }
                """.getBytes(StandardCharsets.UTF_8);
        service.handleWebhook("installation_repositories", sign(unknownInstall), unknownInstall);
        verify(projectJdbcRepository, never()).deactivateByInstallationIdAndRepoIds(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyCollection()
        );
    }

    private static String sign(byte[] body) {
        return "sha256=" + CryptoUtils.hmacSha256Hex(SECRET, body);
    }

    private static byte[] installationPayload(
            String action, long installationId, long accountId, String login, String type
    ) {
        String json = """
                {
                  "action": "%s",
                  "installation": {
                    "id": %d,
                    "account": {
                      "id": %d,
                      "login": "%s",
                      "type": "%s"
                    }
                  }
                }
                """.formatted(action, installationId, accountId, login, type);
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static final class InMemoryStore {
        private final Map<Long, InstallationRecord> byInstallationId = new HashMap<>();

        GitHubInstallationJdbcRepository asJdbcRepository() {
            return new GitHubInstallationJdbcRepository(null) {
                @Override
                public Optional<InstallationRecord> upsertInstallation(
                        long installationId, long accountId, String accountLogin,
                        String accountType, String incomingStatus
                ) {
                    return InMemoryStore.this.upsertInstallation(
                            installationId, accountId, accountLogin, accountType, incomingStatus
                    );
                }
            };
        }

        Optional<InstallationRecord> findByInstallationId(long installationId) {
            return Optional.ofNullable(byInstallationId.get(installationId));
        }

        Optional<InstallationRecord> upsertInstallation(
                long installationId, long accountId, String accountLogin, String accountType, String incomingStatus
        ) {
            InstallationRecord existing = byInstallationId.get(installationId);
            if (existing != null) {
                if (GitHubInstallationRepository.STATUS_DELETED.equals(existing.status())) {
                    return Optional.of(existing);
                }
                InstallationRecord updated = new InstallationRecord(
                        existing.id(), installationId, accountId, accountLogin, accountType, incomingStatus
                );
                byInstallationId.put(installationId, updated);
                return Optional.of(updated);
            }
            if (!GitHubInstallationRepository.STATUS_DELETED.equals(incomingStatus)) {
                InstallationRecord activeForAccount = byInstallationId.values().stream()
                        .filter(r -> r.accountId() == accountId
                                && !GitHubInstallationRepository.STATUS_DELETED.equals(r.status()))
                        .findFirst()
                        .orElse(null);
                if (activeForAccount != null) {
                    if (installationId < activeForAccount.installationId()) {
                        return Optional.empty();
                    }
                    byInstallationId.put(activeForAccount.installationId(), new InstallationRecord(
                            activeForAccount.id(), activeForAccount.installationId(), activeForAccount.accountId(),
                            activeForAccount.accountLogin(), activeForAccount.accountType(),
                            GitHubInstallationRepository.STATUS_DELETED
                    ));
                }
            }
            InstallationRecord created = new InstallationRecord(
                    UUID.randomUUID(), installationId, accountId, accountLogin, accountType, incomingStatus
            );
            byInstallationId.put(installationId, created);
            return Optional.of(created);
        }

        int updateStatusIfNotDeleted(long installationId, String newStatus) {
            InstallationRecord existing = byInstallationId.get(installationId);
            if (existing == null || GitHubInstallationRepository.STATUS_DELETED.equals(existing.status())) {
                return 0;
            }
            byInstallationId.put(installationId, new InstallationRecord(
                    existing.id(), existing.installationId(), existing.accountId(),
                    existing.accountLogin(), existing.accountType(), newStatus
            ));
            return 1;
        }

        long countNonDeletedForAccount(long accountId) {
            return byInstallationId.values().stream()
                    .filter(r -> r.accountId() == accountId
                            && !GitHubInstallationRepository.STATUS_DELETED.equals(r.status()))
                    .count();
        }
    }
}
