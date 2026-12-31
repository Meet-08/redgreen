package com.meet.redgreen.features.incidents;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.error.GlobalExceptionHandler;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestRequest;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ErrorIngestionControllerTest {

    private static final UUID INCIDENT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String FINGERPRINT = "a".repeat(64);

    private ErrorIngestionService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(ErrorIngestionService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ErrorIngestionController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void returns202AcceptedWhenNewIncidentCreated() throws Exception {
        when(service.ingest(eq("rg_live_abc"), any(ErrorIngestRequest.class)))
                .thenReturn(new ErrorIngestResponse(INCIDENT_ID, FINGERPRINT, true, 1L, "DETECTED"));

        mockMvc.perform(post("/api/v1/errors")
                        .header(ErrorIngestionController.API_KEY_HEADER, "rg_live_abc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "stack_trace": "RuntimeException: boom\\n at App.main(App.java:1)",
                                  "latest_commit_sha": "abcdef123456",
                                  "request_context": {"Authorization": "Bearer secret", "path": "/orders"}
                                }
                                """))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.incident_id").value(INCIDENT_ID.toString()))
                .andExpect(jsonPath("$.fingerprint").value(FINGERPRINT))
                .andExpect(jsonPath("$.is_new_incident").value(true))
                .andExpect(jsonPath("$.occurrence_count").value(1))
                .andExpect(jsonPath("$.status").value("DETECTED"));

        ArgumentCaptor<ErrorIngestRequest> captor = ArgumentCaptor.forClass(ErrorIngestRequest.class);
        org.mockito.Mockito.verify(service).ingest(eq("rg_live_abc"), captor.capture());
        assertThat(captor.getValue().commitSha()).isEqualTo("abcdef123456");
    }

    @Test
    void returns200OkWhenDeduplicated() throws Exception {
        when(service.ingest(eq("rg_live_abc"), any(ErrorIngestRequest.class)))
                .thenReturn(new ErrorIngestResponse(INCIDENT_ID, FINGERPRINT, false, 7L, "DETECTED"));

        mockMvc.perform(post("/api/v1/errors")
                        .header(ErrorIngestionController.API_KEY_HEADER, "rg_live_abc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"stack_trace": "RuntimeException: boom"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.is_new_incident").value(false))
                .andExpect(jsonPath("$.occurrence_count").value(7));
    }

    @Test
    void returns401OnInvalidKey() throws Exception {
        when(service.ingest(eq("bad-key"), any()))
                .thenThrow(new AppException.Unauthorized());

        mockMvc.perform(post("/api/v1/errors")
                        .header(ErrorIngestionController.API_KEY_HEADER, "bad-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"stack_trace": "boom"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void returns400OnMissingStackTrace() throws Exception {
        when(service.ingest(eq("rg_live_abc"), any()))
                .thenThrow(new AppException.BadRequest("stack_trace is required"));

        mockMvc.perform(post("/api/v1/errors")
                        .header(ErrorIngestionController.API_KEY_HEADER, "rg_live_abc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stack_trace is required"));
    }
}
