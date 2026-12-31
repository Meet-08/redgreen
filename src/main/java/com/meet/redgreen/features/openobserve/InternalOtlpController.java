package com.meet.redgreen.features.openobserve;

import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal-only endpoint invoked by Caddy forward_auth (or Nginx auth_request).
 * Must never be routed publicly at the reverse proxy edge.
 */
@RestController
@RequestMapping("/internal/otlp")
@RequiredArgsConstructor
public class InternalOtlpController {

    static final String PROXY_SECRET_HEADER = "X-Internal-Proxy-Secret";
    static final String API_KEY_HEADER = "X-RedGreen-Key";
    static final String STREAM_HEADER = "X-OpenObserve-Stream";

    private final OtlpStreamResolverService resolverService;

    @GetMapping("/resolve")
    public ResponseEntity<Void> resolve(
            @RequestHeader(value = PROXY_SECRET_HEADER, required = false) String proxySecret,
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey
    ) {
        String stream = resolverService.resolveStream(proxySecret, apiKey);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(STREAM_HEADER, stream)
                .build();
    }
}
