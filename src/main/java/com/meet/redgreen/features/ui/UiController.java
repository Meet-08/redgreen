package com.meet.redgreen.features.ui;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.features.auth.AuthDtos.InstallationSummary;
import com.meet.redgreen.features.auth.AuthService;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import com.meet.redgreen.features.projects.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.UUID;

@Controller
@RequiredArgsConstructor
public class UiController {

    private final AppProperties properties;
    private final ProjectService projectService;
    private final GitHubInstallationRepository installationRepository;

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

        addThemeAttributes(model);
        model.addAttribute("user", principal);
        model.addAttribute("projects", projects);
        model.addAttribute("activeNav", "dashboard");
        return "pages/dashboard";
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
