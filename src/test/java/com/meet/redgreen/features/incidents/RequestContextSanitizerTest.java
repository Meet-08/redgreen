package com.meet.redgreen.features.incidents;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RequestContextSanitizerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @SuppressWarnings("unchecked")
    void stripsSensitiveKeysRecursivelyWhileKeepingSafeFields() {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer super-secret-jwt-value");
        headers.put("Cookie", "rg_session=secret");
        headers.put("Set-Cookie", "sid=xyz");
        headers.put("X-RedGreen-Key", "rg_live_a1b2c3d4_secretvalue");
        headers.put("X-Api-Key", "api-secret");
        headers.put("Content-Type", "application/json");
        headers.put("User-Agent", "orders-client/1.0");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", "alice@example.com");
        body.put("password", "hunter2");
        body.put("confirm_password", "hunter2");
        body.put("access_token", "tok_123");
        body.put("refreshToken", "ref_456");
        body.put("client_secret", "cs_789");
        body.put("order_id", "ord_42");

        Map<String, Object> nested = Map.of(
                "privateKey", "PEM-DATA",
                "session_id", "sess_99",
                "region", "us-east-1"
        );

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("headers", headers);
        raw.put("body", body);
        raw.put("items", List.of(nested));
        raw.put("note", "Forwarded header had Bearer eyJhbGciOiJIUzI1NiJ9.abcdef123 and key rg_live_a1b2c3d4_verysecretvalue");

        Map<String, Object> sanitized = RequestContextSanitizer.sanitize(raw);
        String json = RequestContextSanitizer.sanitizeToJson(raw, objectMapper);

        Map<String, Object> outHeaders = (Map<String, Object>) sanitized.get("headers");
        assertThat(outHeaders).containsOnlyKeys("Content-Type", "User-Agent");

        Map<String, Object> outBody = (Map<String, Object>) sanitized.get("body");
        assertThat(outBody).containsOnlyKeys("email", "order_id");

        List<Map<String, Object>> outItems = (List<Map<String, Object>>) sanitized.get("items");
        assertThat(outItems.getFirst()).containsOnlyKeys("region");

        assertThat((String) sanitized.get("note"))
                .contains("Bearer [REDACTED]")
                .contains("[REDACTED]")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("verysecretvalue");

        assertThat(json)
                .doesNotContain("hunter2")
                .doesNotContain("rg_session=secret")
                .doesNotContain("tok_123")
                .doesNotContain("ref_456")
                .doesNotContain("PEM-DATA");
    }

    @Test
    void redactsSecretsInUrlQueryParametersFragmentsAndUserInfo() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("url", "/callback?access_token=opaque-value&page=2#id_token=frag-secret");
        raw.put("upstream", "https://svc:superpass@api.example.com/hook?X-Amz-Signature=abc123&region=us-east-1");
        raw.put("safe", "/orders?page=3&sort=desc");

        Map<String, Object> sanitized = RequestContextSanitizer.sanitize(raw);

        assertThat(sanitized.get("url"))
                .isEqualTo("/callback?access_token=[REDACTED]&page=2#id_token=[REDACTED]");
        assertThat(sanitized.get("upstream"))
                .isEqualTo("https://[REDACTED]@api.example.com/hook?X-Amz-Signature=[REDACTED]&region=us-east-1");
        assertThat(sanitized.get("safe"))
                .isEqualTo("/orders?page=3&sort=desc");
    }

    @Test
    void handlesNullAndEmptyContextAsEmptyObject() {
        assertThat(RequestContextSanitizer.sanitize(null)).isEmpty();
        assertThat(RequestContextSanitizer.sanitize(Map.of())).isEmpty();
        assertThat(RequestContextSanitizer.sanitizeToJson(null, objectMapper)).isEqualTo("{}");
    }

    @Test
    void truncatesOversizedContextGracefully() {
        Map<String, Object> huge = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            huge.put("field_" + i, "x".repeat(900));
        }

        String json = RequestContextSanitizer.sanitizeToJson(huge, objectMapper);

        assertThat(json).isEqualTo("{\"_truncated\":true}");
    }

    @Test
    void truncatesDeeplyNestedMaps() {
        Map<String, Object> current = Map.of("leaf", "value");
        for (int i = 0; i < 12; i++) {
            current = Map.of("level", current);
        }

        String json = RequestContextSanitizer.sanitizeToJson(current, objectMapper);

        assertThat(json).contains("\"_truncated\":true");
    }
}
