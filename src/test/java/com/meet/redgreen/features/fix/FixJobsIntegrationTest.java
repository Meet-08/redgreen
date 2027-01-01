package com.meet.redgreen.features.fix;

import com.meet.redgreen.util.CryptoUtils;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FixJobsIntegrationTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "RG_DISPATCH_CHECK", matches = "true")
    void expiresOnlyUnclaimedApprovalsAndQueuesOneNotice() throws Exception {
        String schema = "check_" + CryptoUtils.randomHex(8);
        var ds = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/postgres?currentSchema=" + schema,
                "postgres", "localcheck");
        Flyway.configure().dataSource(ds).schemas(schema).load().migrate();
        var db = JdbcClient.create(ds);
        var jobs = new FixJobs(db);
        db.sql("""
                WITH g AS (
                    INSERT INTO github_installations(installation_id, account_id, account_login, account_type, status)
                    VALUES (1, 1, 'test', 'USER', 'ACTIVE') RETURNING id
                )
                INSERT INTO projects(slug, name, api_key_prefix, api_key_hash, repo_full_name, alert_email,
                                     openobserve_stream, github_installation_id, github_repo_id)
                SELECT 'demo','demo','rg', repeat('a',64),'test/demo','dev@example.test','demo',id,1 FROM g
                """).update();
        var incident = db.sql("""
                INSERT INTO incidents(project_id, fingerprint, stack_trace, status)
                SELECT id, repeat('b',64), 'trace', 'APPROVED' FROM projects RETURNING id
                """).query(UUID.class).single();
        var run = db.sql("""
                INSERT INTO approval_tokens(incident_id, token_hash, action, sent_to_email, created_at, expires_at, used_at)
                VALUES (?, repeat('c',64), 'APPROVE', 'dev@example.test', now()-interval '2 hours',
                        now()+interval '1 day', now()) RETURNING id
                """).param(incident).query(UUID.class).single();
        assertTrue(jobs.expireWaiting().isEmpty());
        db.sql("UPDATE approval_tokens SET used_at=now()-interval '1 hour'").update();
        assertTrue(jobs.claim(run).isEmpty());
        try (var connection = ds.getConnection(); var lock = connection.createStatement()) {
            connection.setAutoCommit(false);
            lock.execute("SELECT id FROM incidents FOR UPDATE");
            assertTrue(jobs.expireWaiting().isEmpty());
            connection.rollback();
        }
        assertEquals(List.of(run), jobs.expireWaiting());
        assertTrue(jobs.expireWaiting().isEmpty());
        assertEquals("FAILED", db.sql("SELECT status FROM incidents").query(String.class).single());
        var notice = jobs.claimNotice().orElseThrow();
        assertEquals(run, notice.run());
        assertEquals(incident, notice.incident());
        assertEquals("TIMED_OUT", notice.status());
        assertEquals(FixFailure.DISPATCH_TIMEOUT, notice.failure());
        assertTrue(jobs.claimNotice().isEmpty());
    }
}
