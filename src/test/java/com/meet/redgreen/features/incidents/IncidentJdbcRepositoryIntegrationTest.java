package com.meet.redgreen.features.incidents;

import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentPage;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentUpsertResult;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Live PostgreSQL test verifying dedup upsert SQL, partial unique index behavior,
 * concurrency safety, out-of-order timestamp/commit handling, reopening after resolution,
 * JSONB storage, and pagination. Uses an isolated temporary schema dropped after each test.
 */
class IncidentJdbcRepositoryIntegrationTest {

    private String baseUrl;
    private String user;
    private String password;
    private String schema;
    private JdbcClient jdbcClient;
    private IncidentJdbcRepository repository;
    private UUID userId;
    private UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        baseUrl = firstNonBlank(System.getenv("DATABASE_URL"), "jdbc:postgresql://localhost:5432/redgreen");
        user = firstNonBlank(System.getenv("DATABASE_USER"), "postgres");
        password = firstNonBlank(System.getenv("DATABASE_PASSWORD"), "postgres");

        boolean reachable = false;
        try (Connection conn = DriverManager.getConnection(baseUrl, user, password)) {
            reachable = conn.isValid(2);
        } catch (Exception ignored) {
            // Leave reachable = false; unit/slice runs without Postgres skip cleanly.
        }
        assumeTrue(reachable, "PostgreSQL is not reachable at " + baseUrl);

        schema = "rg_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection conn = DriverManager.getConnection(baseUrl, user, password);
             Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
        }

        String schemaUrl = appendCurrentSchema(baseUrl, schema);
        Flyway.configure()
                .dataSource(schemaUrl, user, password)
                .schemas(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        DriverManagerDataSource ds = new DriverManagerDataSource(schemaUrl, user, password);
        jdbcClient = JdbcClient.create(ds);
        repository = new IncidentJdbcRepository(jdbcClient);

        userId = jdbcClient.sql("""
                        INSERT INTO users (github_user_id, github_login)
                        VALUES (101, 'alice')
                        RETURNING id
                        """)
                .query(UUID.class)
                .single();
        UUID installationId = jdbcClient.sql("""
                        INSERT INTO github_installations (installation_id, account_id, account_login, account_type, status)
                        VALUES (555, 999, 'acme', 'ORGANIZATION', 'ACTIVE')
                        RETURNING id
                        """)
                .query(UUID.class)
                .single();
        jdbcClient.sql("INSERT INTO user_github_installations (user_id, installation_id) VALUES (?, ?)")
                .params(userId, installationId).update();
        projectId = jdbcClient.sql("""
                        INSERT INTO projects (
                            slug, name, api_key_prefix, api_key_hash,
                            github_installation_id, github_repo_id, repo_full_name,
                            default_branch, alert_email, openobserve_stream, created_by_user_id
                        )
                        VALUES (
                            'orders-api-1234', 'Orders API', 'rg_live_12345678', :hash,
                            :installationId, 42, 'acme/orders-api',
                            'main', 'alerts@acme.com', 'rg_orders_1234', :userId
                        )
                        RETURNING id
                        """)
                .param("hash", "a".repeat(64))
                .param("installationId", installationId)
                .param("userId", userId)
                .query(UUID.class)
                .single();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (schema == null) {
            return;
        }
        try (Connection conn = DriverManager.getConnection(baseUrl, user, password);
             Statement st = conn.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void upsertDeduplicatesUpdatesLatestCommitPreservesNewerTimestampReopensAfterResolvedAndStoresJson()
            throws Exception {
        String fingerprint = "b".repeat(64);
        Instant t1 = Instant.parse("2026-12-31T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-31T10:05:00Z");
        Instant tOlder = Instant.parse("2026-12-31T09:59:00Z");

        IncidentUpsertResult first = repository.upsertOpenIncident(
                projectId, "production", fingerprint, "LOW", "trace-1",
                "NullPointerException", "boom", "stack-1", "POST", "/orders",
                "aaaa111", "{\"order_id\":\"ord_1\"}", t1
        );
        assertThat(first.isNewIncident()).isTrue();
        assertThat(first.occurrenceCount()).isEqualTo(1L);

        // Newer duplicate updates commit SHA, timestamp, and escalates severity.
        IncidentUpsertResult second = repository.upsertOpenIncident(
                projectId, "production", fingerprint, "CRITICAL", "trace-2",
                "NullPointerException", "boom", "stack-2", "POST", "/orders",
                "bbbb222", "{\"ignored\":true}", t2
        );
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.isNewIncident()).isFalse();
        assertThat(second.occurrenceCount()).isEqualTo(2L);

        // Delayed older duplicate must not move last_occurred_at or latest_commit_sha backward.
        IncidentUpsertResult delayed = repository.upsertOpenIncident(
                projectId, "production", fingerprint, "MEDIUM", null,
                "NullPointerException", "boom", "stack-old", "POST", "/orders",
                "0000000", "{}", tOlder
        );
        assertThat(delayed.id()).isEqualTo(first.id());
        assertThat(delayed.isNewIncident()).isFalse();
        assertThat(delayed.occurrenceCount()).isEqualTo(3L);

        IncidentDetail detail = repository.findDetailByIdAndOwner(first.id(), userId).orElseThrow();
        assertThat(detail.latestCommitSha()).isEqualTo("bbbb222");
        assertThat(detail.lastOccurredAt()).isEqualTo(t2);
        assertThat(detail.severity()).isEqualTo("CRITICAL");
        assertThat(detail.traceId()).isEqualTo("trace-1");
        assertThat(detail.requestContextJson()).contains("\"ord_1\"").doesNotContain("ignored");

        // Concurrent duplicates produce exactly one row increment per call and never report is_new_incident.
        int concurrentCalls = 8;
        try (ExecutorService pool = Executors.newFixedThreadPool(concurrentCalls)) {
            List<Callable<IncidentUpsertResult>> tasks = new ArrayList<>();
            for (int i = 0; i < concurrentCalls; i++) {
                Instant ts = t2.plusSeconds(i + 1);
                tasks.add(() -> repository.upsertOpenIncident(
                        projectId, "production", fingerprint, "HIGH", null,
                        "NullPointerException", "boom", "stack", "POST", "/orders",
                        null, "{}", ts
                ));
            }
            List<Future<IncidentUpsertResult>> futures = pool.invokeAll(tasks);
            for (Future<IncidentUpsertResult> f : futures) {
                IncidentUpsertResult res = f.get();
                assertThat(res.id()).isEqualTo(first.id());
                assertThat(res.isNewIncident()).isFalse();
            }
        }
        IncidentDetail afterStorm = repository.findDetailByIdAndOwner(first.id(), userId).orElseThrow();
        assertThat(afterStorm.occurrenceCount()).isEqualTo(3L + concurrentCalls);

        // Resolving closes the active row; a subsequent report reopens a brand-new incident.
        jdbcClient.sql("UPDATE incidents SET status = 'RESOLVED' WHERE id = :id")
                .param("id", first.id())
                .update();
        IncidentUpsertResult reopened = repository.upsertOpenIncident(
                projectId, "production", fingerprint, "HIGH", "trace-reopen",
                "NullPointerException", "boom", "stack-reopen", "POST", "/orders",
                "cccc333", "{\"reopened\":true}", t2.plusSeconds(60)
        );
        assertThat(reopened.id()).isNotEqualTo(first.id());
        assertThat(reopened.isNewIncident()).isTrue();
        assertThat(reopened.occurrenceCount()).isEqualTo(1L);
    }

    @Test
    void removingOrganizationLinkHidesIncidentsCountsAndFilterOptions() {
        UUID id = repository.upsertOpenIncident(projectId, "staging", "b".repeat(64), "HIGH", null,
                "Error", "msg", "stack", "GET", "/test", null, "{}", Instant.now()).id();
        assertThat(repository.findDetailByIdAndOwner(id, userId)).isPresent();
        assertThat(repository.findByOwner(userId, null, null, null, 1, 10).items()).hasSize(1);
        assertThat(repository.countOpenByProjectForOwner(userId)).containsEntry(projectId, 1L);
        assertThat(repository.findDistinctEnvironmentsForOwner(userId)).containsExactly("staging");
        assertThat(repository.findProjectsForOwner(userId)).extracting("id").containsExactly(projectId);

        jdbcClient.sql("DELETE FROM user_github_installations WHERE user_id = ?").param(userId).update();
        assertThat(repository.findDetailByIdAndOwner(id, userId)).isEmpty();
        assertThat(repository.findByOwner(userId, null, null, null, 1, 10).items()).isEmpty();
        assertThat(repository.findByOwner(userId, projectId, "DETECTED", "staging", 1, 10).items()).isEmpty();
        assertThat(repository.countOpenByProjectForOwner(userId)).isEmpty();
        assertThat(repository.findDistinctEnvironmentsForOwner(userId)).isEmpty();
        assertThat(repository.findProjectsForOwner(userId)).isEmpty();

        jdbcClient.sql("UPDATE github_installations SET account_type = 'USER'").update();
        assertThat(repository.findByOwner(userId, null, null, null, 1, 10).items()).hasSize(1);
        assertThat(repository.findByOwner(UUID.randomUUID(), null, null, null, 1, 10).items()).isEmpty();
    }

    @Test
    void findByOwnerPaginatesDeterministically() {
        Instant base = Instant.parse("2026-12-31T12:00:00Z");
        for (int i = 0; i < 5; i++) {
            String fp = String.format("%064x", i + 1);
            repository.upsertOpenIncident(
                    projectId, "staging", fp, "HIGH", null,
                    "Error" + i, "msg", "stack", "GET", "/test/" + i,
                    null, "{}", base.plusSeconds(i)
            );
        }

        IncidentPage page1 = repository.findByOwner(userId, projectId, null, "staging", 1, 2);
        assertThat(page1.items()).hasSize(2);
        assertThat(page1.hasPrevious()).isFalse();
        assertThat(page1.hasNext()).isTrue();

        IncidentPage page2 = repository.findByOwner(userId, projectId, null, "staging", 2, 2);
        assertThat(page2.items()).hasSize(2);
        assertThat(page2.hasPrevious()).isTrue();
        assertThat(page2.hasNext()).isTrue();

        IncidentPage page3 = repository.findByOwner(userId, projectId, null, "staging", 3, 2);
        assertThat(page3.items()).hasSize(1);
        assertThat(page3.hasPrevious()).isTrue();
        assertThat(page3.hasNext()).isFalse();
    }

    private static String appendCurrentSchema(String url, String schema) {
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
