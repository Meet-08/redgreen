package com.meet.redgreen.features.openobserve;

import com.meet.redgreen.config.OpenObserveProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.util.CryptoUtils;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OtlpStreamResolverServiceTest {

    private static final String PROXY_SECRET = "super-secret-proxy-token-value";
    private static final String RAW_KEY = "rg_live_a1b2c3d4_secretvalue";
    private static final String KEY_HASH = CryptoUtils.sha256Hex(RAW_KEY);

    private static OpenObserveProperties properties(Duration ttl) {
        return new OpenObserveProperties(
                "http://openobserve:5080/",
                "default",
                "reader@example.com",
                "reader-password-secret",
                PROXY_SECRET,
                ttl
        );
    }

    @Test
    void rejectsMissingOrWrongProxySecretBeforeTouchingDb() {
        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.resolveStream(null, RAW_KEY))
                .isInstanceOf(AppException.Forbidden.class);
        assertThatThrownBy(() -> service.resolveStream("wrong-secret", RAW_KEY))
                .isInstanceOf(AppException.Forbidden.class);
        verifyNoInteractions(repo);
    }

    @Test
    void rejectsMissingOrBlankApiKeyBeforeTouchingDb() {
        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, null))
                .isInstanceOf(AppException.Unauthorized.class);
        assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, "   "))
                .isInstanceOf(AppException.Unauthorized.class);
        verifyNoInteractions(repo);
    }

    @Test
    void cachesPositiveHitsForTtlAndRefreshesAfterExpiry() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-31T12:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        when(repo.findActiveStreamByApiKeyHash(KEY_HASH)).thenReturn(Optional.of("rg_orders_api_1234"));

        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), mutableClock);

        assertThat(service.resolveStream(PROXY_SECRET, RAW_KEY)).isEqualTo("rg_orders_api_1234");
        now.set(now.get().plusSeconds(30));
        assertThat(service.resolveStream(PROXY_SECRET, RAW_KEY)).isEqualTo("rg_orders_api_1234");
        verify(repo, times(1)).findActiveStreamByApiKeyHash(KEY_HASH);

        now.set(now.get().plusSeconds(20)); // +50s total > 45s TTL
        assertThat(service.resolveStream(PROXY_SECRET, RAW_KEY)).isEqualTo("rg_orders_api_1234");
        verify(repo, times(2)).findActiveStreamByApiKeyHash(KEY_HASH);
    }

    @Test
    void doesNotCacheNegativeLookups() {
        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        when(repo.findActiveStreamByApiKeyHash(KEY_HASH)).thenReturn(Optional.empty());

        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, RAW_KEY))
                .isInstanceOf(AppException.Unauthorized.class);
        assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, RAW_KEY))
                .isInstanceOf(AppException.Unauthorized.class);
        assertThat(service.cacheSize()).isZero();
        verify(repo, times(2)).findActiveStreamByApiKeyHash(KEY_HASH);
    }

    @Test
    void evictByStreamImmediatelyRemovesCachedMapping() {
        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        when(repo.findActiveStreamByApiKeyHash(KEY_HASH)).thenReturn(Optional.of("rg_orders_api_1234"));

        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        assertThat(service.resolveStream(PROXY_SECRET, RAW_KEY)).isEqualTo("rg_orders_api_1234");
        assertThat(service.cacheSize()).isEqualTo(1);

        service.evictByStream("rg_other_stream");
        assertThat(service.cacheSize()).isEqualTo(1);

        service.evictByStream("rg_orders_api_1234");
        assertThat(service.cacheSize()).isZero();
    }

    @Test
    void inFlightLookupCannotRepopulateCacheAfterEviction() throws Exception {
        CountDownLatch dbReadStarted = new CountDownLatch(1);
        CountDownLatch releaseDbRead = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();

        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        when(repo.findActiveStreamByApiKeyHash(KEY_HASH)).thenAnswer(inv -> {
            int attempt = calls.incrementAndGet();
            if (attempt == 1) {
                dbReadStarted.countDown();
                releaseDbRead.await(5, TimeUnit.SECONDS);
                return Optional.of("rg_orders_api_1234");
            }
            return Optional.empty();
        });

        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<String> inFlight = executor.submit(() -> service.resolveStream(PROXY_SECRET, RAW_KEY));
            assertThat(dbReadStarted.await(5, TimeUnit.SECONDS)).isTrue();

            service.evictByStream("rg_orders_api_1234");
            releaseDbRead.countDown();

            assertThat(inFlight.get(5, TimeUnit.SECONDS)).isEqualTo("rg_orders_api_1234");
            assertThat(service.cacheSize()).isZero();
            assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, RAW_KEY))
                    .isInstanceOf(AppException.Unauthorized.class);
            verify(repo, times(2)).findActiveStreamByApiKeyHash(KEY_HASH);
        }
    }

    @Test
    void failsInternallyIfDbReturnsInvalidStreamName() {
        ProjectJdbcRepository repo = mock(ProjectJdbcRepository.class);
        when(repo.findActiveStreamByApiKeyHash(KEY_HASH)).thenReturn(Optional.of("evil; DROP TABLE projects"));

        OtlpStreamResolverService service = new OtlpStreamResolverService(
                repo, properties(Duration.ofSeconds(45)), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.resolveStream(PROXY_SECRET, RAW_KEY))
                .isInstanceOf(AppException.Internal.class);
        assertThat(service.cacheSize()).isZero();
    }

    @Test
    void propertiesRedactsSecretsAndStripsTrailingSlash() {
        OpenObserveProperties props = properties(Duration.ofSeconds(30));
        assertThat(props.baseUrl()).isEqualTo("http://openobserve:5080");
        assertThat(props.toString())
                .doesNotContain("reader-password-secret")
                .doesNotContain(PROXY_SECRET)
                .contains("[REDACTED]");
    }
}
