package com.meet.redgreen.features.ui;

import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.fix.FixPhase;
import com.meet.redgreen.features.incidents.IncidentJdbcRepository.RunView;
import com.meet.redgreen.features.auth.SessionPrincipal.AuthMethod;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentProject;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentSummary;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.ui.UiController.InstallationOption;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UiTemplateTest {

    private static final Instant NOW = Instant.parse("2026-12-30T15:00:00Z");

    private final TemplateEngine engine = TemplateEngine.createPrecompiled(ContentType.Html);

    @Test
    void triageRefreshesOnlyWhileWorkOrAnEmailDecisionIsPending() {
        var incident = mock(IncidentDetail.class);
        when(incident.projectAvailable()).thenReturn(true);
        when(incident.status()).thenReturn("DETECTED");
        assertThat(renderTriage(incident)).contains("Queued for triage", "data-refresh=\"5\"");

        when(incident.logsFetchedAt()).thenReturn(NOW);
        when(incident.recentLogs()).thenReturn("");
        when(incident.llmSummary()).thenReturn("Unexpected <value>");
        when(incident.suspectedFile()).thenReturn("Orders.java");
        when(incident.suspectedLine()).thenReturn(42);
        when(incident.status()).thenReturn("NOTIFIED");
        when(incident.notifiedAt()).thenReturn(NOW);
        when(incident.approvalExpiresAt()).thenReturn(Instant.now().plusSeconds(3600));
        assertThat(renderTriage(incident)).contains("No matching logs", "Orders.java:42", "Unexpected &lt;value&gt;",
                "Awaiting approval by email", "data-refresh=\"30\"");
        when(incident.approvalExpiresAt()).thenReturn(Instant.EPOCH);
        assertThat(renderTriage(incident)).contains("Approval links expired", "data-refresh=\"0\"");
        when(incident.status()).thenReturn("APPROVED");
        assertThat(renderTriage(incident)).contains("Approved", "data-refresh=\"5\"").doesNotContain("expired");
    }

    @Test
    void showsWorkerQueueAndActiveAttemptsUntilPublication() {
        var incident = mock(IncidentDetail.class);
        when(incident.status()).thenReturn("APPROVED");
        when(incident.projectAvailable()).thenReturn(true);
        assertThat(renderFix(incident)).contains("Waiting for worker").doesNotContain("Review PR");
        when(incident.status()).thenReturn("FIXING");
        assertThat(renderTriage(incident)).contains("data-refresh=\"5\"");
        var active = new RunView(UUID.randomUUID(), UUID.randomUUID(), 1, "RED_VERIFIED", FixPhase.REGRESSION, 2, 1,
                "abc", "redgreen/fix-123", "tests/<unsafe>.java", null, null, "team/app", null, null);
        assertThat(renderFix(incident, active)).contains("Verify the frozen test", "Attempt 2 of 3",
                "Failed before changes", "tests/&lt;unsafe&gt;.java").doesNotContain("Review PR");
        when(incident.status()).thenReturn("PR_OPENED");
        var done = new RunView(UUID.randomUUID(), UUID.randomUUID(), 2, "PR_OPENED", FixPhase.PUBLISH, null, 0,
                "abc", "redgreen/fix-456", "test.java", "src/Main.java", 42, "team/app", null, null);
        assertThat(renderFix(incident, done, active)).contains("https://github.com/team/app/pull/42",
                "Review PR #42", "src/Main.java", "Previous runs").doesNotContain("Running");
        assertThat(renderTriage(incident)).contains("data-refresh=\"0\"");
    }

    @Test
    void hidesIrrelevantRunsAndRejectsUntrustedPullDestinations() {
        var incident = mock(IncidentDetail.class);
        when(incident.status()).thenReturn("FAILED");
        assertThat(renderFix(incident)).doesNotContain("Automated fix");
        var failed = new RunView(UUID.randomUUID(), UUID.randomUUID(), 1, "TIMED_OUT", FixPhase.PUBLISH, null, 0,
                "abc", null, null, null, 1, "team/app", null, null);
        assertThat(renderFix(incident, failed)).contains("Timed out", "Check GitHub").doesNotContain("Review PR");
        var unsafe = new RunView(UUID.randomUUID(), UUID.randomUUID(), 1, "PR_OPENED", null, null, null,
                "abc", null, null, null, 1, "evil.com/../../redirect", null, null);
        assertThat(renderFix(incident, unsafe)).doesNotContain("href=");
    }

    @Test
    void runListLinksToIncidentAndPreservesFilterOnPagination() {
        var user = mock(SessionPrincipal.class);
        when(user.githubLogin()).thenReturn("alice");
        var run = new RunView(UUID.randomUUID(), UUID.randomUUID(), 1, "RUNNING", FixPhase.RED,
                2, 0, "abc", "branch", null, null, null, "team/app", null, null);
        var output = new StringOutput();
        engine.render("pages/fix-runs.jte", Map.of("user", user, "runs", List.of(run),
                "themes", UiThemes.ALL, "filter", "active", "hasNext", true), output);
        assertThat(output.toString()).contains("/incidents/" + run.incident() + "#incident-fix", "Attempt 2 of 3",
                "data-refresh=\"10\"", "filter=active&amp;page=2", "Generate a regression test");
    }

    private String renderFix(IncidentDetail incident, RunView... runs) {
        var output = new StringOutput();
        engine.render("components/remediation.jte", Map.of("incident", incident, "runs", List.of(runs),
                "tsFmt", java.time.format.DateTimeFormatter.ISO_INSTANT), output);
        return output.toString();
    }

    private String renderTriage(IncidentDetail incident) {
        var output = new StringOutput();
        engine.render("components/triage.jte", Map.of("incident", incident, "enabled", true,
                "tsFmt", java.time.format.DateTimeFormatter.ISO_INSTANT), output);
        return output.toString();
    }

    @Test
    void loginPageRendersSnowWhiteThemeAndEscapesErrorMessage() {
        StringOutput output = new StringOutput();
        engine.render("pages/login.jte", Map.of(
                "errorMessage", "GitHub sign-in was cancelled.",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        String html = output.toString();
        assertThat(html)
                .contains("data-theme=\"snow\"")
                .contains("data-rg-themes=\"snow,crimson-moon\"")
                .contains("data-theme-select")
                .contains("Snow White")
                .contains("Crimson Moon")
                .contains("value=\"crimson-moon\"")
                .contains("/api/v1/auth/github/login")
                .contains("/images/login-hero.jpg")
                .contains("GitHub sign-in was cancelled.");
    }

    @Test
    void dashboardRendersProjectsTableAndEscapesUserContent() {
        UUID userId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        ProjectSummary project = new ProjectSummary(
                projectId,
                "orders-api-a1b2c3d4",
                "<script>alert(1)</script> Orders API",
                "rg_live_a1b2c3d4",
                UUID.randomUUID(),
                77L,
                "acme/orders-api",
                "develop",
                "alice@acme.com",
                "rg_orders_api_a1b2c3d4",
                true,
                userId,
                NOW,
                NOW
        );

        StringOutput output = new StringOutput();
        engine.render("pages/dashboard.jte", Map.of(
                "user", user,
                "projects", List.of(project),
                "activeNav", "dashboard",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        String html = output.toString();
        assertThat(html)
                .contains("data-theme=\"snow\"")
                .contains("acme/orders-api")
                .contains("rg_live_a1b2c3d4")
                .contains("data-setup-stream=\"rg_orders_api_a1b2c3d4\"")
                .contains("data-rotate-id=\"" + projectId + "\"")
                .contains("data-rotate-stream=\"rg_orders_api_a1b2c3d4\"")
                .contains("data-deactivate-id=\"" + projectId + "\"")
                .doesNotContain("data-delete-id=\"" + projectId + "\"")
                .doesNotContain("<script>alert(1)</script>")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .contains("id=\"setup-dialog\"")
                .contains("id=\"rotate-confirm-dialog\"")
                .contains("id=\"deactivate-confirm-dialog\"")
                .contains("id=\"delete-confirm-dialog\"")
                .contains("id=\"key-reveal-dialog\"");
    }

    @Test
    void dashboardShowsDeleteButtonOnlyForInactiveProjects() {
        UUID userId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        ProjectSummary inactive = new ProjectSummary(
                projectId, "old-api-a1b2c3d4", "Old API", "rg_live_a1b2c3d4",
                UUID.randomUUID(), 88L, "acme/old-api", "main", "alice@acme.com",
                "rg_old_api_a1b2c3d4", false, userId, NOW, NOW
        );

        StringOutput output = new StringOutput();
        engine.render("pages/dashboard.jte", Map.of(
                "user", user,
                "projects", List.of(inactive),
                "activeNav", "dashboard",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        assertThat(output.toString())
                .contains("data-delete-id=\"" + projectId + "\"")
                .doesNotContain("data-rotate-id=\"" + projectId + "\"")
                .doesNotContain("data-deactivate-id=\"" + projectId + "\"");
    }

    @Test
    void newProjectPagePreselectsInstallationAndDisablesSuspended() {
        UUID userId = UUID.randomUUID();
        UUID activeUuid = UUID.randomUUID();
        UUID suspendedUuid = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        List<InstallationOption> installations = List.of(
                new InstallationOption(activeUuid, 555L, "acme", "ORGANIZATION", "ACTIVE",
                        "https://github.com/organizations/acme/settings/installations/555"),
                new InstallationOption(suspendedUuid, 666L, "old-org", "ORGANIZATION", "SUSPENDED",
                        "https://github.com/organizations/old-org/settings/installations/666")
        );

        StringOutput output = new StringOutput();
        engine.render("pages/project-new.jte", Map.of(
                "user", user,
                "installations", installations,
                "selectedInstallationUuid", activeUuid.toString(),
                "installAppUrl", "https://github.com/apps/redgreen-app/installations/new",
                "activeNav", "connect",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        String html = output.toString();
        assertThat(html)
                .containsPattern("value=\"" + activeUuid + "\"[^>]*selected")
                .containsPattern("value=\"" + suspendedUuid + "\"[^>]*disabled")
                .contains("data-manage-url=\"https://github.com/organizations/acme/settings/installations/555\"")
                .contains("https://github.com/apps/redgreen-app/installations/new")
                .contains("value=\"alice@acme.com\"")
                .contains("id=\"connect-project-form\"")
                .contains("id=\"key-reveal-dialog\"");
    }

    @Test
    void setupPendingPageRendersCleanly() {
        StringOutput output = new StringOutput();
        engine.render("pages/setup-pending.jte", Map.of(
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        assertThat(output.toString())
                .contains("data-theme=\"snow\"")
                .contains("Installation requested")
                .contains("href=\"/dashboard\"");
    }

    @Test
    void dashboardShowsOpenIncidentCountBadgeAndIncidentsNavLink() {
        UUID userId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        ProjectSummary project = new ProjectSummary(
                projectId, "orders-api-a1b2c3d4", "Orders API", "rg_live_a1b2c3d4",
                UUID.randomUUID(), 77L, "acme/orders-api", "main", "alice@acme.com",
                "rg_orders_api_a1b2c3d4", true, userId, NOW, NOW
        );

        StringOutput output = new StringOutput();
        engine.render("pages/dashboard.jte", Map.of(
                "user", user,
                "projects", List.of(project),
                "openIncidentCounts", Map.of(projectId, 3L),
                "activeNav", "dashboard",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        assertThat(output.toString())
                .contains("href=\"/incidents\"")
                .contains("href=\"/incidents?project=" + projectId + "\"")
                .contains("3 open");
    }

    @Test
    void incidentsListRendersRowsFiltersAndEscapesContent() {
        UUID userId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID incidentId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        IncidentProject project = new IncidentProject(projectId, "Orders API");
        IncidentSummary inc = new IncidentSummary(
                incidentId, projectId, "Orders API", "acme/orders-api", "staging",
                "a".repeat(64), "DETECTED", "CRITICAL", "4bf92f3577b34da6a3ce929d0e0e4736",
                "<script>x</script>Panic", "boom", "POST", "/api/orders/checkout",
                14L, NOW, NOW
        );

        StringOutput output = new StringOutput();
        engine.render("pages/incidents.jte", Map.ofEntries(
                Map.entry("user", user),
                Map.entry("incidents", List.of(inc)),
                Map.entry("projects", List.of(project)),
                Map.entry("statuses", List.of("DETECTED", "RESOLVED")),
                Map.entry("environments", List.of("production", "staging")),
                Map.entry("selectedProject", projectId.toString()),
                Map.entry("selectedStatus", "DETECTED"),
                Map.entry("selectedEnvironment", "staging"),
                Map.entry("page", 2),
                Map.entry("hasPrevious", true),
                Map.entry("hasNext", true),
                Map.entry("prevPageUrl", "/incidents?project=" + projectId + "&status=DETECTED&environment=staging"),
                Map.entry("nextPageUrl", "/incidents?project=" + projectId + "&status=DETECTED&environment=staging&page=3"),
                Map.entry("activeNav", "incidents"),
                Map.entry("themes", UiThemes.ALL),
                Map.entry("defaultTheme", UiThemes.DEFAULT_THEME_ID),
                Map.entry("allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV)
        ), output);

        String html = output.toString();
        assertThat(html)
                .contains("href=\"/incidents/" + incidentId + "\"")
                .contains("aria-current=\"page\"")
                .contains("POST /api/orders/checkout")
                .contains("CRITICAL")
                .contains("14")
                .contains("staging")
                .contains("Page 2 (more results available)")
                .contains("rel=\"prev\"")
                .contains("rel=\"next\"")
                .contains("&amp;page=3")
                .doesNotContain("<script>x</script>")
                .contains("&lt;script&gt;x&lt;/script&gt;Panic");
    }

    @Test
    void incidentsListRendersEmptyStateWhenNoneFound() {
        UUID userId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );

        StringOutput output = new StringOutput();
        engine.render("pages/incidents.jte", Map.ofEntries(
                Map.entry("user", user),
                Map.entry("incidents", List.of()),
                Map.entry("projects", List.of()),
                Map.entry("statuses", List.of("DETECTED")),
                Map.entry("environments", List.of()),
                Map.entry("selectedProject", ""),
                Map.entry("selectedStatus", ""),
                Map.entry("selectedEnvironment", ""),
                Map.entry("activeNav", "incidents"),
                Map.entry("themes", UiThemes.ALL),
                Map.entry("defaultTheme", UiThemes.DEFAULT_THEME_ID),
                Map.entry("allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV)
        ), output);

        assertThat(output.toString()).contains("No incidents found");
    }

    @Test
    void emptyIncidentsPageBeyondLastResultStillRendersPreviousLink() {
        UUID userId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );

        StringOutput output = new StringOutput();
        engine.render("pages/incidents.jte", Map.ofEntries(
                Map.entry("user", user),
                Map.entry("incidents", List.of()),
                Map.entry("projects", List.of()),
                Map.entry("statuses", List.of("DETECTED")),
                Map.entry("environments", List.of()),
                Map.entry("selectedProject", ""),
                Map.entry("selectedStatus", "DETECTED"),
                Map.entry("selectedEnvironment", ""),
                Map.entry("page", 3),
                Map.entry("hasPrevious", true),
                Map.entry("hasNext", false),
                Map.entry("prevPageUrl", "/incidents?status=DETECTED&page=2"),
                Map.entry("nextPageUrl", ""),
                Map.entry("activeNav", "incidents"),
                Map.entry("themes", UiThemes.ALL),
                Map.entry("defaultTheme", UiThemes.DEFAULT_THEME_ID),
                Map.entry("allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV)
        ), output);

        assertThat(output.toString())
                .contains("No incidents found")
                .contains("rel=\"prev\"")
                .contains("href=\"/incidents?status=DETECTED&amp;page=2\"")
                .contains("Page 3");
    }

    @Test
    void incidentDetailRendersStackTraceContextAndEscapesHtml() {
        UUID userId = UUID.randomUUID();
        UUID incidentId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        SessionPrincipal user = new SessionPrincipal(
                userId, 101L, "alice", "Alice", "alice@acme.com", null, NOW,
                UUID.randomUUID(), NOW, NOW.plus(Duration.ofDays(30)), AuthMethod.COOKIE
        );
        IncidentDetail detail = new IncidentDetail(
                incidentId, projectId, "Orders API", "acme/orders-api", "staging",
                "b".repeat(64), "DETECTED", "HIGH", "4bf92f3577b34da6a3ce929d0e0e4736",
                "panic", "unwrap on None", "thread 'main' panicked <img src=x onerror=alert(1)>",
                "POST", "/api/orders/checkout", "abcdef1234", null, null, null, null,
                "{\"order_id\":\"ord_42\"}", 5L, NOW, null, null, NOW, NOW, "start\n<script>alert(1)</script>", NOW, 1, true, null
        );

        StringOutput output = new StringOutput();
        engine.render("pages/incident-detail.jte", Map.of(
                "user", user,
                "incident", detail,
                "prettyContextJson", "{\n  \"order_id\" : \"ord_42\"\n}",
                "activeNav", "incidents",
                "themes", UiThemes.ALL,
                "defaultTheme", UiThemes.DEFAULT_THEME_ID,
                "allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV
        ), output);

        String html = output.toString();
        assertThat(html)
                .contains("id=\"incident-fingerprint\"")
                .contains("id=\"incident-trace-id\"")
                .contains("id=\"incident-stack-trace\"")
                .contains("4bf92f3577b34da6a3ce929d0e0e4736")
                .contains("abcdef1234")
                .contains("5 events")
                .contains("ord_42")
                .doesNotContain("<img src=x onerror=alert(1)>")
                .contains("&lt;img src=x onerror=alert(1)&gt;")
                .contains("Sanitized request context")
                .contains("2 lines", "&lt;script&gt;alert(1)&lt;/script&gt;", "Triage is disabled")
                .doesNotContain("<script>alert(1)</script>", "IncidentDetectedEvent");
    }
}
