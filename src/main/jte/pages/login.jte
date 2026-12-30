@import java.util.List
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param String errorMessage = null
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

@template.layout.base(
  title = "Sign in",
  defaultTheme = defaultTheme,
  allowedThemesCsv = allowedThemesCsv,
  content = @`
    <div class="login-layout">
      <div class="login-panel">
        <div class="auth-topbar">
          <a class="brand" href="/login">
            <span class="brand-mark" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none">
                <circle cx="8" cy="12" r="4" fill="#ef4444"/>
                <circle cx="16" cy="12" r="4" fill="#10b981"/>
              </svg>
            </span>
            <span>RedGreen</span>
          </a>
          @template.components.theme-switcher(themes = themes, defaultTheme = defaultTheme)
        </div>

        <main class="auth-center">
          <section class="auth-card" aria-labelledby="login-heading">
            <div>
              <h1 id="login-heading" class="auth-heading">Sign in to RedGreen</h1>
              <p class="auth-desc">
                Connect your repositories, triage unhandled HTTP 500s, and review automated Red&rarr;Green pull requests.
              </p>
            </div>

            @if(errorMessage != null)
              <div class="alert alert-danger" role="alert">
                <span>${errorMessage}</span>
              </div>
            @endif

            <a href="/api/v1/auth/github/login" class="btn btn-primary btn-block">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                <path d="M12 2C6.48 2 2 6.58 2 12.23c0 4.52 2.87 8.35 6.84 9.7.5.1.68-.22.68-.49 0-.24-.01-.88-.01-1.73-2.78.62-3.37-1.37-3.37-1.37-.45-1.18-1.11-1.49-1.11-1.49-.91-.64.07-.63.07-.63 1 .07 1.53 1.05 1.53 1.05.9 1.56 2.35 1.11 2.92.85.09-.66.35-1.11.63-1.37-2.22-.26-4.56-1.14-4.56-5.06 0-1.12.39-2.03 1.03-2.75-.1-.26-.45-1.3.1-2.72 0 0 .84-.27 2.75 1.05a9.35 9.35 0 0 1 5 0c1.91-1.32 2.75-1.05 2.75-1.05.55 1.42.2 2.46.1 2.72.64.72 1.03 1.63 1.03 2.75 0 3.93-2.34 4.8-4.57 5.05.36.32.68.94.68 1.9 0 1.37-.01 2.47-.01 2.81 0 .27.18.6.69.49A10.22 10.22 0 0 0 22 12.23C22 6.58 17.52 2 12 2Z"/>
              </svg>
              <span>Continue with GitHub</span>
            </a>

            <div class="login-steps" aria-label="How RedGreen works">
              <div class="login-step">
                <span class="login-step-dot is-red" aria-hidden="true"></span>
                <span>Deduplicate HTTP 500s &amp; trace logs</span>
              </div>
              <div class="login-step">
                <span class="login-step-dot is-neutral" aria-hidden="true"></span>
                <span>Verify failing test in isolated sandbox</span>
              </div>
              <div class="login-step">
                <span class="login-step-dot is-green" aria-hidden="true"></span>
                <span>Open a minimal, passing PR for review</span>
              </div>
            </div>

            <p class="auth-footnote">
              GitHub OAuth with PKCE. RedGreen never merges PRs, force-pushes, or edits workflows.
            </p>
          </section>
        </main>
      </div>

      <aside class="login-visual" aria-label="Red to Green remediation illustration">
        <div class="login-visual-inner">
          <img
            class="login-hero-img"
            src="/images/login-hero.jpg"
            alt="Minimal illustration showing a failing incident transforming through a sandbox node into a verified passing pull request"
            fetchpriority="high"
            decoding="async"
          >
          <div class="login-visual-caption">
            <p class="login-visual-title">From production 500 to verified fix.</p>
            <p class="login-visual-sub">Human-approved remediation on a dedicated <span class="mono">redgreen/fix-&lt;run&gt;</span> branch.</p>
          </div>
        </div>
      </aside>
    </div>
  `
)
