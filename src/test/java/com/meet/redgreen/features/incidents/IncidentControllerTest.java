package com.meet.redgreen.features.incidents;

import com.meet.redgreen.error.GlobalExceptionHandler;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.ui.UiThemes;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IncidentControllerTest {
    @Test
    void deleteUsesSessionOwnerAndMapsMissingAndBusyIncidents() throws Exception {
        var repo = mock(IncidentJdbcRepository.class);
        var mvc = MockMvcBuilders.standaloneSetup(new IncidentController(new IncidentService(repo)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
        var user = mock(SessionPrincipal.class);
        UUID owner = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(user.userId()).thenReturn(owner);
        when(repo.lockForDeletion(id, owner)).thenReturn(false, true, true);
        when(repo.deleteWithoutActiveRun(id, owner)).thenReturn(0, 1);
        String path = "/api/v1/incidents/" + id;
        try {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
            mvc.perform(delete("/api/v1/incidents/bad-id")).andExpect(status().isNotFound());
            mvc.perform(delete(path)).andExpect(status().isNotFound());
            verify(repo, never()).deleteWithoutActiveRun(any(), any());
            mvc.perform(delete(path)).andExpect(status().isConflict());
            mvc.perform(delete(path)).andExpect(status().isNoContent());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void detailPageConfirmsDeletionOfTheDisplayedIncident() {
        var user = mock(SessionPrincipal.class);
        when(user.githubLogin()).thenReturn("owner");
        var incident = mock(IncidentDetail.class);
        UUID id = UUID.randomUUID();
        when(incident.id()).thenReturn(id);
        when(incident.projectId()).thenReturn(UUID.randomUUID());
        when(incident.projectName()).thenReturn("Demo");
        when(incident.environment()).thenReturn("staging");
        when(incident.status()).thenReturn("DETECTED");
        when(incident.severity()).thenReturn("HIGH");
        var html = new StringOutput();
        TemplateEngine.createPrecompiled(ContentType.Html).render("pages/incident-detail.jte",
                Map.of("user", user, "incident", incident, "themes", UiThemes.ALL), html);
        assertTrue(html.toString().contains("Delete incident permanently?"));
        assertTrue(html.toString().contains("Demo (staging)"));
        assertTrue(html.toString().contains("data-incident-id=\"" + id + "\""));
    }
}
