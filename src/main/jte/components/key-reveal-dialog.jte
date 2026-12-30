@param String doneHref = "/dashboard"
@param String doneLabel = "Done"

<dialog id="key-reveal-dialog" class="rg-dialog" closedby="none" aria-labelledby="key-reveal-title">
  <div class="rg-dialog-body">
    <h1 id="key-reveal-title" class="rg-dialog-title">Save your API key</h1>
    <p id="key-reveal-subtitle" class="rg-dialog-desc">
      Shown once. Use this key for both errors and OpenObserve log ingestion.
    </p>

    <div class="field">
      <span class="field-label">API key</span>
      <div class="copy-box">
        <code id="revealed-api-key"></code>
        <span class="copy">
          <button type="button" class="copy-button" command="--copy" commandfor="revealed-api-key" aria-label="Copy API key">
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

    <div class="field" id="revealed-stream-row" hidden>
      <span class="field-label">OpenObserve stream</span>
      <div class="copy-box">
        <code id="revealed-stream"></code>
        <span class="copy">
          <button type="button" class="copy-button" command="--copy" commandfor="revealed-stream" aria-label="Copy stream name">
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
      <span class="field-label">Quick setup</span>
      <pre class="code-snippet"><code id="revealed-curl-snippet"></code></pre>
      <span class="field-hint">No separate OpenObserve credentials needed — the proxy injects them for your stream.</span>
    </div>
  </div>
  <div class="rg-dialog-actions">
    <a class="btn btn-primary" href="${doneHref}">${doneLabel}</a>
  </div>
</dialog>
