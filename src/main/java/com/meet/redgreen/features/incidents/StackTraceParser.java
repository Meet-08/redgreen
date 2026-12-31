package com.meet.redgreen.features.incidents;

import com.meet.redgreen.util.CryptoUtils;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule-based, backend-agnostic stack-trace parser and deterministic SHA-256 fingerprinter.
 *
 * <p>Supports Java/Kotlin (including {@code Caused by:} chains), Node.js/TypeScript, Python
 * tracebacks, Go panics, Rust panics/backtraces, and a normalized generic fallback.
 * Line/column numbers, memory addresses, UUIDs, timestamps, and numeric IDs are stripped so
 * identical bugs collapse to the same 64-character lowercase SHA-256 fingerprint without
 * waiting on an LLM.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StackTraceParser {

    static final int MAX_FINGERPRINT_FRAMES = 5;
    static final int MAX_ERROR_TYPE_LENGTH = 255;
    static final int MAX_ERROR_MESSAGE_LENGTH = 2_000;

    private static final Pattern JAVA_FRAME =
            Pattern.compile("^\\s*at\\s+([\\w.$<>/-]+)\\(([^:()]+)(?::\\d+)?\\)\\s*$");
    private static final Pattern JS_FRAME_WITH_FN =
            Pattern.compile("^\\s*at\\s+(?:async\\s+)?(?:(.+?)\\s+)?\\(([^()]+?):\\d+(?::\\d+)?\\)\\s*$");
    private static final Pattern JS_FRAME_BARE =
            Pattern.compile("^\\s*at\\s+(?:async\\s+)?([^()\\s]+?):\\d+(?::\\d+)?\\s*$");
    private static final Pattern PYTHON_FRAME =
            Pattern.compile("^\\s*File\\s+\"([^\"]+)\",\\s*line\\s+\\d+(?:,\\s*in\\s+(.+))?\\s*$");
    private static final Pattern GO_FILE_FRAME =
            Pattern.compile("^\\s*([^\\s:]+\\.go):\\d+(?:\\s+\\+0x[0-9a-fA-F]+)?\\s*$");
    private static final Pattern GO_FUNC_CALL =
            Pattern.compile("^\\s*([\\w./\\-*()]+)\\(.*\\)\\s*$");
    private static final Pattern RUST_PANIC_HEADER =
            Pattern.compile("^thread\\s+'[^']*'\\s+panicked\\s+at\\s+(.+?):\\d+:\\d+:?\\s*(.*)$");
    private static final Pattern RUST_BACKTRACE_FRAME =
            Pattern.compile("^\\s*\\d+:\\s+(?:0x[0-9a-fA-F]+\\s+-\\s+)?(.+?)\\s*$");
    private static final Pattern RUST_SYMBOL_HASH =
            Pattern.compile("::h[0-9a-f]{16}$");
    private static final Pattern EXCEPTION_HEADER =
            Pattern.compile("^([A-Za-z_][\\w.$]*(?:Error|Exception|Panic|Throwable|Fault|Failure))(?::\\s*(.*))?$");

    private static final Pattern UUID_PATTERN =
            Pattern.compile("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b");
    private static final Pattern ISO_TIMESTAMP =
            Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?\\b");
    private static final Pattern HEX_POINTER =
            Pattern.compile("(?i)\\b0x[0-9a-f]+\\b");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern LINE_COL_SUFFIX =
            Pattern.compile(":\\d+(?::\\d+)?$");
    private static final Pattern NUMBER_LITERAL =
            Pattern.compile("\\b\\d+\\b");
    private static final Pattern WHITESPACE_RUN =
            Pattern.compile("\\s+");

    private static final List<String> JAVA_RUNTIME_PREFIXES = List.of(
            "java.", "javax.", "jakarta.", "sun.", "com.sun.", "jdk.",
            "org.springframework.", "org.apache.catalina.", "org.apache.tomcat.",
            "org.apache.coyote.", "io.netty.", "org.hibernate.", "org.junit.",
            "kotlin.", "kotlinx."
    );
    private static final List<String> JS_RUNTIME_MARKERS = List.of(
            "node:internal/", "internal/", "node_modules/"
    );
    private static final List<String> PYTHON_RUNTIME_MARKERS = List.of(
            "/usr/lib/python", "/usr/local/lib/python", "site-packages/", "<frozen "
    );
    private static final List<String> GO_RUNTIME_PREFIXES = List.of(
            "runtime/", "testing.", "net/http."
    );
    private static final List<String> RUST_RUNTIME_PREFIXES = List.of(
            "std::", "core::", "alloc::", "tokio::", "rust_begin_unwind", "__rust_", "backtrace::"
    );

    public static ParsedError parse(String stackTrace, String explicitErrorType, String explicitErrorMessage) {
        String normalizedTrace = stackTrace == null ? "" : stackTrace.replace("\r\n", "\n").replace('\r', '\n').trim();
        String[] lines = normalizedTrace.isEmpty() ? new String[0] : normalizedTrace.split("\n");

        ParsedComponents parsed = detectAndParse(lines);

        String fingerprintType = firstNonBlank(parsed.fingerprintType(), parsed.errorType(), explicitErrorType, "UnknownError");
        String fingerprintMessage = firstNonBlank(parsed.errorMessage(), explicitErrorMessage, "");
        String fingerprint = computeFingerprint(fingerprintType, parsed.fingerprintFrames(), fingerprintMessage);

        String storedType = truncate(firstNonBlank(explicitErrorType, parsed.errorType(), "UnknownError"), MAX_ERROR_TYPE_LENGTH);
        String storedMessage = truncateNullable(firstNonBlank(explicitErrorMessage, parsed.errorMessage(), null), MAX_ERROR_MESSAGE_LENGTH);

        return new ParsedError(fingerprint, storedType, storedMessage, parsed.fingerprintFrames());
    }

    private static ParsedComponents detectAndParse(String[] lines) {
        if (lines.length == 0) {
            return new ParsedComponents(null, null, List.of());
        }

        String first = lines[0].trim();
        if (first.startsWith("Traceback (most recent call last)")) {
            return parsePython(lines);
        }
        if (RUST_PANIC_HEADER.matcher(first).matches()) {
            return parseRust(lines);
        }
        if (first.startsWith("panic:")) {
            return parseGo(lines);
        }
        if (containsJavaFrame(lines)) {
            return parseJava(lines);
        }
        if (containsJsFrame(lines)) {
            return parseNodeJs(lines);
        }
        if (containsRustBacktraceFrame(lines)) {
            return parseRust(lines);
        }
        return parseGeneric(lines);
    }

    private static ParsedComponents parseJava(String[] lines) {
        // Prefer the deepest "Caused by:" section so wrapper exceptions do not collide.
        int startIdx = 0;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().startsWith("Caused by:")) {
                startIdx = i;
            }
        }

        String headerLine = lines[startIdx].trim();
        if (headerLine.startsWith("Caused by:")) {
            headerLine = headerLine.substring("Caused by:".length()).trim();
        }
        String[] typeAndMsg = splitTypeAndMessage(headerLine);

        List<String> appFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        for (int i = startIdx + 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.startsWith("Caused by:")) {
                break;
            }
            Matcher matcher = JAVA_FRAME.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            String symbol = matcher.group(1);
            String file = matcher.group(2);
            String frame = symbol + "(" + file + ")";
            allFrames.add(frame);
            if (!startsWithAny(symbol, JAVA_RUNTIME_PREFIXES)) {
                appFrames.add(frame);
            }
        }
        return new ParsedComponents(typeAndMsg[0], typeAndMsg[1], selectFrames(appFrames, allFrames));
    }

    private static ParsedComponents parseNodeJs(String[] lines) {
        String[] typeAndMsg = splitTypeAndMessage(lines[0].trim());
        List<String> appFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            Matcher withFn = JS_FRAME_WITH_FN.matcher(line);
            String rawPath;
            String frame;
            if (withFn.matches()) {
                String fn = withFn.group(1) == null ? "" : withFn.group(1).trim();
                rawPath = withFn.group(2).trim();
                frame = fn.isEmpty() ? tailPath(rawPath) : fn + "(" + tailPath(rawPath) + ")";
            } else {
                Matcher bare = JS_FRAME_BARE.matcher(line);
                if (!bare.matches()) {
                    continue;
                }
                rawPath = bare.group(1).trim();
                frame = tailPath(rawPath);
            }
            allFrames.add(frame);
            if (!containsAny(rawPath, JS_RUNTIME_MARKERS)) {
                appFrames.add(frame);
            }
        }
        return new ParsedComponents(typeAndMsg[0], typeAndMsg[1], selectFrames(appFrames, allFrames));
    }

    private static ParsedComponents parsePython(String[] lines) {
        List<String> appFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        for (String rawLine : lines) {
            Matcher matcher = PYTHON_FRAME.matcher(rawLine);
            if (!matcher.matches()) {
                continue;
            }
            String rawPath = matcher.group(1).trim();
            String fn = matcher.group(2) == null ? "" : matcher.group(2).trim();
            String normalizedPath = tailPath(rawPath);
            String frame = fn.isEmpty() ? normalizedPath : normalizedPath + ":" + fn;
            allFrames.add(frame);
            if (!containsAny(rawPath, PYTHON_RUNTIME_MARKERS)) {
                appFrames.add(frame);
            }
        }
        // Python tracebacks print outermost frames first and the failure site last.
        Collections.reverse(appFrames);
        Collections.reverse(allFrames);
        // Python tracebacks put the exception type and message on the last non-blank line.
        String exceptionLine = lastNonBlankLine(lines);
        String[] typeAndMsg = splitTypeAndMessage(exceptionLine);
        return new ParsedComponents(typeAndMsg[0], typeAndMsg[1], selectFrames(appFrames, allFrames));
    }

    private static ParsedComponents parseGo(String[] lines) {
        String header = lines[0].trim();
        String message = header.substring("panic:".length()).trim();
        String errorType = "panic";

        List<String> appFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        String pendingFunc = null;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("goroutine ")) {
                pendingFunc = null;
                continue;
            }
            Matcher fileMatcher = GO_FILE_FRAME.matcher(line);
            if (fileMatcher.matches()) {
                String normalizedPath = tailPath(fileMatcher.group(1));
                String frame = pendingFunc == null ? normalizedPath : pendingFunc + "(" + normalizedPath + ")";
                allFrames.add(frame);
                if (pendingFunc == null || !startsWithAny(pendingFunc, GO_RUNTIME_PREFIXES)) {
                    appFrames.add(frame);
                }
                pendingFunc = null;
                continue;
            }
            Matcher funcMatcher = GO_FUNC_CALL.matcher(line);
            if (funcMatcher.matches()) {
                pendingFunc = funcMatcher.group(1).trim();
            }
        }
        return new ParsedComponents(errorType, message, selectFrames(appFrames, allFrames));
    }

    private static ParsedComponents parseRust(String[] lines) {
        String first = lines[0].trim();
        Matcher panicMatcher = RUST_PANIC_HEADER.matcher(first);
        String errorType = "panic";
        String message = null;
        List<String> appFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        int frameStart = 0;

        if (panicMatcher.matches()) {
            String location = tailPath(panicMatcher.group(1).trim());
            appFrames.add(location);
            allFrames.add(location);
            String trailing = panicMatcher.group(2) == null ? "" : panicMatcher.group(2).trim();
            if (!trailing.isEmpty()) {
                message = trailing;
            } else if (lines.length > 1 && !lines[1].trim().isEmpty()
                    && !lines[1].trim().startsWith("stack backtrace:")) {
                message = lines[1].trim();
                frameStart = 2;
            } else {
                frameStart = 1;
            }
        } else {
            String[] typeAndMsg = splitTypeAndMessage(first);
            errorType = typeAndMsg[0];
            message = typeAndMsg[1];
        }

        for (int i = frameStart; i < lines.length; i++) {
            Matcher matcher = RUST_BACKTRACE_FRAME.matcher(lines[i]);
            if (!matcher.matches()) {
                continue;
            }
            String symbol = RUST_SYMBOL_HASH.matcher(matcher.group(1).trim()).replaceAll("");
            allFrames.add(symbol);
            if (!startsWithAny(symbol, RUST_RUNTIME_PREFIXES)) {
                appFrames.add(symbol);
            }
        }
        return new ParsedComponents(errorType, message, selectFrames(appFrames, allFrames));
    }

    private static ParsedComponents parseGeneric(String[] lines) {
        String[] typeAndMsg = splitTypeAndMessage(lines[0].trim());
        List<String> frames = new ArrayList<>();
        for (int i = 1; i < lines.length && frames.size() < MAX_FINGERPRINT_FRAMES; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String normalized = LINE_COL_SUFFIX.matcher(normalizeDynamicTokens(line)).replaceAll("");
            frames.add(truncate(normalized, 200));
        }
        String normalizedFingerprintType = normalizeDynamicTokens(typeAndMsg[0]);
        return new ParsedComponents(typeAndMsg[0], normalizedFingerprintType, typeAndMsg[1], List.copyOf(frames));
    }

    private static String computeFingerprint(String errorType, List<String> frames, String errorMessage) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(errorType.trim().toLowerCase(Locale.ROOT));
        if (!frames.isEmpty()) {
            for (String frame : frames) {
                canonical.append('\n').append(frame.trim().toLowerCase(Locale.ROOT));
            }
        } else if (errorMessage != null && !errorMessage.isBlank()) {
            canonical.append('\n').append(normalizeDynamicTokens(errorMessage).toLowerCase(Locale.ROOT));
        }
        return CryptoUtils.sha256Hex(canonical.toString());
    }

    static String normalizeDynamicTokens(String input) {
        String s = input.trim();
        s = UUID_PATTERN.matcher(s).replaceAll("<uuid>");
        s = ISO_TIMESTAMP.matcher(s).replaceAll("<ts>");
        s = EMAIL_PATTERN.matcher(s).replaceAll("<email>");
        s = HEX_POINTER.matcher(s).replaceAll("<hex>");
        s = NUMBER_LITERAL.matcher(s).replaceAll("<num>");
        s = WHITESPACE_RUN.matcher(s).replaceAll(" ");
        return s.trim();
    }

    private static String[] splitTypeAndMessage(String headerLine) {
        if (headerLine == null || headerLine.isBlank()) {
            return new String[]{"UnknownError", null};
        }
        Matcher exc = EXCEPTION_HEADER.matcher(headerLine);
        if (exc.matches()) {
            String type = exc.group(1).trim();
            String msg = exc.group(2) == null || exc.group(2).isBlank() ? null : exc.group(2).trim();
            return new String[]{type, msg};
        }
        int colon = headerLine.indexOf(':');
        if (colon > 0 && colon <= 120) {
            String candidateType = headerLine.substring(0, colon).trim();
            String rest = headerLine.substring(colon + 1).trim();
            if (!candidateType.contains(" ")) {
                return new String[]{candidateType, rest.isEmpty() ? null : rest};
            }
        }
        return new String[]{truncate(headerLine, MAX_ERROR_TYPE_LENGTH), headerLine};
    }

    private static String tailPath(String rawPath) {
        String normalized = rawPath.replace('\\', '/');
        String stripped = LINE_COL_SUFFIX.matcher(normalized).replaceAll("");
        String[] parts = stripped.split("/");
        if (parts.length <= 2) {
            return stripped;
        }
        return parts[parts.length - 2] + "/" + parts[parts.length - 1];
    }

    private static List<String> selectFrames(List<String> appFrames, List<String> allFrames) {
        List<String> source = appFrames.isEmpty() ? allFrames : appFrames;
        int end = Math.min(source.size(), MAX_FINGERPRINT_FRAMES);
        return List.copyOf(source.subList(0, end));
    }

    private static boolean containsJavaFrame(String[] lines) {
        for (int i = 1; i < Math.min(lines.length, 30); i++) {
            if (JAVA_FRAME.matcher(lines[i].trim()).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsJsFrame(String[] lines) {
        for (int i = 1; i < Math.min(lines.length, 30); i++) {
            String trimmed = lines[i].trim();
            if (JS_FRAME_WITH_FN.matcher(trimmed).matches() || JS_FRAME_BARE.matcher(trimmed).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsRustBacktraceFrame(String[] lines) {
        for (int i = 0; i < Math.min(lines.length, 30); i++) {
            if (RUST_BACKTRACE_FRAME.matcher(lines[i]).matches()) {
                return true;
            }
        }
        return false;
    }

    private static String lastNonBlankLine(String[] lines) {
        for (int i = lines.length - 1; i >= 0; i--) {
            String trimmed = lines[i].trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "";
    }

    private static boolean startsWithAny(String value, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String value, List<String> markers) {
        for (String marker : markers) {
            if (value.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return null;
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static String truncateNullable(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return truncate(value, maxLen);
    }

    public record ParsedError(
            String fingerprint,
            String errorType,
            String errorMessage,
            List<String> normalizedFrames
    ) {
    }

    private record ParsedComponents(
            String errorType,
            String fingerprintType,
            String errorMessage,
            List<String> fingerprintFrames
    ) {
        private ParsedComponents(String errorType, String errorMessage, List<String> fingerprintFrames) {
            this(errorType, errorType, errorMessage, fingerprintFrames);
        }
    }
}
