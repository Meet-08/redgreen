@import com.meet.redgreen.features.incidents.IncidentJdbcRepository.RunView
@import com.meet.redgreen.features.incidents.IncidentDtos.IncidentDetail
@import java.time.format.DateTimeFormatter
@import java.util.List
@param IncidentDetail incident
@param List<RunView> runs
@param DateTimeFormatter tsFmt

!{var queued = "APPROVED".equals(incident.status());}
!{var run = runs.isEmpty() || queued ? null : runs.getFirst();}
!{var steps = List.of("Sandbox", "Baseline", "Red test", "Green patch", "Full suite", "Pull request");}
<div id="incident-fix" aria-live="polite" aria-atomic="false">
  @if(run != null || queued || "FIXING".equals(incident.status()))
    <section class="card card-padded fix-panel" aria-labelledby="fix-heading">
      <div class="section-header-row">
        <h2 class="section-heading" id="fix-heading">Automated fix</h2>
        @if(run != null && run.pullUrl() != null)
          <a class="btn btn-primary btn-sm" href="${run.pullUrl()}" target="_blank" rel="noopener noreferrer">Review PR #${run.pull()} &nearr;</a>
        @elseif(run != null)
          <span class="badge ${run.failed() ? "badge-inactive" : run.opened() ? "badge-active" : "badge-warn"}">
            <span class="badge-dot" aria-hidden="true"></span>
            ${run.failed() ? "TIMED_OUT".equals(run.status()) ? "Timed out" : "Failed" : run.opened() ? "PR opened" : "In progress"}
          </span>
        @else
          <span class="badge badge-warn">Waiting for worker</span>
        @endif
      </div>
      !{int current = run == null ? -1 : run.opened() ? steps.size() : run.phase() == null ? -1 : run.phase().step;}
      <ol class="triage-steps fix-steps" aria-label="Fix progress">
        @for(int i = 0; i < steps.size(); i++)
          !{var state = i < current ? "complete" : i != current ? "" : run.failed() ? "stopped" : "current";}
          <li class="${state}">
            <span class="fix-icon" aria-hidden="true">${i < current ? "✓" : "stopped".equals(state) ? "!" : String.valueOf(i + 1)}</span>
            ${steps.get(i)}
            @if(i == current)
              <span class="fix-state">${run.failed() ? "Stopped" : "Running"}</span>
            @endif
          </li>
        @endfor
      </ol>
      @if(run == null)
        <p class="triage-text">${incident.projectAvailable() ? "Approval received. Waiting for the worker to start." : "The project or its GitHub installation is inactive."}</p>
      @else
        <p class="triage-text">
          @if(run.opened())
            Regression test and full suite passed. The pull request is ready for review.
          @elseif(run.phase() != null)
            ${run.failed() ? "Stopped at “" + run.phase().label + "”" : run.phase().label}
            @if(run.attempt() != null)
              <span class="code-pill">Attempt ${run.attempt()} of 3</span>
            @endif
          @else
            ${run.status().replace('_', ' ')}
          @endif
        </p>
        @if(run.failed())
          <p class="triage-sub">${current == 5 ? "Check GitHub for a branch or pull request before retrying." : "Review the worker logs using the run ID below. Another run requires fresh approval."}</p>
        @endif
        <p class="triage-sub">Run #${run.number()}
          @if(run.started() != null)
            &middot; Started ${tsFmt.format(run.started())}
          @endif
          @if(run.completed() != null)
            &middot; Finished ${tsFmt.format(run.completed())}
          @endif
        </p>
        <dl class="meta-grid triage-analysis">
          @if(run.baseline() != null)
            <div class="meta-item"><dt>Baseline</dt><dd>${run.baseline() == 0 ? "Passed" : "Failed before changes (exit " + run.baseline() + ")"}</dd></div>
          @endif
          @if(run.test() != null)
            <div class="meta-item"><dt>Frozen regression test</dt><dd class="mono">${run.test()}</dd></div>
          @endif
          @if(run.source() != null)
            <div class="meta-item"><dt>Patched source</dt><dd class="mono">${run.source()}</dd></div>
          @endif
          <div class="meta-item"><dt>Base commit</dt><dd class="mono">${run.commit()}</dd></div>
          @if(run.branch() != null)
            <div class="meta-item"><dt>Fix branch</dt><dd class="mono">${run.branch()}</dd></div>
          @endif
          <div class="meta-item"><dt>Run ID</dt><dd class="mono">${run.id().toString()}</dd></div>
        </dl>
      @endif
      @if(runs.size() > (queued ? 0 : 1))
        <details class="triage-logs">
          <summary>Previous runs</summary>
          @for(RunView previous : runs)
            @if(previous != run)
              <p class="triage-sub">Run #${previous.number()} &middot; ${previous.status().replace('_', ' ')} &middot; ${previous.id().toString()}
                @if(previous.pullUrl() != null)
                  <a class="inline-link" href="${previous.pullUrl()}" rel="noreferrer">PR #${previous.pull()}</a>
                @endif
              </p>
            @endif
          @endfor
        </details>
      @endif
    </section>
  @endif
</div>
