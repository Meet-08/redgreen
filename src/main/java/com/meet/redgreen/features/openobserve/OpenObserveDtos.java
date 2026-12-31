package com.meet.redgreen.features.openobserve;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

public final class OpenObserveDtos {

    private OpenObserveDtos() {
    }

    public record SearchRequest(
            SearchQuery query,
            @JsonProperty("search_type") String searchType
    ) {
    }

    public record SearchQuery(
            String sql,
            @JsonProperty("start_time") long startTime,
            @JsonProperty("end_time") long endTime,
            int from,
            int size
    ) {
    }

    public record SearchResponse(
            long took,
            List<Map<String, Object>> hits
    ) {
        public SearchResponse {
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }
}
