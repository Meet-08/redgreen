package com.meet.redgreen.features.triage;

import com.meet.redgreen.error.AppException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
@RequiredArgsConstructor
class ApprovalJdbcRepository {
    private final JdbcClient db;

    record Decision(UUID approvalId, UUID incident, String repo, String action) {}

    private static final String VALID = """
            SELECT t.id AS approval_id, i.id, p.repo_full_name, t.action
            FROM approval_tokens t JOIN incidents i ON i.id = t.incident_id
            JOIN projects p ON p.id = i.project_id
            JOIN github_installations g ON g.id = p.github_installation_id
            WHERE t.token_hash = :hash AND t.used_at IS NULL AND t.expires_at > clock_timestamp()
              AND i.status = 'NOTIFIED' AND p.is_active AND g.status = 'ACTIVE'
              AND t.sent_to_email = p.alert_email
              AND (g.account_type = 'USER' OR (p.created_by_user_id = :actor AND EXISTS (
                  SELECT 1 FROM user_github_installations u
                  WHERE u.user_id = p.created_by_user_id AND u.installation_id = g.id)))
            """;

    Decision preview(String hash, UUID actor) {
        return lookup(hash, actor, "");
    }

    private Decision lookup(String hash, UUID actor, String lock) {
        return db.sql(VALID + lock).param("hash", hash).param("actor", actor)
                .query((r, row) -> new Decision(r.getObject("approval_id", UUID.class), r.getObject("id", UUID.class),
                        r.getString("repo_full_name"), r.getString("action")))
                .optional().orElseThrow(() -> new AppException.NotFound("Approval"));
    }

    @Transactional
    public Decision consume(String hash, UUID actor) {
        Decision decision = lookup(hash, actor, " FOR UPDATE OF i FOR SHARE OF p, g");
        int consumed = db.sql("""
                UPDATE approval_tokens SET used_at = clock_timestamp()
                WHERE token_hash = :hash AND used_at IS NULL AND expires_at > clock_timestamp()
                """).param("hash", hash).update();
        if (consumed != 1) throw new AppException.NotFound("Approval");
        int changed = db.sql("""
                UPDATE incidents SET status = :status WHERE id = :id AND status = 'NOTIFIED'
                """).param("id", decision.incident())
                .param("status", decision.action().equals("APPROVE") ? "APPROVED" : "DISMISSED").update();
        if (changed != 1) throw new AppException.NotFound("Approval");
        return decision;
    }
}
