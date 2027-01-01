package com.meet.redgreen.features.incidents;

import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.fix.FixPhase;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentPage;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentProject;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentSummary;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentUpsertResult;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Atomic incident deduplication and owner-scoped read queries backed by partial unique index
 * {@code uq_incidents_open_fingerprint} on
 * {@code (project_id, environment, fingerprint) WHERE status NOT IN ('RESOLVED', 'DISMISSED')}.
 */
@Repository
@RequiredArgsConstructor
public class IncidentJdbcRepository {

    public static final int DEFAULT_PAGE_SIZE = 100;

    private static final String PROJECT_ACCESS = """
            JOIN github_installations g ON g.id = p.github_installation_id
            WHERE p.created_by_user_id = :userId
              AND (g.account_type = 'USER' OR EXISTS (
                  SELECT 1 FROM user_github_installations u
                  WHERE u.user_id = :userId AND u.installation_id = g.id
              ))
            """;

    private static final String VISIBLE_INCIDENTS = """
            FROM incidents i
            JOIN projects p ON p.id = i.project_id
            """ + PROJECT_ACCESS;

    private static final RowMapper<IncidentSummary> SUMMARY_MAPPER = (rs, rowNum) -> {
        OffsetDateTime lastOccurredAt = rs.getObject("last_occurred_at", OffsetDateTime.class);
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new IncidentSummary(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("project_name"),
                rs.getString("repo_full_name"),
                rs.getString("environment"),
                rs.getString("fingerprint"),
                rs.getString("status"),
                rs.getString("severity"),
                rs.getString("trace_id"),
                rs.getString("error_type"),
                rs.getString("error_message"),
                rs.getString("http_method"),
                rs.getString("endpoint"),
                rs.getLong("occurrence_count"),
                toInstant(lastOccurredAt),
                toInstant(createdAt)
        );
    };

    private static final RowMapper<IncidentDetail> DETAIL_MAPPER = (rs, rowNum) -> {
        Integer suspectedLine = rs.getObject("suspected_line", Integer.class);
        return new IncidentDetail(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("project_name"),
                rs.getString("repo_full_name"),
                rs.getString("environment"),
                rs.getString("fingerprint"),
                rs.getString("status"),
                rs.getString("severity"),
                rs.getString("trace_id"),
                rs.getString("error_type"),
                rs.getString("error_message"),
                rs.getString("stack_trace"),
                rs.getString("http_method"),
                rs.getString("endpoint"),
                rs.getString("latest_commit_sha"),
                rs.getString("suspected_file"),
                suspectedLine,
                rs.getString("llm_summary"),
                rs.getString("llm_root_cause"),
                rs.getString("request_context"),
                rs.getLong("occurrence_count"),
                toInstant(rs.getObject("last_occurred_at", OffsetDateTime.class)),
                toInstant(rs.getObject("notified_at", OffsetDateTime.class)),
                toInstant(rs.getObject("resolved_at", OffsetDateTime.class)),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                toInstant(rs.getObject("updated_at", OffsetDateTime.class)),
                rs.getString("recent_logs"),
                toInstant(rs.getObject("logs_fetched_at", OffsetDateTime.class)),
                rs.getInt("triage_attempts"),
                rs.getBoolean("project_available"),
                toInstant(rs.getObject("approval_expires_at", OffsetDateTime.class))
        );
    };

    private final JdbcClient jdbcClient;

    // Lock the parent before checking runs so a concurrent FK insert cannot slip past the check.
    boolean lockForDeletion(UUID id, UUID userId) {
        return jdbcClient.sql("""
                SELECT i.id FROM incidents i
                JOIN projects p ON p.id = i.project_id
                JOIN github_installations g ON g.id = p.github_installation_id
                WHERE i.id = :id AND p.created_by_user_id = :userId
                  AND (g.account_type = 'USER' OR EXISTS (
                      SELECT 1 FROM user_github_installations u
                      WHERE u.user_id = :userId AND u.installation_id = g.id FOR SHARE
                  ))
                FOR UPDATE OF i FOR SHARE OF p, g
                """).param("id", id).param("userId", userId).query(UUID.class).optional().isPresent();
    }

    int deleteWithoutActiveRun(UUID id, UUID userId) {
        return jdbcClient.sql("""
                DELETE FROM incidents i USING projects p
                WHERE i.id = :id AND i.project_id = p.id AND p.created_by_user_id = :userId
                  AND i.status <> 'FIXING'
                  AND NOT EXISTS (
                      SELECT 1 FROM fix_runs r WHERE r.incident_id = i.id
                      AND r.status IN ('QUEUED', 'RUNNING', 'RED_VERIFIED', 'GREEN_VERIFIED')
                  )
                """).param("id", id).param("userId", userId).update();
    }

    public IncidentUpsertResult upsertOpenIncident(
            UUID projectId,
            String environment,
            String fingerprint,
            String severity,
            String traceId,
            String errorType,
            String errorMessage,
            String stackTrace,
            String httpMethod,
            String endpoint,
            String latestCommitSha,
            String requestContextJson,
            Instant occurredAt
    ) {
        SqlParameterValue occurredAtParam = new SqlParameterValue(
                Types.TIMESTAMP_WITH_TIMEZONE,
                OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC)
        );

        return jdbcClient.sql("""
                        INSERT INTO incidents (
                            project_id,
                            environment,
                            fingerprint,
                            status,
                            severity,
                            trace_id,
                            error_type,
                            error_message,
                            stack_trace,
                            http_method,
                            endpoint,
                            latest_commit_sha,
                            request_context,
                            occurrence_count,
                            last_occurred_at,
                            first_occurred_at,
                            triage_due_at
                        )
                        VALUES (
                            :projectId,
                            :environment,
                            :fingerprint,
                            'DETECTED',
                            :severity,
                            :traceId,
                            :errorType,
                            :errorMessage,
                            :stackTrace,
                            :httpMethod,
                            :endpoint,
                            :latestCommitSha,
                            CAST(:requestContext AS jsonb),
                            1,
                            :occurredAt,
                            :occurredAt,
                            :occurredAt + interval '7 seconds'
                        )
                        ON CONFLICT (project_id, environment, fingerprint)
                            WHERE status NOT IN ('RESOLVED', 'DISMISSED')
                        DO UPDATE SET
                            occurrence_count = incidents.occurrence_count + 1,
                            last_occurred_at = GREATEST(incidents.last_occurred_at, EXCLUDED.last_occurred_at),
                            trace_id = COALESCE(incidents.trace_id, EXCLUDED.trace_id),
                            http_method = COALESCE(incidents.http_method, EXCLUDED.http_method),
                            endpoint = COALESCE(incidents.endpoint, EXCLUDED.endpoint),
                            latest_commit_sha = CASE
                                WHEN EXCLUDED.latest_commit_sha IS NOT NULL
                                     AND EXCLUDED.last_occurred_at >= incidents.last_occurred_at
                                THEN EXCLUDED.latest_commit_sha
                                ELSE COALESCE(incidents.latest_commit_sha, EXCLUDED.latest_commit_sha)
                            END,
                            severity = CASE
                                WHEN (CASE EXCLUDED.severity
                                        WHEN 'CRITICAL' THEN 4
                                        WHEN 'HIGH' THEN 3
                                        WHEN 'MEDIUM' THEN 2
                                        ELSE 1
                                      END) >
                                     (CASE incidents.severity
                                        WHEN 'CRITICAL' THEN 4
                                        WHEN 'HIGH' THEN 3
                                        WHEN 'MEDIUM' THEN 2
                                        ELSE 1
                                      END)
                                THEN EXCLUDED.severity
                                ELSE incidents.severity
                            END
                        RETURNING id, (occurrence_count = 1) AS is_new_incident, occurrence_count, status
                        """)
                .param("projectId", projectId)
                .param("environment", environment)
                .param("fingerprint", fingerprint)
                .param("severity", severity)
                .param("traceId", traceId)
                .param("errorType", errorType)
                .param("errorMessage", errorMessage)
                .param("stackTrace", stackTrace)
                .param("httpMethod", httpMethod)
                .param("endpoint", endpoint)
                .param("latestCommitSha", latestCommitSha)
                .param("requestContext", requestContextJson)
                .param("occurredAt", occurredAtParam)
                .query((rs, rowNum) -> new IncidentUpsertResult(
                        rs.getObject("id", UUID.class),
                        rs.getBoolean("is_new_incident"),
                        rs.getLong("occurrence_count"),
                        rs.getString("status")
                ))
                .single();
    }

    public IncidentPage findByOwner(
            UUID userId,
            UUID projectIdFilter,
            String statusFilter,
            String environmentFilter,
            int page,
            int pageSize
    ) {
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(pageSize, DEFAULT_PAGE_SIZE));
        long offset = (long) (safePage - 1) * safePageSize;

        StringBuilder sql = new StringBuilder("""
                SELECT
                    i.id,
                    i.project_id,
                    p.name AS project_name,
                    p.repo_full_name,
                    i.environment,
                    i.fingerprint,
                    i.status,
                    i.severity,
                    i.trace_id,
                    i.error_type,
                    i.error_message,
                    i.http_method,
                    i.endpoint,
                    i.occurrence_count,
                    i.last_occurred_at,
                    i.created_at
                """ + VISIBLE_INCIDENTS);
        Map<String, Object> params = new HashMap<>();
        params.put("userId", userId);
        if (projectIdFilter != null) {
            sql.append(" AND i.project_id = :projectId");
            params.put("projectId", projectIdFilter);
        }
        if (statusFilter != null) {
            sql.append(" AND i.status = :status");
            params.put("status", statusFilter);
        }
        if (environmentFilter != null) {
            sql.append(" AND i.environment = :environment");
            params.put("environment", environmentFilter);
        }
        sql.append(" ORDER BY i.last_occurred_at DESC, i.id DESC LIMIT :limit OFFSET :offset");
        params.put("limit", safePageSize + 1);
        params.put("offset", offset);

        List<IncidentSummary> fetched = jdbcClient.sql(sql.toString())
                .params(params)
                .query(SUMMARY_MAPPER)
                .list();

        boolean hasNext = fetched.size() > safePageSize;
        List<IncidentSummary> items = hasNext ? List.copyOf(fetched.subList(0, safePageSize)) : fetched;
        return new IncidentPage(items, safePage, safePageSize, safePage > 1, hasNext);
    }

    public Optional<IncidentDetail> findDetailByIdAndOwner(UUID incidentId, UUID userId) {
        return jdbcClient.sql("""
                        SELECT
                            i.id,
                            i.project_id,
                            p.name AS project_name,
                            p.repo_full_name,
                            i.environment,
                            i.fingerprint,
                            i.status,
                            i.severity,
                            i.trace_id,
                            i.error_type,
                            i.error_message,
                            i.stack_trace,
                            i.http_method,
                            i.endpoint,
                            i.latest_commit_sha,
                            i.suspected_file,
                            i.suspected_line,
                            i.llm_summary,
                            i.llm_root_cause,
                            i.request_context::text AS request_context,
                            i.occurrence_count,
                            i.last_occurred_at,
                            i.notified_at,
                            i.resolved_at,
                            i.created_at,
                            i.updated_at,
                            i.recent_logs, i.logs_fetched_at, i.triage_attempts,
                            (p.is_active AND g.status = 'ACTIVE') AS project_available,
                            (SELECT max(a.expires_at) FROM approval_tokens a
                             WHERE a.incident_id = i.id AND a.used_at IS NULL
                               AND a.sent_to_email = p.alert_email) AS approval_expires_at
                        """ + VISIBLE_INCIDENTS + " AND i.id = :incidentId")
                .param("incidentId", incidentId)
                .param("userId", userId)
                .query(DETAIL_MAPPER)
                .optional();
    }

    public record RunView(UUID id, UUID incident, int number, String status, FixPhase phase, Integer attempt, Integer baseline,
                          String commit, String branch, String test, String source, Integer pull, String repo,
                          OffsetDateTime started, OffsetDateTime completed) {
        public boolean failed() { return "FAILED".equals(status) || "TIMED_OUT".equals(status); }
        public boolean opened() { return "PR_OPENED".equals(status); }
        public String pullUrl() {
            if (!opened() || pull == null || pull <= 0 || repo == null || !repo.matches("[a-zA-Z0-9_-]+/[a-zA-Z0-9_.-]+")
                    || repo.contains("..")) return null;
            return "https://github.com/" + repo + "/pull/" + pull;
        }
    }

    public List<RunView> runsForOwner(UUID incidentId, UUID userId) {
        return runQuery(userId, " AND i.id=:incident ORDER BY f.attempt_number DESC")
                .param("incident", incidentId).query(RUN_MAPPER).list();
    }

    public List<RunView> runPage(UUID userId, String filter, int page, int size) {
        String clause = switch (filter) {
            case "active" -> " AND f.status IN ('QUEUED','RUNNING','RED_VERIFIED','GREEN_VERIFIED')";
            case "failed" -> " AND f.status IN ('FAILED','TIMED_OUT')";
            case "pulls" -> " AND f.status='PR_OPENED'";
            default -> "";
        };
        return runQuery(userId, clause + " ORDER BY f.created_at DESC, f.id DESC LIMIT :limit OFFSET :offset")
                .param("limit", size + 1).param("offset", (long) (page - 1) * size).query(RUN_MAPPER).list();
    }

    private JdbcClient.StatementSpec runQuery(UUID userId, String clause) {
        return jdbcClient.sql("""
                SELECT f.id, f.incident_id, f.attempt_number, f.status, f.phase, f.phase_attempt, f.baseline_exit,
                       f.base_commit_sha, f.branch_name, f.test_file_path, f.changed_files ->> 1 AS source,
                       f.pr_number, p.repo_full_name, f.started_at, f.completed_at
                FROM fix_runs f JOIN incidents i ON i.id=f.incident_id JOIN projects p ON p.id=i.project_id
                """ + PROJECT_ACCESS + clause).param("userId", userId);
    }

    private static final RowMapper<RunView> RUN_MAPPER = (rs, n) ->
            new RunView(rs.getObject("id", UUID.class), rs.getObject("incident_id", UUID.class), rs.getInt("attempt_number"),
                        rs.getString("status"), rs.getString("phase") == null ? null : FixPhase.valueOf(rs.getString("phase")),
                        rs.getObject("phase_attempt", Integer.class), rs.getObject("baseline_exit", Integer.class),
                        rs.getString("base_commit_sha"), rs.getString("branch_name"), rs.getString("test_file_path"),
                        rs.getString("source"), rs.getObject("pr_number", Integer.class), rs.getString("repo_full_name"),
                        rs.getObject("started_at", OffsetDateTime.class), rs.getObject("completed_at", OffsetDateTime.class));

    public Map<UUID, Long> countOpenByProjectForOwner(UUID userId) {
        Map<UUID, Long> counts = new HashMap<>();
        jdbcClient.sql("""
                        SELECT i.project_id, COUNT(*) AS open_count
                        """ + VISIBLE_INCIDENTS + """
                          AND i.status NOT IN ('RESOLVED', 'DISMISSED')
                        GROUP BY i.project_id
                        """)
                .param("userId", userId)
                .query((rs, rowNum) -> {
                    counts.put(rs.getObject("project_id", UUID.class), rs.getLong("open_count"));
                    return 0;
                })
                .list();
        return counts;
    }

    public List<IncidentProject> findProjectsForOwner(UUID userId) {
        return jdbcClient.sql("SELECT p.id, p.name FROM projects p " + PROJECT_ACCESS + " ORDER BY p.created_at DESC")
                .param("userId", userId)
                .query((rs, row) -> new IncidentProject(rs.getObject("id", UUID.class), rs.getString("name")))
                .list();
    }

    public List<String> findDistinctEnvironmentsForOwner(UUID userId) {
        return jdbcClient.sql("""
                        SELECT DISTINCT i.environment
                        """ + VISIBLE_INCIDENTS + """
                        ORDER BY i.environment ASC
                        """)
                .param("userId", userId)
                .query(String.class)
                .list();
    }

    private static Instant toInstant(OffsetDateTime odt) {
        return odt == null ? null : odt.toInstant();
    }
}
