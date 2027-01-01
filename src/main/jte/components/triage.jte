@import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail
@import java.time.format.DateTimeFormatter
@import java.time.Instant
@param IncidentDetail incident
@param boolean enabled
@param DateTimeFormatter tsFmt

!{var pending = "DETECTED".equals(incident.status());}
!{var fetched = incident.logsFetchedAt() != null;}
!{var analyzed = incident.llmSummary() != null && !incident.llmSummary().isBlank();}
!{var sent = incident.notifiedAt() != null;}
!{var count = incident.recentLogs() == null ? 0 : incident.recentLogs().lines().count();}
!{var expiry = incident.approvalExpiresAt();}
!{var awaiting = "NOTIFIED".equals(incident.status()) && incident.projectAvailable() && expiry != null && expiry.isAfter(Instant.now());}
!{var refresh = pending && enabled && incident.projectAvailable() || "APPROVED".equals(incident.status()) || "FIXING".equals(incident.status());}
!{var state = switch (incident.status()) {
  case "DETECTED" -> !enabled ? "Triage is disabled on this server."
      : !incident.projectAvailable() ? "Triage paused. The project or GitHub installation is inactive."
      : incident.triageAttempts() == 0 ? "Queued for triage"
      : !fetched ? "Waiting for OpenObserve logs" : !analyzed ? "Waiting for AI analysis" : "Waiting for email delivery";
  case "NOTIFIED" -> awaiting ? "Awaiting approval by email"
      : expiry != null && !expiry.isAfter(Instant.now()) ? "Approval links expired" : "Approval links unavailable";
  case "FAILED" -> sent ? "Remediation failed" : "Triage failed";
  case "APPROVED" -> "Approved";
  case "DISMISSED" -> "Dismissed";
  case "FIXING" -> "Fix in progress";
  case "PR_OPENED" -> "Pull request opened";
  case "RESOLVED" -> "Resolved";
  default -> incident.status();
};}

<section class="card card-padded" id="incident-triage" aria-labelledby="triage-heading"
         data-refresh="${refresh ? "5" : awaiting ? "30" : "0"}">
  <div class="section-header-row">
    <h2 class="section-heading" id="triage-heading">Triage &amp; approval</h2>
    @if(incident.triageAttempts() > 0 && !sent)
      <span class="muted">Attempt ${incident.triageAttempts()}</span>
    @endif
  </div>
  <ol class="triage-steps">
    <li class="complete">Detected</li>
    <li class="${fetched ? "complete" : ""}">Log fetch</li>
    <li class="${analyzed ? "complete" : ""}">AI analysis</li>
    <li class="${sent ? "complete" : ""}">Approval email</li>
  </ol>
  <p class="triage-text" role="status">${state}</p>
  @if(sent)
    <p class="triage-sub">Email sent ${tsFmt.format(incident.notifiedAt())}
      @if(awaiting)
        &middot; Links expire ${tsFmt.format(expiry)}. Use the email to approve or dismiss this incident.
      @endif
    </p>
  @endif
  @if(analyzed)
    <dl class="meta-grid triage-analysis">
      <div class="meta-item">
        <dt>AI summary</dt>
        <dd>${incident.llmSummary()}</dd>
      </div>
      @if(incident.llmRootCause() != null && !incident.llmRootCause().isBlank())
        <div class="meta-item">
          <dt>Likely root cause</dt>
          <dd>${incident.llmRootCause()}</dd>
        </div>
      @endif
      @if(incident.suspectedFile() != null && !incident.suspectedFile().isBlank())
        <div class="meta-item meta-item-wide">
          <dt>Suspected location</dt>
          <dd class="mono">${incident.suspectedFile()}${incident.suspectedLine() != null ? ":" + incident.suspectedLine() : ""}</dd>
        </div>
      @endif
    </dl>
  @endif
  @if(fetched)
    <div class="triage-logs">
      @if(count > 0)
        <details>
          <summary>Recent logs &middot; ${count} line${count == 1 ? "" : "s"}</summary>
          <div class="section-header-row">
            <span class="meta-sub">Fetched ${tsFmt.format(incident.logsFetchedAt())}</span>
            <span class="copy">
              <button type="button" class="copy-button" command="--copy" commandfor="recent-logs">Copy logs</button>
              <span class="tip" role="status"></span>
            </span>
          </div>
          <pre class="code-snippet code-block-tall"><code id="recent-logs">${incident.recentLogs()}</code></pre>
        </details>
      @else
        No matching logs found at ${tsFmt.format(incident.logsFetchedAt())}.
      @endif
    </div>
  @endif
</section>
