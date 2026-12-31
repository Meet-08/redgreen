package com.meet.redgreen.features.openobserve;

import com.meet.redgreen.config.OpenObserveProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.openobserve.OpenObserveDtos.SearchQuery;
import com.meet.redgreen.features.openobserve.OpenObserveDtos.SearchRequest;
import com.meet.redgreen.features.openobserve.OpenObserveDtos.SearchResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Minimal read-only client for OpenObserve POST /api/{org}/_search.
 * Always encodes time bounds as Unix epoch microseconds and validates
 * interpolated identifiers strictly before building SQL.
 */
@Slf4j
@Service
public class OpenObserveClient {

    static final int MAX_SEARCH_LIMIT = 500;
    private static final String SEARCH_TYPE_UI = "ui";
    private static final Pattern STREAM_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_]*$");
    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{16,64}$");

    private final RestClient restClient;
    private final OpenObserveProperties properties;

    public OpenObserveClient(
            @Qualifier("openObserveRestClient") RestClient restClient,
            OpenObserveProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    public List<Map<String, Object>> searchStream(String stream, Instant start, Instant end, int limit) {
        String validStream = validateStream(stream);
        String sql = "SELECT * FROM \"" + validStream + "\" ORDER BY _timestamp DESC";
        return executeSearch(validStream, sql, start, end, limit).hits();
    }

    public List<Map<String, Object>> searchByTraceId(
            String stream,
            String traceId,
            Instant start,
            Instant end,
            int limit
    ) {
        String validStream = validateStream(stream);
        String validTraceId = validateTraceId(traceId);
        String sql = "SELECT * FROM \"" + validStream + "\" WHERE trace_id = '"
                + validTraceId + "' ORDER BY _timestamp DESC";
        return executeSearch(validStream, sql, start, end, limit).hits();
    }

    SearchResponse executeSearch(String stream, String sql, Instant start, Instant end, int limit) {
        if (start == null || end == null) {
            throw new AppException.BadRequest("start and end timestamps are required");
        }
        if (!end.isAfter(start)) {
            throw new AppException.BadRequest("end timestamp must be after start timestamp");
        }
        if (limit < 1 || limit > MAX_SEARCH_LIMIT) {
            throw new AppException.BadRequest("limit must be between 1 and " + MAX_SEARCH_LIMIT);
        }

        SearchRequest request = new SearchRequest(
                new SearchQuery(sql, toEpochMicros(start), toEpochMicros(end), 0, limit),
                SEARCH_TYPE_UI
        );

        try {
            SearchResponse response = restClient.post()
                    .uri("/api/{org}/_search", properties.org())
                    .body(request)
                    .retrieve()
                    .body(SearchResponse.class);
            return response == null ? new SearchResponse(0L, List.of()) : response;
        } catch (RestClientResponseException ex) {
            log.error("OpenObserve search failed for stream={} status={}",
                    stream, ex.getStatusCode().value());
            throw new AppException.Internal("OpenObserve search failed");
        } catch (RestClientException ex) {
            log.error("OpenObserve search request failed for stream={}", stream, ex);
            throw new AppException.Internal("OpenObserve search failed");
        }
    }

    static long toEpochMicros(Instant instant) {
        return Math.addExact(
                Math.multiplyExact(instant.getEpochSecond(), 1_000_000L),
                instant.getNano() / 1_000L
        );
    }

    private static String validateStream(String stream) {
        if (stream == null || !STREAM_PATTERN.matcher(stream).matches()) {
            throw new AppException.BadRequest("Invalid OpenObserve stream name");
        }
        return stream;
    }

    private static String validateTraceId(String traceId) {
        if (traceId == null || !TRACE_ID_PATTERN.matcher(traceId).matches()) {
            throw new AppException.BadRequest("Invalid traceId");
        }
        return traceId;
    }
}
