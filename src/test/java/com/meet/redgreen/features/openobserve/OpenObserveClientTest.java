package com.meet.redgreen.features.openobserve;

import com.meet.redgreen.config.OpenObserveProperties;
import com.meet.redgreen.error.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenObserveClientTest {

    private static final Instant START = Instant.parse("2026-12-31T10:00:00.123456Z");
    private static final Instant END = Instant.parse("2026-12-31T10:05:00.654321Z");

    private MockRestServiceServer server;
    private OpenObserveClient client;

    @BeforeEach
    void setUp() {
        OpenObserveProperties props = new OpenObserveProperties(
                "http://openobserve:5080",
                "redgreen",
                "reader@example.com",
                "secret",
                "proxy-secret",
                Duration.ofSeconds(45)
        );
        RestClient.Builder builder = RestClient.builder().baseUrl(props.baseUrl());
        server = MockRestServiceServer.bindTo(builder).build();
        client = new OpenObserveClient(builder.build(), props);
    }

    @Test
    void convertsInstantToUnixEpochMicrosecondsWithSubMillisecondPrecision() {
        assertThat(OpenObserveClient.toEpochMicros(START))
                .isEqualTo(START.getEpochSecond() * 1_000_000L + 123_456L);
        assertThat(OpenObserveClient.toEpochMicros(END))
                .isEqualTo(END.getEpochSecond() * 1_000_000L + 654_321L);
    }

    @Test
    void searchByTraceIdPostsEpochMicrosecondsAndParsesHits() {
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        server.expect(requestTo("http://openobserve:5080/api/redgreen/_search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.search_type").value("ui"))
                .andExpect(jsonPath("$.query.sql").value(
                        "SELECT * FROM \"rg_orders_api_1234\" WHERE trace_id = '" + traceId + "' ORDER BY _timestamp DESC"))
                .andExpect(jsonPath("$.query.start_time").value(OpenObserveClient.toEpochMicros(START)))
                .andExpect(jsonPath("$.query.end_time").value(OpenObserveClient.toEpochMicros(END)))
                .andExpect(jsonPath("$.query.from").value(0))
                .andExpect(jsonPath("$.query.size").value(25))
                .andRespond(withSuccess("""
                        {
                          "took": 18,
                          "hits": [
                            { "_timestamp": 1798711200123456, "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736", "body": "boom" }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        List<Map<String, Object>> hits = client.searchByTraceId("rg_orders_api_1234", traceId, START, END, 25);

        assertThat(hits).hasSize(1);
        assertThat(hits.getFirst()).containsEntry("body", "boom");
        server.verify();
    }

    @Test
    void searchStreamReturnsEmptyListWhenResponseIsNullOrEmptyHits() {
        server.expect(requestTo("http://openobserve:5080/api/redgreen/_search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.query.sql").value(
                        "SELECT * FROM \"rg_orders_api_1234\" ORDER BY _timestamp DESC"))
                .andRespond(withSuccess("{\"took\": 4}", MediaType.APPLICATION_JSON));

        assertThat(client.searchStream("rg_orders_api_1234", START, END, 10)).isEmpty();
        server.verify();
    }

    @Test
    void rejectsInvalidInputsBeforeCallingOpenObserve() {
        assertThatThrownBy(() -> client.searchStream("bad-stream; DROP", START, END, 10))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> client.searchByTraceId("rg_orders_api_1234", "' OR '1'='1", START, END, 10))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> client.searchStream("rg_orders_api_1234", END, START, 10))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> client.searchStream("rg_orders_api_1234", START, END, 0))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> client.searchStream("rg_orders_api_1234", START, END, 501))
                .isInstanceOf(AppException.BadRequest.class);
        server.verify();
    }

    @Test
    void mapsHttpFailureToInternalAppException() {
        server.expect(requestTo("http://openobserve:5080/api/redgreen/_search"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.searchStream("rg_orders_api_1234", START, END, 10))
                .isInstanceOf(AppException.Internal.class);
        server.verify();
    }
}
