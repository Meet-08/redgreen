package com.meet.redgreen.features.incidents;

import com.meet.redgreen.features.incidents.StackTraceParser.ParsedError;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StackTraceParserTest {

    @Test
    void javaUsesDeepestCauseAndIgnoresLineNumbersAndFrameworkFrames() {
        String traceV1 = """
                jakarta.servlet.ServletException: Request processing failed
                    at org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:897)
                    at com.example.orders.OrderController.create(OrderController.java:30)
                Caused by: java.lang.NullPointerException: Cannot invoke "BigDecimal.add" for order 123
                    at java.base/java.util.Objects.requireNonNull(Objects.java:233)
                    at com.example.orders.OrderService.calculateTotal(OrderService.java:42)
                    at com.example.orders.OrderController.create(OrderController.java:35)
                """;
        String traceV2 = """
                jakarta.servlet.ServletException: Request processing failed
                    at org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:901)
                    at com.example.orders.OrderController.create(OrderController.java:31)
                Caused by: java.lang.NullPointerException: Cannot invoke "BigDecimal.add" for order 99999
                    at java.base/java.util.Objects.requireNonNull(Objects.java:235)
                    at com.example.orders.OrderService.calculateTotal(OrderService.java:58)
                    at com.example.orders.OrderController.create(OrderController.java:40)
                """;

        ParsedError first = StackTraceParser.parse(traceV1, null, null);
        ParsedError second = StackTraceParser.parse(traceV2, null, null);

        assertThat(first.errorType()).isEqualTo("java.lang.NullPointerException");
        assertThat(first.fingerprint()).matches("^[0-9a-f]{64}$");
        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.normalizedFrames()).containsExactly(
                "com.example.orders.OrderService.calculateTotal(OrderService.java)",
                "com.example.orders.OrderController.create(OrderController.java)"
        );
    }

    @Test
    void nodeJsNormalizesPathsAndIgnoresInternalModules() {
        String trace1 = """
                TypeError: Cannot read properties of undefined (reading 'email')
                    at node:internal/process/task_queues:95:5
                    at async createOrder (/app/src/orders/service.ts:42:17)
                    at async /app/node_modules/express/lib/router.js:12:4
                    at handlePost (/app/src/orders/handler.ts:18:9)
                """;
        String trace2 = """
                TypeError: Cannot read properties of undefined (reading 'email')
                    at node:internal/process/task_queues:99:1
                    at async createOrder (/srv/release-2/orders/service.ts:77:3)
                    at handlePost (/srv/release-2/orders/handler.ts:21:11)
                """;

        ParsedError first = StackTraceParser.parse(trace1, null, null);
        ParsedError second = StackTraceParser.parse(trace2, null, null);

        assertThat(first.errorType()).isEqualTo("TypeError");
        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.normalizedFrames()).containsExactly(
                "createOrder(orders/service.ts)",
                "handlePost(orders/handler.ts)"
        );
    }

    @Test
    void pythonReadsExceptionFromLastLineAndSkipsSitePackages() {
        String trace = """
                Traceback (most recent call last):
                  File "/usr/local/lib/python3.12/site-packages/flask/app.py", line 1484, in full_dispatch_request
                    rv = self.dispatch_request()
                  File "/app/billing/invoice.py", line 88, in compute_tax
                    return amount / rate
                ZeroDivisionError: division by zero
                """;

        ParsedError parsed = StackTraceParser.parse(trace, null, null);

        assertThat(parsed.errorType()).isEqualTo("ZeroDivisionError");
        assertThat(parsed.errorMessage()).isEqualTo("division by zero");
        assertThat(parsed.normalizedFrames()).containsExactly("billing/invoice.py:compute_tax");
        assertThat(parsed.fingerprint()).matches("^[0-9a-f]{64}$");
    }

    @Test
    void goPanicStripsOffsetsAndLineNumbers() {
        String trace1 = """
                panic: runtime error: invalid memory address or nil pointer dereference
                goroutine 17 [running]:
                runtime/debug.Stack()
                    /usr/local/go/src/runtime/debug/stack.go:24 +0x5e
                github.com/acme/api/orders.Charge(0xc00012a000)
                    /src/orders/charge.go:42 +0x1a4
                """;
        String trace2 = """
                panic: runtime error: invalid memory address or nil pointer dereference
                goroutine 99 [running]:
                github.com/acme/api/orders.Charge(0xc00099f000)
                    /build/orders/charge.go:50 +0x208
                """;

        ParsedError first = StackTraceParser.parse(trace1, null, null);
        ParsedError second = StackTraceParser.parse(trace2, null, null);

        assertThat(first.errorType()).isEqualTo("panic");
        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.normalizedFrames()).contains("github.com/acme/api/orders.Charge(orders/charge.go)");
    }

    @Test
    void rustPanicStripsThreadLineColAndSymbolHashes() {
        String trace1 = """
                thread 'tokio-runtime-worker' panicked at src/orders/handler.rs:42:5:
                called `Option::unwrap()` on a `None` value
                stack backtrace:
                   0: rust_begin_unwind
                   1: core::panicking::panic_fmt::h1234567890abcdef
                   2: orders_api::handler::create_order::habcdef0123456789
                """;
        String trace2 = """
                thread 'worker-7' panicked at /workspace/src/orders/handler.rs:99:13:
                called `Option::unwrap()` on a `None` value
                stack backtrace:
                   0: rust_begin_unwind
                   1: orders_api::handler::create_order::h9876543210fedcba
                """;

        ParsedError first = StackTraceParser.parse(trace1, null, null);
        ParsedError second = StackTraceParser.parse(trace2, null, null);

        assertThat(first.errorType()).isEqualTo("panic");
        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.normalizedFrames()).containsExactly(
                "orders/handler.rs",
                "orders_api::handler::create_order"
        );
    }

    @Test
    void pythonUsesInnermostFiveFramesSoSharedOuterCallsDoNotCollide() {
        String traceA = """
                Traceback (most recent call last):
                  File "/app/web/middleware.py", line 1, in m1
                  File "/app/web/middleware.py", line 2, in m2
                  File "/app/web/middleware.py", line 3, in m3
                  File "/app/web/middleware.py", line 4, in m4
                  File "/app/web/middleware.py", line 5, in m5
                  File "/app/billing/tax.py", line 10, in apply_tax
                  File "/app/billing/rates.py", line 20, in lookup_rate
                KeyError: 'CA'
                """;
        String traceB = """
                Traceback (most recent call last):
                  File "/app/web/middleware.py", line 1, in m1
                  File "/app/web/middleware.py", line 2, in m2
                  File "/app/web/middleware.py", line 3, in m3
                  File "/app/web/middleware.py", line 4, in m4
                  File "/app/web/middleware.py", line 5, in m5
                  File "/app/shipping/carrier.py", line 11, in quote
                  File "/app/shipping/zones.py", line 21, in lookup_zone
                KeyError: 'EU'
                """;

        ParsedError first = StackTraceParser.parse(traceA, null, null);
        ParsedError second = StackTraceParser.parse(traceB, null, null);

        assertThat(first.fingerprint()).isNotEqualTo(second.fingerprint());
        assertThat(first.normalizedFrames().getFirst()).isEqualTo("billing/rates.py:lookup_rate");
        assertThat(second.normalizedFrames().getFirst()).isEqualTo("shipping/zones.py:lookup_zone");
    }

    @Test
    void genericFallbackNormalizesChangingIdsInFirstLine() {
        ParsedError first = StackTraceParser.parse("Failed order 123", null, null);
        ParsedError second = StackTraceParser.parse("Failed order 456", null, null);

        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.errorType()).isEqualTo("Failed order 123");
    }

    @Test
    void messageOnlyFallbackNormalizesDynamicTokens() {
        ParsedError first = StackTraceParser.parse(
                "PaymentError: Failed order 12345 for user 550e8400-e29b-41d4-a716-446655440000 at 2026-12-31T10:00:00Z",
                null,
                null
        );
        ParsedError second = StackTraceParser.parse(
                "PaymentError: Failed order 98765 for user 11111111-2222-3333-4444-555555555555 at 2026-12-31T11:22:33Z",
                null,
                null
        );

        assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
        assertThat(first.fingerprint()).matches("^[0-9a-f]{64}$");
    }

    @Test
    void differentErrorsProduceDifferentFingerprints() {
        ParsedError npe = StackTraceParser.parse(
                "java.lang.NullPointerException: boom\n    at com.example.A.run(A.java:10)",
                null,
                null
        );
        ParsedError iae = StackTraceParser.parse(
                "java.lang.IllegalArgumentException: bad input\n    at com.example.A.run(A.java:10)",
                null,
                null
        );

        assertThat(npe.fingerprint()).isNotEqualTo(iae.fingerprint());
    }
}
