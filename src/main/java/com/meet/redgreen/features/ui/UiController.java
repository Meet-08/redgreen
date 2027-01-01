package com.meet.redgreen.features.ui;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.AuthDtos.InstallationSummary;
import com.meet.redgreen.features.auth.AuthService;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail;
import com.meet.redgreen.features.incidents.IncidentDtos.IncidentPage;
import com.meet.redgreen.features.incidents.IncidentJdbcRepository;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.projects.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Controller
@RequiredArgsConstructor
public class UiController {

    private static final List<String> INCIDENT_STATUSES = List.of(
            "DETECTED", "NOTIFIED", "APPROVED", "FIXING",
            "PR_OPENED", "RESOLVED", "DISMISSED", "FAILED"
    );

    private final AppProperties properties;
    private final ProjectService projectService;
    private final GitHubInstallationRepository installationRepository;
    private final IncidentJdbcRepository incidentJdbcRepository;
    private final ObjectMapper objectMapper;

    @Value("${app.triage.enabled:false}")
    private boolean triageEnabled;

    @GetMapping("/")
    public String root() {
        return "redirect:/dashboard";
    }

    @GetMapping("/favicon.ico")
    public String favicon() {
        return "redirect:/favicon.svg";
    }

    @GetMapping("/login")
    public String login(
            @RequestParam(name = "error", required = false) String errorCode,
            Model model
    ) {
        addThemeAttributes(model);
        model.addAttribute("errorMessage", mapOAuthError(errorCode));
        return "pages/login";
    }

    @GetMapping("/setup/pending")
    public String setupPending(Model model) {
        addThemeAttributes(model);
        return "pages/setup-pending";
    }

    @GetMapping("/dashboard")
    public String dashboard(@AuthenticationPrincipal SessionPrincipal principal, Model model) {
        List<ProjectSummary> projects = projectService.listProjects(principal);
        Map<UUID, Long> openIncidentCounts = incidentJdbcRepository.countOpenByProjectForOwner(principal.userId());

        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("projects", projects);
        model.addAttribute("openIncidentCounts", openIncidentCounts);
        model.addAttribute("activeNav", "dashboard");
        return "pages/dashboard";
    }

    @GetMapping("/fix-runs")
    public String fixRuns(@AuthenticationPrincipal SessionPrincipal principal,
                          @RequestParam(defaultValue = "all") String filter,
                          @RequestParam(defaultValue = "1") String page, Model model) {
        int number = parsePageNumber(page);
        int size = 25;
        String selected = List.of("active", "failed", "pulls").contains(filter) ? filter : "all";
        var rows = incidentJdbcRepository.runPage(principal.userId(), selected, number, size);
        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("filter", selected);
        model.addAttribute("page", number);
        model.addAttribute("hasNext", rows.size() > size);
        model.addAttribute("runs", rows.stream().limit(size).toList());
        return "pages/fix-runs";
    }

    @GetMapping("/incidents")
    public String incidents(
            @AuthenticationPrincipal SessionPrincipal principal,
            @RequestParam(name = "project", required = false) String projectParam,
            @RequestParam(name = "status", required = false) String statusParam,
            @RequestParam(name = "environment", required = false) String envParam,
            @RequestParam(name = "page", required = false) String pageParam,
            Model model
    ) {
        UUID projectId = parseOptionalUuid(projectParam);
        String status = normalizeOptionalStatus(statusParam);
        String environment = normalizeOptionalEnvironment(envParam);
        int page = parsePageNumber(pageParam);

        var projects = incidentJdbcRepository.findProjectsForOwner(principal.userId());
        List<String> environments = incidentJdbcRepository.findDistinctEnvironmentsForOwner(principal.userId());
        IncidentPage incidentPage = incidentJdbcRepository.findByOwner(
                principal.userId(), projectId, status, environment, page, IncidentJdbcRepository.DEFAULT_PAGE_SIZE
        );

        String selectedProject = projectId == null ? "" : projectId.toString();
        String selectedStatus = status == null ? "" : status;
        String selectedEnvironment = environment == null ? "" : environment;

        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("incidents", incidentPage.items());
        model.addAttribute("projects", projects);
        model.addAttribute("statuses", INCIDENT_STATUSES);
        model.addAttribute("environments", environments);
        model.addAttribute("selectedProject", selectedProject);
        model.addAttribute("selectedStatus", selectedStatus);
        model.addAttribute("selectedEnvironment", selectedEnvironment);
        model.addAttribute("page", incidentPage.page());
        model.addAttribute("hasPrevious", incidentPage.hasPrevious());
        model.addAttribute("hasNext", incidentPage.hasNext());
        model.addAttribute("prevPageUrl", incidentPage.hasPrevious()
                ? buildIncidentsPageUrl(selectedProject, selectedStatus, selectedEnvironment, incidentPage.page() - 1)
                : "");
        model.addAttribute("nextPageUrl", incidentPage.hasNext()
                ? buildIncidentsPageUrl(selectedProject, selectedStatus, selectedEnvironment, incidentPage.page() + 1)
                : "");
        model.addAttribute("activeNav", "incidents");
        return "pages/incidents";
    }

    @GetMapping("/incidents/{id}")
    public String incidentDetail(
            @AuthenticationPrincipal SessionPrincipal principal,
            @PathVariable("id") String rawId,
            Model model
    ) {
        UUID incidentId = parseOptionalUuid(rawId);
        if (incidentId == null) {
            throw new AppException.NotFound("Incident");
        }
        IncidentDetail incident = incidentJdbcRepository
                .findDetailByIdAndOwner(incidentId, principal.userId())
                .orElseThrow(() -> new AppException.NotFound("Incident"));

        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("incident", incident);
        model.addAttribute("runs", incidentJdbcRepository.runsForOwner(incidentId, principal.userId()));
        model.addAttribute("triageEnabled", triageEnabled);
        model.addAttribute("prettyContextJson", prettyPrintJson(incident.requestContextJson()));
        model.addAttribute("activeNav", "incidents");
        return "pages/incident-detail";
    }

    @GetMapping("/projects/new")
    public String newProject(
            @AuthenticationPrincipal SessionPrincipal principal,
            @RequestParam(name = "installation_id", required = false) String pendingInstallIdParam,
            Model model
    ) {
        String githubBase = properties.github().oauthBaseUrl();
        List<InstallationOption> installations = installationRepository
                .findLinkedByUserId(principal.userId()).stream()
                .map(inst -> new InstallationOption(
                        inst.id(),
                        inst.installationId(),
                        inst.accountLogin(),
                        inst.accountType(),
                        inst.status(),
                        buildManageUrl(githubBase, inst)
                ))
                .toList();
        Long pendingInstallId = AuthService.parsePendingInstallId(pendingInstallIdParam);
        String selectedInstallationUuid = "";
        if (pendingInstallId != null) {
            selectedInstallationUuid = installations.stream()
                    .filter(i -> i.installationId() == pendingInstallId)
                    .map(i -> i.id().toString())
                    .findFirst()
                    .orElse("");
        }
        String appSlug = properties.github().appSlug();
        String installAppUrl = appSlug == null
                ? null
                : UriComponentsBuilder.fromUriString(githubBase)
                .pathSegment("apps", appSlug, "installations", "new")
                .toUriString();

        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("installations", installations);
        model.addAttribute("selectedInstallationUuid", selectedInstallationUuid);
        model.addAttribute("installAppUrl", installAppUrl);
        model.addAttribute("activeNav", "connect");
        return "pages/project-new";
    }

    private static String buildManageUrl(String githubBase, InstallationSummary inst) {
        if ("ORGANIZATION".equals(inst.accountType())) {
            return UriComponentsBuilder.fromUriString(githubBase)
                    .pathSegment("organizations", inst.accountLogin(), "settings", "installations",
                            String.valueOf(inst.installationId()))
                    .toUriString();
        }
        return UriComponentsBuilder.fromUriString(githubBase)
                .pathSegment("settings", "installations", String.valueOf(inst.installationId()))
                .toUriString();
    }

    public record InstallationOption(
            UUID id,
            long installationId,
            String accountLogin,
            String accountType,
            String status,
            String manageUrl
    ) {
    }

    private String prettyPrintJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return "{}";
        }
        try {
            Object parsed = objectMapper.readValue(rawJson, Object.class);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(parsed);
        } catch (Exception e) {
            return rawJson;
        }
    }

    private static UUID parseOptionalUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String normalizeOptionalStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return INCIDENT_STATUSES.contains(upper) ? upper : null;
    }

    private static int parsePageNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static String buildIncidentsPageUrl(String project, String status, String environment, int page) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/incidents");
        if (!project.isEmpty()) {
            builder.queryParam("project", project);
        }
        if (!status.isEmpty()) {
            builder.queryParam("status", status);
        }
        if (!environment.isEmpty()) {
            builder.queryParam("environment", environment);
        }
        if (page > 1) {
            builder.queryParam("page", page);
        }
        return builder.build().encode().toUriString();
    }

    private static String normalizeOptionalEnvironment(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static void addThemeAttributes(Model model) {
        model.addAttribute("themes", UiThemes.ALL);
        model.addAttribute("defaultTheme", UiThemes.DEFAULT_THEME_ID);
        model.addAttribute("allowedThemesCsv", UiThemes.ALLOWED_IDS_CSV);
    }

    private static String mapOAuthError(String errorCode) {
        if (errorCode == null || errorCode.isBlank()) {
            return null;
        }
        return switch (errorCode) {
            case "oauth_denied" -> "GitHub sign-in was cancelled. Try again whenever you're ready.";
            case "oauth_state" -> "Your sign-in session expired or could not be verified. Please try again.";
            case "oauth_failed" -> "We couldn't complete GitHub sign-in. Please try again.";
            default -> "Sign-in could not be completed. Please try again.";
        };
    }
}
