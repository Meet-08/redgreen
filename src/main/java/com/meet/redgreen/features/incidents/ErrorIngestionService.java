package com.meet.redgreen.features.incidents;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestRequest;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestResponse;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetectedEvent;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentUpsertResult;
import com.meet.redgreen.features.incidents.StackTraceParser.ParsedError;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.features.projects.ProjectJdbcRepository.ActiveIngestionProject;
import com.meet.redgreen.util.CryptoUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Handles {@code POST /api/v1/errors} ingestion:
 * <ol>
 *     <li>Authenticates the active project using {@code X-RedGreen-Key} (SHA-256 hash lookup).</li>
 *     <li>Validates payload (only {@code stack_trace} is required).</li>
 *     <li>Sanitizes {@code request_context} (strips auth, cookies, passwords, tokens) before insert.</li>
 *     <li>Computes deterministic rule-based SHA-256 {@code fingerprint} without waiting for an LLM.</li>
 *     <li>Executes atomic dedup upsert ({@code RETURNING id, (occurrence_count = 1) AS is_new_incident}).</li>
 *     <li>Publishes {@link IncidentDetectedEvent} after commit ONLY when {@code is_new_incident = true}.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ErrorIngestionService {

    static final String DEFAULT_ENVIRONMENT = "production";
    static final String DEFAULT_SEVERITY = "HIGH";
    static final int MAX_STACK_TRACE_LENGTH = 64_000;
    static final int MAX_TRACE_ID_LENGTH = 128;
    static final int MAX_HTTP_METHOD_LENGTH = 10;
    static final int MAX_ENDPOINT_LENGTH = 512;

    private static final List<String> ALLOWED_SEVERITIES = List.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    private static final Pattern ENVIRONMENT_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,31}$");
    private static final Pattern COMMIT_SHA_PATTERN = Pattern.compile("^[0-9a-fA-F]{7,64}$");
    private static final Pattern HTTP_METHOD_PATTERN = Pattern.compile("^[A-Z]{1,10}$");

    private final ProjectJdbcRepository projectJdbcRepository;
    private final IncidentJdbcRepository incidentJdbcRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ErrorIngestResponse ingest(String rawApiKey, ErrorIngestRequest request) {
        if (rawApiKey == null || rawApiKey.isBlank()) {
            throw new AppException.Unauthorized();
        }
        String apiKeyHash = CryptoUtils.sha256Hex(rawApiKey.trim());
        ActiveIngestionProject project = projectJdbcRepository
                .findActiveForIngestionByApiKeyHash(apiKeyHash)
                .orElseThrow(AppException.Unauthorized::new);

        if (request == null || request.stackTrace() == null || request.stackTrace().isBlank()) {
            throw new AppException.BadRequest("stack_trace is required");
        }
        String stackTrace = request.stackTrace().trim();
        if (stackTrace.length() > MAX_STACK_TRACE_LENGTH) {
            throw new AppException.BadRequest("stack_trace exceeds maximum length of " + MAX_STACK_TRACE_LENGTH);
        }

        String environment = normalizeEnvironment(request.environment());
        String severity = normalizeSeverity(request.severity());
        String traceId = normalizeOptional(request.traceId(), MAX_TRACE_ID_LENGTH, "trace_id");
        String httpMethod = normalizeHttpMethod(request.httpMethod());
        String endpoint = normalizeEndpoint(request.endpoint());
        String commitSha = normalizeCommitSha(request.commitSha());

        String sanitizedContextJson = RequestContextSanitizer.sanitizeToJson(request.requestContext(), objectMapper);
        ParsedError parsed = StackTraceParser.parse(stackTrace, request.errorType(), request.errorMessage());
        Instant now = Instant.now(clock);

        IncidentUpsertResult result = transactionTemplate.execute(status ->
                incidentJdbcRepository.upsertOpenIncident(
                        project.id(),
                        environment,
                        parsed.fingerprint(),
                        severity,
                        traceId,
                        parsed.errorType(),
                        parsed.errorMessage(),
                        stackTrace,
                        httpMethod,
                        endpoint,
                        commitSha,
                        sanitizedContextJson,
                        now
                )
        );
        if (result == null) {
            throw new AppException.Internal("Incident upsert returned no result");
        }

        if (result.isNewIncident()) {
            log.info("New incident detected id={} projectId={} env={} fingerprint={}",
                    result.id(), project.id(), environment, parsed.fingerprint());
            // Gate downstream OpenObserve log fetch, LLM triage, and email strictly on new incidents.
            eventPublisher.publishEvent(new IncidentDetectedEvent(
                    result.id(),
                    project.id(),
                    environment,
                    parsed.fingerprint(),
                    traceId,
                    project.openobserveStream(),
                    project.alertEmail(),
                    now
            ));
        } else {
            log.debug("Deduplicated incident id={} projectId={} env={} occurrences={}",
                    result.id(), project.id(), environment, result.occurrenceCount());
        }

        return new ErrorIngestResponse(
                result.id(),
                parsed.fingerprint(),
                result.isNewIncident(),
                result.occurrenceCount(),
                result.status()
        );
    }

    private static String normalizeEnvironment(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_ENVIRONMENT;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!ENVIRONMENT_PATTERN.matcher(normalized).matches()) {
            throw new AppException.BadRequest("environment must match ^[a-z0-9][a-z0-9_-]{0,31}$");
        }
        return normalized;
    }

    private static String normalizeSeverity(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_SEVERITY;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        AppException.oneOf(normalized, ALLOWED_SEVERITIES, "severity");
        return normalized;
    }

    private static String normalizeOptional(String raw, int maxLen, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new AppException.BadRequest(fieldName + " must be at most " + maxLen + " characters");
        }
        return trimmed;
    }

    private static String normalizeHttpMethod(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (normalized.length() > MAX_HTTP_METHOD_LENGTH || !HTTP_METHOD_PATTERN.matcher(normalized).matches()) {
            throw new AppException.BadRequest("http_method must be a valid HTTP method");
        }
        return normalized;
    }

    private static String normalizeEndpoint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        // Drop query string and fragment so tokens/PII in URLs are never persisted.
        int q = trimmed.indexOf('?');
        int hash = trimmed.indexOf('#');
        int cut = -1;
        if (q >= 0 && hash >= 0) {
            cut = Math.min(q, hash);
        } else if (q >= 0) {
            cut = q;
        } else if (hash >= 0) {
            cut = hash;
        }
        String path = cut >= 0 ? trimmed.substring(0, cut) : trimmed;
        if (path.isEmpty()) {
            return null;
        }
        return path.length() > MAX_ENDPOINT_LENGTH ? path.substring(0, MAX_ENDPOINT_LENGTH) : path;
    }

    private static String normalizeCommitSha(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (!COMMIT_SHA_PATTERN.matcher(trimmed).matches()) {
            throw new AppException.BadRequest("commit_sha must be a 7-64 character hexadecimal SHA");
        }
        return trimmed;
    }
}
