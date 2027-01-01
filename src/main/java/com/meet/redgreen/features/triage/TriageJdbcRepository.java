package com.meet.redgreen.features.triage;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class TriageJdbcRepository {
    private final JdbcClient db;

    record Job(UUID id, int attempt, Instant occurred, String stream, String trace, String stack,
               String logs, String summary, String cause, String email, String repo) {}

    Optional<Job> claim() {
        return db.sql("""
                WITH next_job AS (
                    SELECT i.id, p.openobserve_stream, p.alert_email, p.repo_full_name,
                           i.first_occurred_at AS occurred
                    FROM incidents i JOIN projects p ON p.id = i.project_id
                    JOIN github_installations g ON g.id = p.github_installation_id
                    WHERE i.status = 'DETECTED' AND i.triage_due_at <= now()
                      AND p.is_active AND g.status = 'ACTIVE'
                    ORDER BY i.triage_due_at LIMIT 1 FOR UPDATE OF i SKIP LOCKED
                )
                UPDATE incidents i SET
                    triage_attempts = triage_attempts + 1, triage_due_at = now() + interval '5 minutes'
                FROM next_job n WHERE i.id = n.id
                RETURNING i.*, n.occurred, n.openobserve_stream, n.alert_email, n.repo_full_name
                """).query((r, row) -> new Job(r.getObject("id", UUID.class),
                r.getInt("triage_attempts"), r.getObject("occurred", OffsetDateTime.class).toInstant(),
                r.getString("openobserve_stream"), r.getString("trace_id"), r.getString("stack_trace"),
                r.getString("recent_logs"), r.getString("llm_summary"), r.getString("llm_root_cause"),
                r.getString("alert_email"), r.getString("repo_full_name"))).optional();
    }

    private JdbcClient.StatementSpec update(Job job, String assignments) {
        return db.sql("UPDATE incidents SET " + assignments +
                        " WHERE id = :id AND triage_attempts = :attempt AND status = 'DETECTED'")
                .param("id", job.id()).param("attempt", job.attempt());
    }

    boolean saveLogs(Job job, String logs) {
        return update(job, "recent_logs = :logs, logs_fetched_at = now()")
                .param("logs", logs).update() == 1;
    }

    boolean saveAnalysis(Job job, TriageWorker.Analysis result) {
        return update(job, """
                llm_summary = :summary, llm_root_cause = :cause, suspected_file = :file, suspected_line = :line
                """).param("summary", result.summary()).param("cause", result.rootCause())
                .param("file", result.file()).param("line", result.line()).update() == 1;
    }

    void retry(Job job) {
        update(job, """
                triage_due_at = now() + interval '30 seconds',
                status = CASE WHEN triage_attempts >= 5 THEN 'FAILED' ELSE 'DETECTED' END
                """).update();
    }

    boolean markNotified(Job job) {
        return db.sql("""
                UPDATE incidents i SET status = 'NOTIFIED', notified_at = now(), triage_due_at = NULL
                FROM projects p JOIN github_installations g ON g.id = p.github_installation_id
                WHERE i.id = :id AND i.triage_attempts = :attempt AND i.status = 'DETECTED'
                  AND i.project_id = p.id AND p.is_active AND p.alert_email = :email AND g.status = 'ACTIVE'
                """).param("id", job.id()).param("attempt", job.attempt())
                .param("email", job.email()).update() == 1;
    }

    void insertToken(Job job, String action, String hash) {
        db.sql("""
                INSERT INTO approval_tokens (incident_id, token_hash, action, sent_to_email, expires_at)
                VALUES (:id, :hash, :action, :email, now() + interval '24 hours')
                """).param("id", job.id()).param("hash", hash).param("action", action)
                .param("email", job.email()).update();
    }
}
