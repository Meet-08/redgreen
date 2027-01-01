package com.meet.redgreen.features.incidents;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IncidentDtos {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ErrorIngestRequest(
            @JsonProperty("stack_trace") String stackTrace,
            String environment,
            String severity,
            @JsonProperty("trace_id") String traceId,
            @JsonProperty("http_method") String httpMethod,
            String endpoint,
            @JsonProperty("commit_sha") @JsonAlias("latest_commit_sha") String commitSha,
            @JsonProperty("error_type") String errorType,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("request_context") Map<String, Object> requestContext
    ) {
        @Override
        public String toString() {
            return "ErrorIngestRequest[environment=" + environment
                    + ", severity=" + severity
                    + ", traceId=" + traceId
                    + ", httpMethod=" + httpMethod
                    + ", endpoint=" + endpoint
                    + ", hasStackTrace=" + (stackTrace != null && !stackTrace.isBlank())
                    + ", requestContext=[REDACTED]]";
        }
    }

    public record ErrorIngestResponse(
            @JsonProperty("incident_id") UUID incidentId,
            String fingerprint,
            @JsonProperty("is_new_incident") boolean isNewIncident,
            @JsonProperty("occurrence_count") long occurrenceCount,
            String status
    ) {
    }

    public record IncidentUpsertResult(
            UUID id,
            boolean isNewIncident,
            long occurrenceCount,
            String status
    ) {
    }

    public record IncidentProject(UUID id, String name) {}

    public record IncidentPage(
            java.util.List<IncidentSummary> items,
            int page,
            int pageSize,
            boolean hasPrevious,
            boolean hasNext
    ) {
    }

    public record IncidentSummary(
            UUID id,
            UUID projectId,
            String projectName,
            String repoFullName,
            String environment,
            String fingerprint,
            String status,
            String severity,
            String traceId,
            String errorType,
            String errorMessage,
            String httpMethod,
            String endpoint,
            long occurrenceCount,
            Instant lastOccurredAt,
            Instant createdAt
    ) {
    }

    public record IncidentDetail(
            UUID id,
            UUID projectId,
            String projectName,
            String repoFullName,
            String environment,
            String fingerprint,
            String status,
            String severity,
            String traceId,
            String errorType,
            String errorMessage,
            String stackTrace,
            String httpMethod,
            String endpoint,
            String latestCommitSha,
            String suspectedFile,
            Integer suspectedLine,
            String llmSummary,
            String llmRootCause,
            String requestContextJson,
            long occurrenceCount,
            Instant lastOccurredAt,
            Instant notifiedAt,
            Instant resolvedAt,
            Instant createdAt,
            Instant updatedAt,
            String recentLogs,
            Instant logsFetchedAt,
            int triageAttempts,
            boolean projectAvailable,
            Instant approvalExpiresAt
    ) {
    }

    /**
     * Published strictly after the dedup upsert commits and ONLY when
     * {@code is_new_incident = true}. Downstream OpenObserve log fetch, LLM triage,
     * and alert email listeners must subscribe to this event rather than running on
     * every POST /api/v1/errors request.
     */
    public record IncidentDetectedEvent(
            UUID incidentId,
            UUID projectId,
            String environment,
            String fingerprint,
            String traceId,
            String openobserveStream,
            String alertEmail,
            Instant occurredAt
    ) {
    }
}
