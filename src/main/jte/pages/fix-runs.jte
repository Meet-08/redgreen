@import java.util.List
@import java.time.format.DateTimeFormatter
@import java.time.ZoneOffset
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.incidents.IncidentJdbcRepository.RunView
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param List<RunView> runs
@param List<ThemeOption> themes
@param String filter = "all"
@param int page = 1
@param boolean hasNext = false
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"
!{var fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);}
!{var live = runs.stream().anyMatch(r -> !r.failed() && !r.opened());}

@template.layout.base(
  title = "Fix runs",
  defaultTheme = defaultTheme,
  allowedThemesCsv = allowedThemesCsv,
  content = @`
    @template.components.header(user = user, activeNav = "runs", themes = themes, defaultTheme = defaultTheme)
    <main class="page-main">
      <div class="container">
        <div class="page-header">
          <h1 class="page-title">Fix runs</h1>
          <nav class="run-filters" aria-label="Filter fix runs">
            @for(String key : List.of("all", "active", "failed", "pulls"))
              <a href="/fix-runs?filter=${key}" class="btn btn-sm ${filter.equals(key) ? "btn-primary" : "btn-secondary"}"
                 aria-current="${filter.equals(key) ? "page" : null}">${switch(key) {case "active" -> "In progress"; case "failed" -> "Failed"; case "pulls" -> "PR opened"; default -> "All";}}</a>
            @endfor
          </nav>
        </div>
        <div id="run-list" data-refresh="${live || "active".equals(filter) ? "10" : "0"}">
          @if(runs.isEmpty())
            <section class="card empty-state">
              <h2 class="empty-title">${"all".equals(filter) && page == 1 ? "No fix runs yet" : "No matching runs"}</h2>
              <p class="empty-desc">Runs appear here when a worker picks up an approved incident.</p>
              <a class="btn btn-secondary" href="/incidents">View incidents</a>
            </section>
          @else
            <div tabindex="0" role="region" aria-label="Fix runs" class="table-wrapper">
              <table class="data-table">
                <caption>Most recent runs first${live ? " · Updates every 10 seconds" : ""}</caption>
                <thead><tr>
                  <th scope="col">Repository</th>
                  <th scope="col">Status</th>
                  <th scope="col">Stage</th>
                  <th scope="col">Started</th>
                  <th scope="col">Review</th>
                </tr></thead>
                <tbody>
                  @for(RunView run : runs)
                    <tr>
                      <th scope="row">
                        <a class="incident-link" href="/incidents/${run.incident().toString()}#incident-fix">
                          <div class="cell-title">${run.repo()}</div>
                          <div class="cell-sub mono">#${run.number()} &middot; ${run.id().toString().substring(0, 8)}</div>
                        </a>
                      </th>
                      <td data-label="Status">
                        <span class="badge ${run.opened() ? "badge-active" : run.failed() ? "badge-inactive" : "badge-warn"}">
                          <span class="badge-dot" aria-hidden="true"></span>
                          ${run.opened() ? "PR opened" : "TIMED_OUT".equals(run.status()) ? "Timed out" : run.failed() ? "Failed" : "In progress"}
                        </span>
                      </td>
                      <td data-label="Stage">${run.opened() ? "Verified" : run.phase() == null ? run.status().replace('_', ' ') : run.phase().label}
                        @if(run.attempt() != null)
                          <div class="cell-sub">Attempt ${run.attempt()} of 3</div>
                        @endif
                      </td>
                      <td data-label="Started" class="timestamp">${run.started() == null ? "—" : fmt.format(run.started())}</td>
                      <td data-label="Review">
                        @if(run.pullUrl() != null)
                          <a class="inline-link" href="${run.pullUrl()}" target="_blank" rel="noopener noreferrer">PR #${run.pull()} &nearr;</a>
                        @else
                          <a class="inline-link" href="/incidents/${run.incident().toString()}#incident-fix">Details</a>
                        @endif
                      </td>
                    </tr>
                  @endfor
                </tbody>
              </table>
            </div>
          @endif
          @if(page > 1 || hasNext)
            <nav class="pagination-bar" aria-label="Run pages">
              @if(page > 1)
                <a class="btn btn-secondary btn-sm" rel="prev" href="/fix-runs?filter=${filter}&amp;page=${page - 1}">&larr; Previous</a>
              @endif
              <span class="pagination-status">Page ${page}</span>
              @if(hasNext)
                <a class="btn btn-secondary btn-sm" rel="next" href="/fix-runs?filter=${filter}&amp;page=${page + 1}">Next &rarr;</a>
              @endif
            </nav>
          @endif
        </div>
      </div>
    </main>
  `
)
