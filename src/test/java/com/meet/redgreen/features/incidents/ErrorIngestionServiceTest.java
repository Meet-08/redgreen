package com.meet.redgreen.features.incidents;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestRequest;
import com.meet.redgreen.features.incidents.IncidentDtos.ErrorIngestResponse;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetectedEvent;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentUpsertResult;
import com.meet.redgreen.features.projects.ProjectJdbcRepository;
import com.meet.redgreen.features.projects.ProjectJdbcRepository.ActiveIngestionProject;
import com.meet.redgreen.util.CryptoUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ErrorIngestionServiceTest {

    private static final String RAW_KEY = "rg_live_a1b2c3d4_secretvalue";
    private static final String KEY_HASH = CryptoUtils.sha256Hex(RAW_KEY);
    private static final Instant FIXED_NOW = Instant.parse("2026-12-31T15:00:00Z");
    private static final UUID PROJECT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID INCIDENT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String JAVA_TRACE = """
            java.lang.NullPointerException: cart was null
                at com.example.checkout.CartService.submit(CartService.java:42)
            """;

    private ProjectJdbcRepository projectJdbcRepository;
    private IncidentJdbcRepository incidentJdbcRepository;
    private TransactionTemplate transactionTemplate;
    private ApplicationEventPublisher eventPublisher;
    private ErrorIngestionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        projectJdbcRepository = mock(ProjectJdbcRepository.class);
        incidentJdbcRepository = mock(IncidentJdbcRepository.class);
        transactionTemplate = mock(TransactionTemplate.class);
        eventPublisher = mock(ApplicationEventPublisher.class);

        when(transactionTemplate.execute(any(TransactionCallback.class)))
                .thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));

        service = new ErrorIngestionService(
                projectJdbcRepository,
                incidentJdbcRepository,
                transactionTemplate,
                eventPublisher,
                new ObjectMapper(),
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void rejectsMissingOrUnknownApiKeyBeforeTouchingIncidentsOrEvents() {
        when(projectJdbcRepository.findActiveForIngestionByApiKeyHash(KEY_HASH)).thenReturn(Optional.empty());

        ErrorIngestRequest req = new ErrorIngestRequest(
                JAVA_TRACE, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.ingest(null, req)).isInstanceOf(AppException.Unauthorized.class);
        assertThatThrownBy(() -> service.ingest("   ", req)).isInstanceOf(AppException.Unauthorized.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, req)).isInstanceOf(AppException.Unauthorized.class);

        verifyNoInteractions(incidentJdbcRepository, eventPublisher);
    }

    @Test
    void validatesRequiredStackTraceAndOptionalFields() {
        stubActiveProject();

        assertThatThrownBy(() -> service.ingest(RAW_KEY, null))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, new ErrorIngestRequest(
                "   ", null, null, null, null, null, null, null, null, null)))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, new ErrorIngestRequest(
                JAVA_TRACE, "bad env!", null, null, null, null, null, null, null, null)))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, new ErrorIngestRequest(
                JAVA_TRACE, null, "URGENT", null, null, null, null, null, null, null)))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, new ErrorIngestRequest(
                JAVA_TRACE, null, null, null, "GET!", null, null, null, null, null)))
                .isInstanceOf(AppException.BadRequest.class);
        assertThatThrownBy(() -> service.ingest(RAW_KEY, new ErrorIngestRequest(
                JAVA_TRACE, null, null, null, null, null, "not-a-sha", null, null, null)))
                .isInstanceOf(AppException.BadRequest.class);

        verifyNoInteractions(incidentJdbcRepository, eventPublisher);
    }

    @Test
    void newIncidentSanitizesContextStripsQueryStringAndPublishesEvent() {
        stubActiveProject();
        when(incidentJdbcRepository.upsertOpenIncident(
                eq(PROJECT_ID),
                eq("production"),
                any(),
                eq("HIGH"),
                eq("4bf92f3577b34da6a3ce929d0e0e4736"),
                eq("java.lang.NullPointerException"),
                eq("cart was null"),
                eq(JAVA_TRACE.trim()),
                eq("POST"),
                eq("/api/checkout/submit"),
                eq("abcdef1234"),
                any(),
                eq(FIXED_NOW)
        )).thenReturn(new IncidentUpsertResult(INCIDENT_ID, true, 1L, "DETECTED"));

        ErrorIngestRequest request = new ErrorIngestRequest(
                JAVA_TRACE,
                null,
                null,
                "4bf92f3577b34da6a3ce929d0e0e4736",
                "post",
                "/api/checkout/submit?token=leak&foo=bar#section",
                "ABCDEF1234",
                null,
                null,
                Map.of(
                        "Authorization", "Bearer top-secret",
                        "Cookie", "rg_session=secret",
                        "password", "pw123",
                        "client_ip", "10.0.0.5"
                )
        );

        ErrorIngestResponse response = service.ingest(RAW_KEY, request);

        assertThat(response.incidentId()).isEqualTo(INCIDENT_ID);
        assertThat(response.isNewIncident()).isTrue();
        assertThat(response.occurrenceCount()).isEqualTo(1L);
        assertThat(response.status()).isEqualTo("DETECTED");
        assertThat(response.fingerprint()).matches("^[0-9a-f]{64}$");

        ArgumentCaptor<String> contextCaptor = ArgumentCaptor.forClass(String.class);
        verify(incidentJdbcRepository).upsertOpenIncident(
                eq(PROJECT_ID), eq("production"), eq(response.fingerprint()), eq("HIGH"),
                eq("4bf92f3577b34da6a3ce929d0e0e4736"), eq("java.lang.NullPointerException"),
                eq("cart was null"), eq(JAVA_TRACE.trim()), eq("POST"), eq("/api/checkout/submit"),
                eq("abcdef1234"), contextCaptor.capture(), eq(FIXED_NOW)
        );
        assertThat(contextCaptor.getValue())
                .isEqualTo("{\"client_ip\":\"10.0.0.5\"}");

        ArgumentCaptor<IncidentDetectedEvent> eventCaptor = ArgumentCaptor.forClass(IncidentDetectedEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue()).isEqualTo(new IncidentDetectedEvent(
                INCIDENT_ID,
                PROJECT_ID,
                "production",
                response.fingerprint(),
                "4bf92f3577b34da6a3ce929d0e0e4736",
                "rg_orders_api_1234",
                "alerts@example.com",
                FIXED_NOW
        ));
    }

    @Test
    void duplicateIncidentDoesNotPublishEventDuringRetryStorm() {
        stubActiveProject();
        when(incidentJdbcRepository.upsertOpenIncident(
                eq(PROJECT_ID), eq("production"), any(), eq("HIGH"),
                any(), any(), any(), any(), any(), any(), any(), eq("{}"), eq(FIXED_NOW)
        )).thenReturn(new IncidentUpsertResult(INCIDENT_ID, false, 42L, "NOTIFIED"));

        ErrorIngestRequest minimal = new ErrorIngestRequest(
                JAVA_TRACE, null, null, null, null, null, null, null, null, null);

        ErrorIngestResponse response = service.ingest(RAW_KEY, minimal);

        assertThat(response.incidentId()).isEqualTo(INCIDENT_ID);
        assertThat(response.isNewIncident()).isFalse();
        assertThat(response.occurrenceCount()).isEqualTo(42L);
        assertThat(response.status()).isEqualTo("NOTIFIED");
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void doesNotPublishEventWhenUpsertTransactionFails() {
        stubActiveProject();
        when(incidentJdbcRepository.upsertOpenIncident(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        )).thenThrow(new RuntimeException("db down"));

        ErrorIngestRequest minimal = new ErrorIngestRequest(
                JAVA_TRACE, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.ingest(RAW_KEY, minimal)).isInstanceOf(RuntimeException.class);
        verify(eventPublisher, never()).publishEvent(any());
    }

    private void stubActiveProject() {
        when(projectJdbcRepository.findActiveForIngestionByApiKeyHash(KEY_HASH))
                .thenReturn(Optional.of(new ActiveIngestionProject(
                        PROJECT_ID,
                        "rg_orders_api_1234",
                        "alerts@example.com"
                )));
    }
}
