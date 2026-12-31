@import java.util.List
@import java.util.Map
@import java.util.UUID
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param List<ProjectSummary> projects
@param Map<UUID, Long> openIncidentCounts = java.util.Map.of()
@param String activeNav = "dashboard"
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

@template.layout.base(
  title = "Projects",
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
        <div class="page-header">
          <h1 class="page-title">Projects</h1>
          <a href="/projects/new" class="btn btn-primary">
            <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
              <path d="M8 3.25v9.5M3.25 8h9.5"/>
            </svg>
            <span>Connect repository</span>
          </a>
        </div>

        <div id="dashboard-banner" class="alert alert-danger" role="alert" hidden style="margin-block-end: 1.25rem;"></div>

        @if(projects.isEmpty())
          <section class="card empty-state" aria-labelledby="empty-title">
            <h2 id="empty-title" class="empty-title">No projects yet</h2>
            <p class="empty-desc">Connect a GitHub repository to generate its API key and OpenObserve stream.</p>
            <a href="/projects/new" class="btn btn-primary">Connect repository</a>
          </section>
        @else
          <div tabindex="0" role="region" aria-label="Connected projects" class="table-wrapper">
            <table class="data-table">
              <thead>
                <tr>
                  <th scope="col">Project</th>
                  <th scope="col">Status</th>
                  <th scope="col">Open</th>
                  <th scope="col">API Key</th>
                  <th scope="col" class="actions-cell">Actions</th>
                </tr>
              </thead>
              <tbody>
                @for(ProjectSummary p : projects)
                  !{var openCount = openIncidentCounts.getOrDefault(p.id(), 0L);}
                  <tr>
                    <th scope="row">
                      <div class="cell-title">${p.name()}</div>
                      <div class="cell-sub">${p.repoFullName()}</div>
                    </th>
                    <td data-label="Status">
                      @if(p.isActive())
                        <span class="badge badge-active">
                          <span class="badge-dot" aria-hidden="true"></span>
                          <span>Active</span>
                        </span>
                      @else
                        <span class="badge badge-inactive">
                          <span class="badge-dot" aria-hidden="true"></span>
                          <span>Inactive</span>
                        </span>
                      @endif
                    </td>
                    <td data-label="Open">
                      <a href="/incidents?project=${p.id().toString()}" class="incident-count-link">
                        @if(openCount > 0)
                          <span class="badge badge-inactive">
                            <span class="badge-dot" aria-hidden="true"></span>
                            <span>${openCount} open</span>
                          </span>
                        @else
                          <span class="muted">0</span>
                        @endif
                      </a>
                    </td>
                    <td data-label="Key">
                      <span class="code-pill" data-prefix-for="${p.id().toString()}">${p.apiKeyPrefix()}&hellip;</span>
                    </td>
                    <td class="actions-cell">
                      <div class="row-actions">
                        <button
                          type="button"
                          class="btn btn-ghost btn-sm"
                          data-setup-id="${p.id().toString()}"
                          data-setup-name="${p.name()}"
                          data-setup-stream="${p.openobserveStream()}"
                          data-setup-prefix="${p.apiKeyPrefix()}"
                        >
                          Setup
                        </button>
                        @if(p.isActive())
                          <button
                            type="button"
                            class="btn btn-secondary btn-sm"
                            data-rotate-id="${p.id().toString()}"
                            data-rotate-name="${p.name()}"
                            data-rotate-stream="${p.openobserveStream()}"
                          >
                            Rotate key
                          </button>
                          <button
                            type="button"
                            class="btn btn-ghost-danger btn-sm"
                            data-deactivate-id="${p.id().toString()}"
                            data-deactivate-name="${p.name()}"
                          >
                            Deactivate
                          </button>
                        @else
                          <button
                            type="button"
                            class="btn btn-danger btn-sm"
                            data-delete-id="${p.id().toString()}"
                            data-delete-name="${p.name()}"
                          >
                            Delete
                          </button>
                        @endif
                      </div>
                    </td>
                  </tr>
                @endfor
              </tbody>
            </table>
          </div>
        @endif
      </div>
    </main>

    <dialog id="setup-dialog" class="rg-dialog" closedby="any" aria-labelledby="setup-dialog-title">
      <div class="rg-dialog-body">
        <h1 id="setup-dialog-title" class="rg-dialog-title">Telemetry setup</h1>
        <p class="rg-dialog-desc">
          <strong id="setup-project-name">Project</strong> uses one key (<code id="setup-key-prefix" class="mono"></code>&hellip;) for both errors and OpenObserve logs.
        </p>

        <div class="field">
          <span class="field-label">OpenObserve stream</span>
          <div class="copy-box">
            <code id="setup-stream-value"></code>
            <span class="copy">
              <button type="button" class="copy-button" command="--copy" commandfor="setup-stream-value" aria-label="Copy stream name">
                <svg class="icon-copy" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round" aria-hidden="true">
                  <rect x="5.5" y="5.5" width="8" height="8" rx="1.5"/>
                  <path d="M10.5 5.5V3.5a1.5 1.5 0 0 0-1.5-1.5h-5.5A1.5 1.5 0 0 0 2 3.5v5.5a1.5 1.5 0 0 0 1.5 1.5h2"/>
                </svg>
                <svg class="icon-check" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M3 8.5l3.2 3.2L13 4.8"/>
                </svg>
                <span>Copy</span>
              </button>
              <span class="tip" role="status"></span>
            </span>
          </div>
        </div>

        <div class="field">
          <span class="field-label">Usage</span>
          <pre class="code-snippet"><code id="setup-snippet"></code></pre>
          <span class="field-hint">OpenObserve auth is injected server-side by the proxy — never put <span class="mono">o2oi_</span> tokens in your app. Lost your key? Use <strong>Rotate key</strong>.</span>
        </div>
      </div>
      <div class="rg-dialog-actions">
        <form method="dialog">
          <button type="submit" value="close" class="btn btn-primary" autofocus>Close</button>
        </form>
      </div>
    </dialog>

    <dialog id="rotate-confirm-dialog" class="rg-dialog" closedby="any" aria-labelledby="rotate-confirm-title">
      <div class="rg-dialog-body">
        <h1 id="rotate-confirm-title" class="rg-dialog-title">Rotate API key?</h1>
        <p class="rg-dialog-desc">
          Rotating <strong id="rotate-project-name">this project</strong> immediately invalidates the old key.
        </p>
      </div>
      <div class="rg-dialog-actions">
        <form method="dialog">
          <button type="submit" value="cancel" class="btn btn-secondary" autofocus>Cancel</button>
        </form>
        <button type="button" id="rotate-confirm-btn" class="btn btn-danger">Rotate key</button>
      </div>
    </dialog>

    <dialog id="deactivate-confirm-dialog" class="rg-dialog" closedby="any" aria-labelledby="deactivate-confirm-title">
      <div class="rg-dialog-body">
        <h1 id="deactivate-confirm-title" class="rg-dialog-title">Deactivate project?</h1>
        <p class="rg-dialog-desc">
          Deactivating <strong id="deactivate-project-name">this project</strong> stops ingestion immediately and enables deletion. Incident history is kept until you delete it.
        </p>
      </div>
      <div class="rg-dialog-actions">
        <form method="dialog">
          <button type="submit" value="cancel" class="btn btn-secondary" autofocus>Cancel</button>
        </form>
        <button type="button" id="deactivate-confirm-btn" class="btn btn-danger">Deactivate</button>
      </div>
    </dialog>

    <dialog id="delete-confirm-dialog" class="rg-dialog" closedby="any" aria-labelledby="delete-confirm-title">
      <div class="rg-dialog-body">
        <h1 id="delete-confirm-title" class="rg-dialog-title">Delete project permanently?</h1>
        <p class="rg-dialog-desc">
          This permanently deletes <strong id="delete-project-name">this project</strong> and all of its incident and fix history. This cannot be undone.
        </p>
      </div>
      <div class="rg-dialog-actions">
        <form method="dialog">
          <button type="submit" value="cancel" class="btn btn-secondary" autofocus>Cancel</button>
        </form>
        <button type="button" id="delete-confirm-btn" class="btn btn-danger">Delete project</button>
      </div>
    </dialog>

    @template.components.key-reveal-dialog(doneHref = "/dashboard", doneLabel = "Done")
  `
)
