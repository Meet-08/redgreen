@import java.time.ZoneOffset
@import java.time.format.DateTimeFormatter
@import java.util.List
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.incidents.IncidentDtos.IncidentSummary
@import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param List<IncidentSummary> incidents
@param List<ProjectSummary> projects
@param List<String> statuses
@param List<String> environments
@param String selectedProject = ""
@param String selectedStatus = ""
@param String selectedEnvironment = ""
@param int page = 1
@param boolean hasPrevious = false
@param boolean hasNext = false
@param String prevPageUrl = ""
@param String nextPageUrl = ""
@param String activeNav = "incidents"
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

!{var tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);}
!{var hasFilters = !selectedProject.isEmpty() || !selectedStatus.isEmpty() || !selectedEnvironment.isEmpty();}

@template.layout.base(
  title = "Incidents",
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
          <div>
            <h1 class="page-title">Incidents</h1>
            <p class="page-subtitle">Deduplicated runtime errors reported via <code class="mono">POST /api/v1/errors</code>.</p>
          </div>
          <a href="/dashboard" class="btn btn-secondary btn-sm">Back to projects</a>
        </div>

        <form method="get" action="/incidents" class="card filter-bar" role="search" aria-label="Filter incidents">
          <div class="filter-field">
            <label for="filter-project" class="filter-label">Project</label>
            <select id="filter-project" name="project" class="select filter-select">
              <option value="">All projects</option>
              @for(ProjectSummary p : projects)
                <option value="${p.id().toString()}" selected="${selectedProject.equals(p.id().toString())}">${p.name()}</option>
              @endfor
            </select>
          </div>

          <div class="filter-field">
            <label for="filter-status" class="filter-label">Status</label>
            <select id="filter-status" name="status" class="select filter-select">
              <option value="">All statuses</option>
              @for(String s : statuses)
                <option value="${s}" selected="${selectedStatus.equals(s)}">${s}</option>
              @endfor
            </select>
          </div>

          <div class="filter-field">
            <label for="filter-env" class="filter-label">Environment</label>
            <select id="filter-env" name="environment" class="select filter-select">
              <option value="">All environments</option>
              @for(String env : environments)
                <option value="${env}" selected="${selectedEnvironment.equals(env)}">${env}</option>
              @endfor
            </select>
          </div>

          <div class="filter-actions">
            <button type="submit" class="btn btn-primary btn-sm">Apply</button>
            @if(hasFilters)
              <a href="/incidents" class="btn btn-ghost btn-sm">Clear</a>
            @endif
          </div>
        </form>

        @if(incidents.isEmpty())
          <section class="card empty-state" aria-labelledby="empty-incidents-title">
            <h2 id="empty-incidents-title" class="empty-title">No incidents found</h2>
            @if(hasFilters)
              <p class="empty-desc">No incidents match the selected filters.</p>
              <a href="/incidents" class="btn btn-secondary">Clear filters</a>
            @else
              <p class="empty-desc">Send an unhandled error to <code class="mono">POST /api/v1/errors</code> with a project API key to see it deduplicated here.</p>
              <a href="/dashboard" class="btn btn-primary">View projects</a>
            @endif
          </section>
        @else
          <div tabindex="0" role="region" aria-labelledby="incidents-table-caption" class="table-wrapper">
            <table class="data-table incidents-table">
              <caption id="incidents-table-caption">
                Showing ${incidents.size()} incident${incidents.size() == 1 ? "" : "s"} on page ${page} (newest activity first)${hasNext ? " — more available" : ""}
              </caption>
              <thead>
                <tr>
                  <th scope="col">Error</th>
                  <th scope="col">Project</th>
                  <th scope="col">Env</th>
                  <th scope="col">Status</th>
                  <th scope="col">Severity</th>
                  <th scope="col" class="num-col">Events</th>
                  <th scope="col">Last seen</th>
                </tr>
              </thead>
              <tbody>
                @for(IncidentSummary inc : incidents)
                  !{var statusBadge = switch (inc.status()) {
                    case "RESOLVED", "PR_OPENED" -> "badge-active";
                    case "FAILED" -> "badge-inactive";
                    case "DISMISSED" -> "";
                    default -> "badge-warn";
                  };}
                  !{var sevBadge = switch (inc.severity()) {
                    case "CRITICAL", "HIGH" -> "badge-inactive";
                    case "MEDIUM" -> "badge-warn";
                    default -> "";
                  };}
                  <tr>
                    <th scope="row">
                      <a href="/incidents/${inc.id().toString()}" class="incident-link">
                        <div class="cell-title incident-error-type">${inc.errorType() != null && !inc.errorType().isBlank() ? inc.errorType() : "UnknownError"}</div>
                        @if(inc.endpoint() != null && !inc.endpoint().isBlank())
                          <div class="cell-sub incident-endpoint">${inc.httpMethod() != null ? inc.httpMethod() + " " : ""}${inc.endpoint()}</div>
                        @else
                          <div class="cell-sub">${inc.fingerprint().substring(0, 12)}&hellip;</div>
                        @endif
                      </a>
                    </th>
                    <td data-label="Project">
                      <div class="incident-project-name">${inc.projectName()}</div>
                    </td>
                    <td data-label="Env">
                      <span class="code-pill">${inc.environment()}</span>
                    </td>
                    <td data-label="Status">
                      <span class="badge ${statusBadge}">
                        <span class="badge-dot" aria-hidden="true"></span>
                        <span>${inc.status()}</span>
                      </span>
                    </td>
                    <td data-label="Severity">
                      <span class="badge ${sevBadge}">${inc.severity()}</span>
                    </td>
                    <td data-label="Events" class="num-col">
                      <span class="occurrence-count">${inc.occurrenceCount()}</span>
                    </td>
                    <td data-label="Last seen">
                      @if(inc.lastOccurredAt() != null)
                        <time datetime="${inc.lastOccurredAt().toString()}" class="timestamp">${tsFmt.format(inc.lastOccurredAt())}</time>
                      @else
                        <span class="muted">&mdash;</span>
                      @endif
                    </td>
                  </tr>
                @endfor
              </tbody>
            </table>
          </div>

          @if(hasPrevious || hasNext)
            <nav class="pagination-bar" aria-label="Incidents pagination">
              @if(hasPrevious)
                <a href="${prevPageUrl}" class="btn btn-secondary btn-sm" rel="prev">&larr; Previous</a>
              @else
                <span class="btn btn-secondary btn-sm is-disabled" aria-disabled="true">&larr; Previous</span>
              @endif
              <span class="pagination-status muted">Page ${page}${hasNext ? " (more results available)" : ""}</span>
              @if(hasNext)
                <a href="${nextPageUrl}" class="btn btn-secondary btn-sm" rel="next">Next &rarr;</a>
              @else
                <span class="btn btn-secondary btn-sm is-disabled" aria-disabled="true">Next &rarr;</span>
              @endif
            </nav>
          @endif
        @endif
      </div>
    </main>
  `
)
