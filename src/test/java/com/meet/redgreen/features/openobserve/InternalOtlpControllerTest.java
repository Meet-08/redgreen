package com.meet.redgreen.features.openobserve;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.error.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalOtlpControllerTest {

    private OtlpStreamResolverService resolverService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        resolverService = mock(OtlpStreamResolverService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new InternalOtlpController(resolverService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void returnsStreamHeaderWithNoStoreOnValidKey() throws Exception {
        when(resolverService.resolveStream("proxy-secret", "rg_live_abc")).thenReturn("rg_orders_api_1234");

        mockMvc.perform(get("/internal/otlp/resolve")
                        .header(InternalOtlpController.PROXY_SECRET_HEADER, "proxy-secret")
                        .header(InternalOtlpController.API_KEY_HEADER, "rg_live_abc"))
                .andExpect(status().isOk())
                .andExpect(header().string(InternalOtlpController.STREAM_HEADER, "rg_orders_api_1234"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(""));
    }

    @Test
    void returns403WhenProxySecretRejected() throws Exception {
        when(resolverService.resolveStream("bad", "rg_live_abc"))
                .thenThrow(new AppException.Forbidden());

        mockMvc.perform(get("/internal/otlp/resolve")
                        .header(InternalOtlpController.PROXY_SECRET_HEADER, "bad")
                        .header(InternalOtlpController.API_KEY_HEADER, "rg_live_abc"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void returns401WhenApiKeyInvalid() throws Exception {
        when(resolverService.resolveStream("proxy-secret", "bad-key"))
                .thenThrow(new AppException.Unauthorized());

        mockMvc.perform(get("/internal/otlp/resolve")
                        .header(InternalOtlpController.PROXY_SECRET_HEADER, "proxy-secret")
                        .header(InternalOtlpController.API_KEY_HEADER, "bad-key"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").exists());
    }
}
