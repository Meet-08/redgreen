@import java.util.List
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param List<ThemeOption> themes
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"

@template.layout.base(
  title = "Approval pending",
  defaultTheme = defaultTheme,
  allowedThemesCsv = allowedThemesCsv,
  content = @`
    <div class="auth-shell">
      <div class="auth-topbar">
        <a class="brand" href="/dashboard">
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
        <section class="auth-card" aria-labelledby="pending-heading">
          <div>
            <span class="badge badge-warn">Waiting for admin</span>
            <h1 id="pending-heading" class="auth-heading" style="margin-block-start: 0.75rem;">Installation requested</h1>
            <p class="auth-desc">
              Your GitHub organization administrator has been asked to approve the RedGreen GitHub App.
              Once approved, sign in again to connect repositories from that organization.
            </p>
          </div>
          <a href="/dashboard" class="btn btn-primary btn-block">Back to dashboard</a>
        </section>
      </main>
    </div>
  `
)
