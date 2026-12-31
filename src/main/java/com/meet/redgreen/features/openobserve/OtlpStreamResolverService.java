package com.meet.redgreen.features.openobserve;

import com.meet.redgreen.config.OpenObserveProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.util.CryptoUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Resolves an ingestion X-RedGreen-Key to its active project's OpenObserve stream
 * for the internal reverse-proxy auth check (GET /internal/otlp/resolve).
 *
 * <p>Only positive hits are cached (keyed by lowercase SHA-256 hex digest) with a
 * short TTL and bounded capacity. Plaintext keys and hashes are never logged.
 */
@Slf4j
@Service
public class OtlpStreamResolverService {

    static final int MAX_CACHE_ENTRIES = 10_000;
    private static final Pattern STREAM_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_]*$");

    private final ProjectJdbcRepository projectJdbcRepository;
    private final OpenObserveProperties properties;
    private final Clock clock;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final Object cacheLock = new Object();
    private volatile long revocationEpoch = 0L;

    public OtlpStreamResolverService(
            ProjectJdbcRepository projectJdbcRepository,
            OpenObserveProperties properties,
            Clock clock
    ) {
        this.projectJdbcRepository = projectJdbcRepository;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public String resolveStream(String proxySharedSecret, String rawApiKey) {
        if (proxySharedSecret == null
                || !CryptoUtils.constantTimeEquals(properties.proxySharedSecret(), proxySharedSecret)) {
            throw new AppException.Forbidden();
        }
        if (rawApiKey == null || rawApiKey.isBlank()) {
            throw new AppException.Unauthorized();
        }

        String apiKeyHash = CryptoUtils.sha256Hex(rawApiKey.trim());
        Instant now = Instant.now(clock);

        CacheEntry cached = cache.get(apiKeyHash);
        if (cached != null) {
            if (now.isBefore(cached.expiresAt())) {
                return cached.stream();
            }
            cache.remove(apiKeyHash, cached);
        }

        long observedEpoch = revocationEpoch;
        String stream = projectJdbcRepository.findActiveStreamByApiKeyHash(apiKeyHash)
                .orElseThrow(AppException.Unauthorized::new);
        if (!STREAM_PATTERN.matcher(stream).matches()) {
            log.error("Project returned invalid openobserve_stream value");
            throw new AppException.Internal("Invalid project OpenObserve stream configuration");
        }

        cacheHit(apiKeyHash, stream, now, observedEpoch);
        return stream;
    }

    /**
     * Immediately drops cached key mappings pointing to the given stream when a key
     * is rotated or a project is deactivated/deleted, and bumps the revocation epoch
     * so concurrent in-flight DB lookups cannot repopulate stale entries.
     */
    public void evictByStream(String openobserveStream) {
        if (openobserveStream == null || openobserveStream.isBlank()) {
            return;
        }
        synchronized (cacheLock) {
            revocationEpoch++;
            cache.values().removeIf(entry -> openobserveStream.equals(entry.stream()));
        }
    }

    int cacheSize() {
        return cache.size();
    }

    private void cacheHit(String apiKeyHash, String stream, Instant now, long observedEpoch) {
        synchronized (cacheLock) {
            if (revocationEpoch != observedEpoch) {
                return;
            }
            if (cache.size() >= MAX_CACHE_ENTRIES) {
                cache.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
            }
            if (cache.size() >= MAX_CACHE_ENTRIES && !cache.containsKey(apiKeyHash)) {
                return;
            }
            cache.put(apiKeyHash, new CacheEntry(stream, now.plus(properties.resolveCacheTtl())));
        }
    }

    private record CacheEntry(String stream, Instant expiresAt) {
    }
}
