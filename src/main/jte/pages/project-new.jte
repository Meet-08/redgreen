@import java.util.List
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.ui.UiController.InstallationOption
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param List<InstallationOption> installations
@param String selectedInstallationUuid = ""
@param String installAppUrl = null
@param String activeNav = "connect"
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

@template.layout.base(
  title = "Connect repository",
  defaultTheme = defaultTheme,
  allowedThemesCsv = allowedThemesCsv,
  content = @`
    @template.components.header(
      user = user,
      activeNav = activeNav,
      themes = themes,
      defaultTheme = defaultTheme
    )

    <main class="page-main">
      <div class="container">
        <div class="form-card">
          <div class="page-header">
            <h1 class="page-title">Connect repository</h1>
            <a href="/dashboard" class="btn btn-secondary btn-sm">Back</a>
          </div>

          <div id="connect-banner" class="alert alert-danger" role="alert" hidden style="margin-block-end: 1.25rem;"></div>

          @if(installations.isEmpty())
            <section class="card empty-state">
              <h2 class="empty-title">No GitHub App installations found</h2>
              <p class="empty-desc">
                Install the RedGreen GitHub App on your personal account or organization, then return here to connect a repository.
              </p>
              <div class="empty-actions">
                @if(installAppUrl != null)
                  <a href="${installAppUrl}" class="btn btn-primary" target="_blank" rel="noopener noreferrer">
                    Install GitHub App
                  </a>
                @endif
                <a href="/api/v1/auth/github/login" class="btn ${installAppUrl != null ? "btn-secondary" : "btn-primary"}">
                  Refresh GitHub access
                </a>
              </div>
            </section>
          @else
            <form id="connect-project-form" class="card card-padded form-stack" novalidate>
              <div class="field">
                <div class="field-header-row">
                  <label class="field-label" for="installation-id">GitHub installation</label>
                  @if(installAppUrl != null)
                    <a href="${installAppUrl}" class="inline-link" target="_blank" rel="noopener noreferrer">
                      + Add account or org
                    </a>
                  @endif
                </div>
                <span id="installation-hint" class="field-hint">Choose the account or organization where the repository lives.</span>
                <select
                  id="installation-id"
                  name="installationId"
                  class="select"
                  required
                  aria-describedby="installation-hint"
                  data-error="installation-error"
                >
                  <option value="">Select an installation&hellip;</option>
                  @for(InstallationOption inst : installations)
                    <option
                      value="${inst.id().toString()}"
                      data-manage-url="${inst.manageUrl()}"
                      selected="${inst.id().toString().equals(selectedInstallationUuid)}"
                      disabled="${"SUSPENDED".equals(inst.status())}"
                    >
                      ${inst.accountLogin()} (${inst.accountType().toLowerCase()})${"SUSPENDED".equals(inst.status()) ? " — suspended" : ""}
                    </option>
                  @endfor
                </select>
                <div id="installation-error" class="error-msg">Please select an active GitHub App installation.</div>
              </div>

              <div class="repo-picker">
                <div class="field">
                  <div class="field-header-row">
                    <label class="field-label" for="repo-search">Repository</label>
                    <div id="repo-manage-actions" class="repo-manage-actions" hidden>
                      <a id="manage-repos-link" href="#" class="inline-link" target="_blank" rel="noopener noreferrer">
                        Manage repositories on GitHub
                      </a>
                      <button type="button" id="refresh-repos-btn" class="btn btn-ghost btn-sm">Refresh</button>
                    </div>
                  </div>
                  <span id="repo-status" class="field-hint">Select a GitHub App installation to list accessible repositories.</span>
                  <input
                    id="repo-search"
                    type="search"
                    class="input"
                    placeholder="Filter repositories…"
                    autocomplete="off"
                    aria-label="Filter repositories"
                  >
                </div>
                <div id="repo-list" class="repo-list" role="radiogroup" aria-label="Repositories"></div>
              </div>

              <div class="form-row-2">
                <div class="field">
                  <label class="field-label" for="project-name">Project name</label>
                  <input
                    id="project-name"
                    name="name"
                    type="text"
                    class="input"
                    maxlength="120"
                    placeholder="Defaults to repo name"
                  >
                </div>

                <div class="field">
                  <label class="field-label" for="alert-email">Alert email</label>
                  <input
                    id="alert-email"
                    name="alertEmail"
                    type="email"
                    class="input"
                    required
                    maxlength="255"
                    autocomplete="email"
                    placeholder="oncall@example.com"
                    value="${user.email() != null ? user.email() : ""}"
                    data-error="alert-email-error"
                  >
                  <div id="alert-email-error" class="error-msg">Enter a valid email address.</div>
                </div>
              </div>

              <details class="optional-details">
                <summary>Advanced</summary>
                <div class="field" style="margin-block-start: 0.75rem;">
                  <label class="field-label" for="project-slug">Custom slug</label>
                  <span id="project-slug-hint" class="field-hint">Lowercase letters, numbers, and hyphens (auto-generated if blank).</span>
                  <input
                    id="project-slug"
                    name="slug"
                    type="text"
                    class="input mono"
                    maxlength="80"
                    pattern="^[a-z0-9]+(?:-[a-z0-9]+)*$"
                    placeholder="orders-api"
                    aria-describedby="project-slug-hint"
                    data-error="project-slug-error"
                  >
                  <div id="project-slug-error" class="error-msg">Use lowercase letters, numbers, and single hyphens only.</div>
                </div>
              </details>

              <div class="form-actions">
                <a href="/dashboard" class="btn btn-secondary">Cancel</a>
                <button type="submit" id="connect-submit-btn" class="btn btn-primary" disabled>
                  Connect repository
                </button>
              </div>
            </form>
          @endif
        </div>
      </div>
    </main>

    @template.components.key-reveal-dialog(doneHref = "/dashboard", doneLabel = "Go to dashboard")
  `
)
