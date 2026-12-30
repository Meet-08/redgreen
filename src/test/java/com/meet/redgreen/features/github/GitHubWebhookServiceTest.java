package com.meet.redgreen.features.github;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.util.CryptoUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitHubWebhookServiceTest {

    private static final String SECRET = "super-secret-webhook";

    private InMemoryStore store;
    private GitHubWebhookService service;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(
                new AppProperties.GitHub(
                        1L, "client-id", "client-secret", SECRET,
                        null, "dummy-base64", "https://api.github.com", "https://github.com"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                Base64.getEncoder().encodeToString(new byte[32]),
                new AppProperties.Session(null, null, null)
        );
        store = new InMemoryStore();
        GitHubInstallationRepository repository = mock(GitHubInstallationRepository.class);
        when(repository.updateStatusIfNotDeleted(anyLong(), anyString()))
                .thenAnswer(inv -> store.updateStatusIfNotDeleted(inv.getArgument(0), inv.getArgument(1)));

        service = new GitHubWebhookService(props, repository, store.asJdbcRepository(), new ObjectMapper());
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
