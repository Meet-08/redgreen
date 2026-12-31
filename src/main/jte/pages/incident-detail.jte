@import java.time.ZoneOffset
@import java.time.format.DateTimeFormatter
@import java.util.List
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param IncidentDetail incident
@param String prettyContextJson = "{}"
@param String activeNav = "incidents"
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

!{var tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);}
!{var statusBadge = switch (incident.status()) {
  case "RESOLVED", "PR_OPENED" -> "badge-active";
  case "FAILED" -> "badge-inactive";
  case "DISMISSED" -> "";
  default -> "badge-warn";
};}
!{var sevBadge = switch (incident.severity()) {
  case "CRITICAL", "HIGH" -> "badge-inactive";
  case "MEDIUM" -> "badge-warn";
  default -> "";
};}

@template.layout.base(
  title = incident.errorType() != null && !incident.errorType().isBlank() ? incident.errorType() : "Incident",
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
      <div class="container detail-stack">
        <div>
          <a href="/incidents" class="back-link">&larr; Back to incidents</a>
        </div>

        <div class="detail-header">
          <div class="detail-title-group">
            <h1 class="page-title detail-error-title">${incident.errorType() != null && !incident.errorType().isBlank() ? incident.errorType() : "UnknownError"}</h1>
            @if(incident.errorMessage() != null && !incident.errorMessage().isBlank())
              <p class="page-subtitle detail-error-message">${incident.errorMessage()}</p>
            @endif
          </div>
          <div class="detail-badges">
            <span class="badge ${statusBadge}">
              <span class="badge-dot" aria-hidden="true"></span>
              <span>${incident.status()}</span>
            </span>
            <span class="badge ${sevBadge}">${incident.severity()}</span>
            <span class="code-pill">${incident.occurrenceCount()} event${incident.occurrenceCount() == 1 ? "" : "s"}</span>
          </div>
        </div>

        <section class="card card-padded" aria-labelledby="meta-heading">
          <h2 id="meta-heading" class="section-heading">Details</h2>
          <dl class="meta-grid">
            <div class="meta-item">
              <dt>Project</dt>
              <dd>
                <a href="/incidents?project=${incident.projectId().toString()}" class="inline-link">${incident.projectName()}</a>
                <div class="meta-sub mono">${incident.repoFullName()}</div>
              </dd>
            </div>
            <div class="meta-item">
              <dt>Environment</dt>
              <dd><span class="code-pill">${incident.environment()}</span></dd>
            </div>
            <div class="meta-item">
              <dt>Endpoint</dt>
              <dd class="mono">
                @if(incident.endpoint() != null && !incident.endpoint().isBlank())
                  ${incident.httpMethod() != null ? incident.httpMethod() + " " : ""}${incident.endpoint()}
                @else
                  <span class="muted">&mdash;</span>
                @endif
              </dd>
            </div>
            <div class="meta-item">
              <dt>Commit SHA</dt>
              <dd class="mono">
                @if(incident.latestCommitSha() != null && !incident.latestCommitSha().isBlank())
                  ${incident.latestCommitSha()}
                @else
                  <span class="muted">&mdash;</span>
                @endif
              </dd>
            </div>
            <div class="meta-item">
              <dt>First seen</dt>
              <dd>
                @if(incident.createdAt() != null)
                  <time datetime="${incident.createdAt().toString()}">${tsFmt.format(incident.createdAt())}</time>
                @else
                  <span class="muted">&mdash;</span>
                @endif
              </dd>
            </div>
            <div class="meta-item">
              <dt>Last seen</dt>
              <dd>
                @if(incident.lastOccurredAt() != null)
                  <time datetime="${incident.lastOccurredAt().toString()}">${tsFmt.format(incident.lastOccurredAt())}</time>
                @else
                  <span class="muted">&mdash;</span>
                @endif
              </dd>
            </div>
            <div class="meta-item meta-item-wide">
              <dt>Fingerprint</dt>
              <dd>
                <div class="copy-box">
                  <code id="incident-fingerprint">${incident.fingerprint()}</code>
                  <span class="copy">
                    <button type="button" class="copy-button" command="--copy" commandfor="incident-fingerprint" aria-label="Copy fingerprint">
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
              </dd>
            </div>
            <div class="meta-item meta-item-wide">
              <dt>Trace ID</dt>
              <dd>
                @if(incident.traceId() != null && !incident.traceId().isBlank())
                  <div class="copy-box">
                    <code id="incident-trace-id">${incident.traceId()}</code>
                    <span class="copy">
                      <button type="button" class="copy-button" command="--copy" commandfor="incident-trace-id" aria-label="Copy trace ID">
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
                @else
                  <span class="muted">Not provided</span>
                @endif
              </dd>
            </div>
          </dl>
        </section>

        <section class="card card-padded" aria-labelledby="stack-heading">
          <div class="section-header-row">
            <h2 id="stack-heading" class="section-heading">Stack trace</h2>
            <span class="copy">
              <button type="button" class="copy-button" command="--copy" commandfor="incident-stack-trace" aria-label="Copy stack trace">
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
          <pre class="code-snippet code-block-tall"><code id="incident-stack-trace">${incident.stackTrace()}</code></pre>
        </section>

        <section class="card card-padded" aria-labelledby="context-heading">
          <h2 id="context-heading" class="section-heading">Sanitized request context</h2>
          <p class="section-hint">Authorization, Cookie, password, token, and API key fields are stripped before persistence.</p>
          <pre class="code-snippet code-block-tall"><code>${prettyContextJson}</code></pre>
        </section>

        <section class="card card-padded" aria-labelledby="triage-heading">
          <h2 id="triage-heading" class="section-heading">Triage &amp; remediation</h2>
          @if(incident.llmSummary() != null && !incident.llmSummary().isBlank())
            <p class="triage-text">${incident.llmSummary()}</p>
            @if(incident.llmRootCause() != null && !incident.llmRootCause().isBlank())
              <p class="triage-sub">${incident.llmRootCause()}</p>
            @endif
            @if(incident.suspectedFile() != null && !incident.suspectedFile().isBlank())
              <div class="code-pill">${incident.suspectedFile()}${incident.suspectedLine() != null ? ":" + incident.suspectedLine() : ""}</div>
            @endif
          @else
            <p class="muted triage-empty">Automated log fetch, root-cause triage, approval links, and Red &rarr; Green fix runs will appear here once connected to <code class="mono">IncidentDetectedEvent</code>.</p>
          @endif
        </section>
      </div>
    </main>
  `
)
