package com.meet.redgreen.features.incidents;

import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestRequest;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Error ingestion endpoint called by monitored backend services using {@code X-RedGreen-Key}.
 * Returns {@code 202 Accepted} when a new incident is opened and {@code 200 OK} when the
 * occurrence is deduplicated into an existing open incident.
 */
@RestController
@RequestMapping("/api/v1/errors")
@RequiredArgsConstructor
public class ErrorIngestionController {

    static final String API_KEY_HEADER = "X-RedGreen-Key";

    private final ErrorIngestionService errorIngestionService;

    @PostMapping
    public ResponseEntity<ErrorIngestResponse> ingest(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey,
            @RequestBody(required = false) ErrorIngestRequest request
    ) {
        ErrorIngestResponse response = errorIngestionService.ingest(apiKey, request);
        HttpStatus status = response.isNewIncident() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(response);
    }
}
