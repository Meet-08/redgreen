package com.meet.redgreen.features.fix;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Repository
@RequiredArgsConstructor
class FixJobs {
    private final JdbcClient db;

    record Job(UUID run, UUID incident, UUID project, UUID installation, long repoId, String repo,
               String base, String sha, String context) {
        String branch() { return "redgreen/fix-" + run; }
        @Override public String toString() { return "Job[" + run + "]"; }
    }

    // Lock the same incident as claim(). Only the latest consumed approval can time out.
    List<UUID> expireWaiting() {
        return db.sql("""
                WITH waiting AS (
                    SELECT i.id AS incident_id, t.id AS run_id, coalesce(i.latest_commit_sha, 'HEAD') AS sha
                    FROM incidents i
                    CROSS JOIN LATERAL (
                        SELECT id, used_at FROM approval_tokens
                        WHERE incident_id=i.id AND action='APPROVE' AND used_at < expires_at
                        ORDER BY used_at DESC, id DESC LIMIT 1
                    ) t
                    WHERE i.status='APPROVED' AND t.used_at <= now() - interval '1 hour'
                      AND NOT EXISTS (SELECT 1 FROM fix_runs WHERE triggered_by_token_id=t.id OR id=t.id)
                    FOR UPDATE OF i SKIP LOCKED
                ), expired AS (
                    INSERT INTO fix_runs(id, incident_id, triggered_by_token_id, attempt_number, status,
                                         base_commit_sha, completed_at, error_reason, pr_email_due_at)
                    SELECT run_id, incident_id, run_id,
                           (SELECT coalesce(max(attempt_number),0)+1 FROM fix_runs f WHERE f.incident_id=w.incident_id),
                           'TIMED_OUT', sha, now(), 'DISPATCH_TIMEOUT', now()
                    FROM waiting w
                    RETURNING id, incident_id
                )
                UPDATE incidents i SET status='FAILED' FROM expired e WHERE i.id=e.incident_id
                RETURNING e.id
                """).query(UUID.class).list();
    }

    // A crashed backend must never replay a consumed approval or republish an ambiguous PR.
    List<UUID> expire() {
        return db.sql("""
                WITH expired AS (
                    UPDATE fix_runs SET status='TIMED_OUT', completed_at=now(), error_reason='EXPIRED',
                        pr_email_due_at=now()
                    WHERE status IN ('RUNNING','RED_VERIFIED','GREEN_VERIFIED')
                      AND id=triggered_by_token_id AND started_at < now() - interval '3 hours'
                    RETURNING id, incident_id
                ), closed AS (
                    UPDATE incidents SET status='FAILED' WHERE status='FIXING' AND id IN (SELECT incident_id FROM expired)
                )
                SELECT id FROM expired
                """).query(UUID.class).list();
    }

    @Transactional
    public Optional<Job> claim(UUID run) {
        var job = db.sql("""
                SELECT i.id, i.project_id, p.github_installation_id, p.github_repo_id, p.repo_full_name,
                       p.default_branch, coalesce(i.latest_commit_sha, 'HEAD') AS sha,
                       concat_ws(chr(10), i.suspected_file, i.llm_summary, i.llm_root_cause, left(i.stack_trace, 8000)) AS context
                FROM approval_tokens t JOIN incidents i ON i.id=t.incident_id
                JOIN projects p ON p.id=i.project_id JOIN github_installations g ON g.id=p.github_installation_id
                WHERE t.id=:run AND t.action='APPROVE' AND t.used_at < t.expires_at
                  AND t.used_at > now() - interval '1 hour' AND t.sent_to_email=p.alert_email
                  AND i.status='APPROVED' AND p.is_active AND g.status='ACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM fix_runs WHERE id=:run)
                FOR UPDATE OF i SKIP LOCKED
                """).param("run", run).query((r, n) -> new Job(run, r.getObject(1, UUID.class),
                r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getLong(4), r.getString(5),
                r.getString(6), r.getString(7), r.getString(8))).optional();
        job.ifPresent(j -> {
            db.sql("""
                    INSERT INTO fix_runs(id, incident_id, triggered_by_token_id, attempt_number, status,
                                         base_commit_sha, branch_name, started_at, phase)
                    SELECT :run, :incident, :run, coalesce(max(attempt_number),0)+1, 'RUNNING', :sha, :branch, now(), 'CHECKOUT'
                    FROM fix_runs WHERE incident_id=:incident
                    """).param("run", run).param("incident", j.incident()).param("sha", j.sha())
                    .param("branch", j.branch()).update();
            db.sql("UPDATE incidents SET status='FIXING' WHERE id=:id").param("id", j.incident()).update();
        });
        return job;
    }

    void pin(Job j, String sha) {
        db.sql("UPDATE fix_runs SET base_commit_sha=:sha, phase='SANDBOX' WHERE id=:run")
                .param("sha", sha).param("run", j.run()).update();
    }

    void progress(Job j, FixPhase phase, Integer attempt, Integer baseline) {
        db.sql("""
                UPDATE fix_runs SET phase=:phase, phase_attempt=:attempt, baseline_exit=:baseline
                WHERE id=:run AND status IN ('RUNNING','RED_VERIFIED')
                """).param("phase", phase.name()).param("attempt", attempt)
                .param("baseline", baseline).param("run", j.run()).update();
    }

    void freeze(Job j, String path) {
        db.sql("""
                UPDATE fix_runs SET status='RED_VERIFIED', test_file_path=:path,
                    red_test_output='Expected failure observed (exit 1)' WHERE id=:run AND status='RUNNING'
                """).param("path", path).param("run", j.run()).update();
    }

    boolean verified(Job j, FixLoop.Verified proof) {
        return db.sql("""
                UPDATE fix_runs f SET status='GREEN_VERIFIED', phase='PUBLISH', phase_attempt=NULL, exit_code=0,
                    green_test_output=:proof, changed_files=jsonb_build_array(CAST(:test AS text), CAST(:source AS text))
                FROM incidents i JOIN projects p ON p.id=i.project_id
                JOIN github_installations g ON g.id=p.github_installation_id
                WHERE f.id=:run AND f.status='RED_VERIFIED' AND i.id=f.incident_id AND i.status='FIXING'
                  AND p.is_active AND g.status='ACTIVE' AND g.id=:installation AND p.github_repo_id=:repo
                  AND p.default_branch=:base AND p.repo_full_name=:name
                """).param("run", j.run()).param("installation", j.installation()).param("repo", j.repoId())
                .param("base", j.base()).param("name", j.repo()).param("test", proof.test()).param("source", proof.source())
                .param("proof", "Baseline exit " + proof.baseline() + ", regression and full suite passed").update() == 1;
    }

    static final int MAX_EMAIL_ATTEMPTS = 5;

    // V8's delivery columns track one terminal notification per run, including failures.
    record RunNotice(UUID run, UUID incident, String repo, Integer number, String email, int attempt,
                     String status, FixPhase phase, Integer phaseAttempt, FixFailure failure) {
        boolean opened() { return "PR_OPENED".equals(status); }

        String step() {
            if (failure.step != null) return failure.step;
            String label = phase == null ? "Last step unavailable" : phase.label;
            return phaseAttempt == null ? label : label + " (attempt " + phaseAttempt + ")";
        }

        @Override public String toString() { return "RunNotice[" + run + "]"; }
    }

    // Lease a committed notification without holding a DB connection during SMTP.
    Optional<RunNotice> claimNotice() {
        return db.sql("""
                WITH pending AS (
                    SELECT f.id, p.alert_email, p.repo_full_name
                    FROM fix_runs f JOIN incidents i ON i.id=f.incident_id
                    JOIN projects p ON p.id=i.project_id
                    JOIN github_installations g ON g.id=p.github_installation_id
                    WHERE f.status IN ('PR_OPENED','FAILED','TIMED_OUT') AND f.pr_email_due_at <= now()
                      AND f.pr_email_sent_at IS NULL AND f.pr_email_attempts < :maxAttempts
                      AND p.is_active AND g.status='ACTIVE'
                      AND (f.status <> 'PR_OPENED' OR
                           f.pr_url=concat('https://github.com/', p.repo_full_name, '/pull/', f.pr_number))
                    ORDER BY f.pr_email_due_at, f.id LIMIT 1 FOR UPDATE OF f SKIP LOCKED
                )
                UPDATE fix_runs f SET pr_email_attempts=f.pr_email_attempts+1,
                    pr_email_due_at=now() + interval '5 minutes'
                FROM pending WHERE f.id=pending.id
                RETURNING f.id, f.incident_id, pending.repo_full_name, f.pr_number,
                          pending.alert_email, f.pr_email_attempts, f.status, f.phase, f.phase_attempt, f.error_reason
                """).param("maxAttempts", MAX_EMAIL_ATTEMPTS).query((r, n) -> new RunNotice(
                r.getObject("id", UUID.class), r.getObject("incident_id", UUID.class), r.getString("repo_full_name"),
                r.getObject("pr_number", Integer.class), r.getString("alert_email"), r.getInt("pr_email_attempts"),
                r.getString("status"), r.getString("phase") == null ? null : FixPhase.valueOf(r.getString("phase")),
                r.getObject("phase_attempt", Integer.class), FixFailure.fromStored(r.getString("error_reason")))).optional();
    }

    boolean recordDelivery(RunNotice notice, boolean sent) {
        return db.sql("""
                UPDATE fix_runs SET pr_email_sent_at=CASE WHEN :sent THEN now() END,
                    pr_email_due_at=CASE WHEN NOT :sent AND pr_email_attempts < :maxAttempts THEN now() + interval '1 minute' END
                WHERE id=:run AND pr_email_attempts=:attempt AND pr_email_sent_at IS NULL
                """).param("run", notice.run()).param("attempt", notice.attempt())
                .param("sent", sent).param("maxAttempts", MAX_EMAIL_ATTEMPTS).update() == 1;
    }

    @Transactional
    public void finish(Job j, FixGit.Pull pull, FixFailure failure) {
        String status = pull != null ? "PR_OPENED" : failure == FixFailure.TIMEOUT ? "TIMED_OUT" : "FAILED";
        int updated = db.sql("""
                UPDATE fix_runs SET status=:status, completed_at=now(), error_reason=:reason,
                  pr_number=:number, pr_url=:url, pr_status=:state,
                  pr_email_due_at=now()
                WHERE id=:run AND status IN ('RUNNING','RED_VERIFIED','GREEN_VERIFIED')
                """).param("run", j.run()).param("status", status).param("reason", failure == null ? null : failure.name())
                .param("number", pull == null ? null : pull.number()).param("state", pull == null ? null : "OPEN")
                .param("url", pull == null ? null : "https://github.com/" + j.repo() + "/pull/" + pull.number()).update();
        if (updated == 1) db.sql("UPDATE incidents SET status=:status WHERE id=:id AND status='FIXING'")
                .param("status", pull == null ? "FAILED" : "PR_OPENED").param("id", j.incident()).update();
    }
}
