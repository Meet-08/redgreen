package com.meet.redgreen.features.incidents;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Strips sensitive keys (Authorization, Cookie, passwords, tokens, API keys, secrets, etc.)
 * and scrubs inline credential patterns from {@code request_context} before database insert.
 *
 * <p>Bounding limits (depth, key count, list length, string length, serialized size) prevent
 * oversized incident payloads from bloating PostgreSQL while preserving the incident record.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RequestContextSanitizer {

    static final int MAX_DEPTH = 8;
    static final int MAX_KEYS_PER_MAP = 100;
    static final int MAX_LIST_ITEMS = 50;
    static final int MAX_STRING_LENGTH = 1_000;
    static final int MAX_JSON_BYTES = 16_384;

    private static final Pattern KEY_SEPARATOR_NOISE = Pattern.compile("[-_\\s.]+");
    private static final Pattern INLINE_AUTH_SCHEME =
            Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern INLINE_KNOWN_TOKEN =
            Pattern.compile("\\b(rg_live_[A-Za-z0-9_-]{8,}|gh[pousr]_[A-Za-z0-9]{16,}|o2oi_[A-Za-z0-9_-]{16,}|sk-[A-Za-z0-9_-]{16,}|AKIA[0-9A-Z]{16})\\b");
    private static final Pattern INLINE_URL_USERINFO =
            Pattern.compile("(://)[^/\\s@]+@");
    private static final Pattern INLINE_URL_PARAM =
            Pattern.compile("([?&#])([^=&?#\\s]+)=([^&#\\s]*)");
    private static final Set<String> SENSITIVE_QUERY_PARAMS = Set.of(
            "auth", "key", "sig", "signature",
            "xamzsignature", "xamzcredential", "xamzsecuritytoken"
    );

    private static final List<String> SENSITIVE_KEY_MARKERS = List.of(
            "authorization",
            "cookie",
            "password",
            "passwd",
            "pwd",
            "secret",
            "token",
            "apikey",
            "redgreenkey",
            "credential",
            "privatekey",
            "sessionid",
            "bearer",
            "jwt",
            "oauth",
            "passphrase",
            "ssn",
            "cardnumber",
            "creditcard",
            "cvv"
    );

    // Scan the whole identifier once, including application-specific suffixes. Check the
    // assignment separately so repeated markers in a long identifier do not rescan its tail.
    private static final Pattern LOG_KEY = Pattern.compile(
            "(?i)(?:" + SENSITIVE_KEY_MARKERS.stream()
                    .map(marker -> String.join("[-_.\\s]*+", marker.split("")))
                    .collect(Collectors.joining("|")) + ")[\\w.$-]*+");
    private static final Pattern LOG_ASSIGNMENT = Pattern.compile(
            "(?i)(?:\\s+(?:access\\s+)?key)?(?:\\\\*+[\"'])?\\s*[:=]");
    private static final Pattern EXCEPTION_CLASS = Pattern.compile(
            "(?:^|[.$])[A-Z][a-zA-Z0-9]*(?:Exception|Error|Throwable)$");
    private static final Pattern SOURCE_LOCATION = Pattern.compile(
            "(?i)\\.(?:java|kt|kts|scala|groovy|js|jsx|ts|tsx|py|rb|go|rs|cs|php|c|cpp|h|swift):\\d+(?::\\d+)?(?![\\w.])");

    public static String sanitizeLogLine(String text) {
        return truncate(redactLine(text));
    }

    // Screen the entire line, even when a credential occurs beyond the log length limit.
    public static boolean requiresRedaction(String text) {
        return text.lines().anyMatch(line -> redactLine(line).contains("[REDACTED]"));
    }

    private static String redactLine(String text) {
        String line = text.replaceAll("\\p{Cntrl}", " ");
        Matcher key = LOG_KEY.matcher(line);
        Matcher assignment = LOG_ASSIGNMENT.matcher(line);
        while (key.find()) {
            if (!assignment.region(key.end(), line.length()).lookingAt()) {
                continue;
            }
            // Only an unquoted colon can introduce an exception message or a source line.
            // Keep scanning: the diagnostic itself may be followed by a real credential.
            if (assignment.group().equals(":") && isDiagnostic(line, key.start(), key.end())) {
                continue;
            }
            // Values can contain spaces, quotes or nested data. Discard the rest of the line.
            line = line.substring(0, key.start()) + "[REDACTED]";
            break;
        }
        return redactInline(line);
    }

    private static boolean isDiagnostic(String line, int start, int end) {
        // The sensitive marker may occur in the middle of a name, e.g. BadCredentialsException.
        while (start > 0 && Character.isJavaIdentifierPart(line.charAt(start - 1))) {
            start--;
        }
        String identifier = line.substring(start, end);
        if (EXCEPTION_CLASS.matcher(identifier).find()) {
            return true;
        }
        int dot = identifier.lastIndexOf('.');
        return dot >= 0 && SOURCE_LOCATION.matcher(line).region(start + dot, line.length()).lookingAt();
    }

    public static Map<String, Object> sanitize(Map<String, Object> rawContext) {
        if (rawContext == null || rawContext.isEmpty()) {
            return Map.of();
        }
        return sanitizeMap(rawContext, 0);
    }

    public static String sanitizeToJson(Map<String, Object> rawContext, ObjectMapper objectMapper) {
        Map<String, Object> sanitized = sanitize(rawContext);
        String json = objectMapper.writeValueAsString(sanitized);
        if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_JSON_BYTES) {
            return json;
        }
        return objectMapper.writeValueAsString(Map.of("_truncated", true));
    }

    static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = KEY_SEPARATOR_NOISE.matcher(key.toLowerCase(Locale.ROOT)).replaceAll("");
        for (String marker : SENSITIVE_KEY_MARKERS) {
            if (normalized.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> sanitizeMap(Map<?, ?> input, int depth) {
        if (depth >= MAX_DEPTH) {
            return Map.of("_truncated", true);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = String.valueOf(entry.getKey());
            if (isSensitiveKey(key)) {
                continue;
            }
            if (count >= MAX_KEYS_PER_MAP) {
                out.put("_truncated", true);
                break;
            }
            out.put(key, sanitizeValue(entry.getValue(), depth + 1));
            count++;
        }
        return out;
    }

    private static List<Object> sanitizeList(List<?> input, int depth) {
        if (depth >= MAX_DEPTH) {
            return List.of();
        }
        int limit = Math.min(input.size(), MAX_LIST_ITEMS);
        List<Object> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(sanitizeValue(input.get(i), depth + 1));
        }
        return out;
    }

    private static Object sanitizeValue(Object value, int depth) {
        if (value == null || value instanceof Boolean || value instanceof Number) {
            return value;
        }
        if (value instanceof String str) {
            return scrubString(str);
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeMap(map, depth);
        }
        if (value instanceof List<?> list) {
            return sanitizeList(list, depth);
        }
        return scrubString(String.valueOf(value));
    }

    private static String scrubString(String raw) {
        return truncate(redactInline(raw));
    }

    private static String redactInline(String raw) {
        String scrubbed = INLINE_AUTH_SCHEME.matcher(raw).replaceAll("$1 [REDACTED]");
        scrubbed = INLINE_KNOWN_TOKEN.matcher(scrubbed).replaceAll("[REDACTED]");
        scrubbed = INLINE_URL_USERINFO.matcher(scrubbed).replaceAll("$1[REDACTED]@");
        return scrubUrlParams(scrubbed);
    }

    private static String truncate(String scrubbed) {
        if (scrubbed.length() > MAX_STRING_LENGTH) {
            return scrubbed.substring(0, MAX_STRING_LENGTH);
        }
        return scrubbed;
    }

    private static String scrubUrlParams(String input) {
        if (input.indexOf('=') < 0) {
            return input;
        }
        Matcher matcher = INLINE_URL_PARAM.matcher(input);
        StringBuilder out = null;
        while (matcher.find()) {
            String paramName = matcher.group(2);
            if (!isSensitiveQueryParam(paramName)) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(input.length());
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(1) + paramName + "=[REDACTED]"));
        }
        if (out == null) {
            return input;
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean isSensitiveQueryParam(String key) {
        if (isSensitiveKey(key)) {
            return true;
        }
        String normalized = KEY_SEPARATOR_NOISE.matcher(key.toLowerCase(Locale.ROOT)).replaceAll("");
        return SENSITIVE_QUERY_PARAMS.contains(normalized);
    }
}
