package com.meet.redgreen.features.incidents;

import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentPage;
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
                toInstant(rs.getObject("updated_at", OffsetDateTime.class))
        );
    };

    private final JdbcClient jdbcClient;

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
                            last_occurred_at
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
                            :occurredAt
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
                FROM incidents i
                JOIN projects p ON p.id = i.project_id
                WHERE p.created_by_user_id = :userId
                """);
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
                            i.updated_at
                        FROM incidents i
                        JOIN projects p ON p.id = i.project_id
                        WHERE i.id = :incidentId
                          AND p.created_by_user_id = :userId
                        """)
                .param("incidentId", incidentId)
                .param("userId", userId)
                .query(DETAIL_MAPPER)
                .optional();
    }

    public Map<UUID, Long> countOpenByProjectForOwner(UUID userId) {
        Map<UUID, Long> counts = new HashMap<>();
        jdbcClient.sql("""
                        SELECT i.project_id, COUNT(*) AS open_count
                        FROM incidents i
                        JOIN projects p ON p.id = i.project_id
                        WHERE p.created_by_user_id = :userId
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

    public List<String> findDistinctEnvironmentsForOwner(UUID userId) {
        return jdbcClient.sql("""
                        SELECT DISTINCT i.environment
                        FROM incidents i
                        JOIN projects p ON p.id = i.project_id
                        WHERE p.created_by_user_id = :userId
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
