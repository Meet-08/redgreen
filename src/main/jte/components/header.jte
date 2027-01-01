@import java.util.List
@import com.meet.redgreen.features.auth.SessionPrincipal
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param SessionPrincipal user
@param String activeNav = "dashboard"
@param List<ThemeOption> themes
@param String defaultTheme = "snow"

<header class="site-header">
  <div class="container header-inner">
    <a class="brand" href="/dashboard">
      <span class="brand-mark" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none">
          <circle cx="8" cy="12" r="4" fill="#ef4444"/>
          <circle cx="16" cy="12" r="4" fill="#10b981"/>
        </svg>
      </span>
      <span>RedGreen</span>
    </a>

    <nav class="site-nav" aria-label="Primary">
      <button
        class="menu-button"
        type="button"
        popovertarget="site-menu"
        popovertargetaction="toggle"
        aria-controls="site-menu"
      >
        <svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" aria-hidden="true">
          <path d="M2.5 4h11M2.5 8h11M2.5 12h11"/>
        </svg>
        <span>Menu</span>
      </button>

      <ul id="site-menu" class="site-menu" popover="auto">
        <li>
          <a class="nav-link" href="/dashboard" aria-current="${"dashboard".equals(activeNav) ? "page" : null}">
            Projects
          </a>
        </li>
        <li>
          <a class="nav-link" href="/incidents" aria-current="${"incidents".equals(activeNav) ? "page" : null}">
            Incidents
          </a>
        </li>
        <li>
          <a class="nav-link" href="/fix-runs" aria-current="${"runs".equals(activeNav) ? "page" : null}">
            Fix runs
          </a>
        </li>
        <li>
          <a class="nav-link" href="/projects/new" aria-current="${"connect".equals(activeNav) ? "page" : null}">
            Connect repository
          </a>
        </li>
        <li class="nav-spacer" aria-hidden="true"></li>
        <li class="nav-divider" aria-hidden="true"></li>
        <li class="nav-meta">
          @template.components.theme-switcher(themes = themes, defaultTheme = defaultTheme)
        </li>
        <li class="nav-meta">
          <span class="user-pill">
            @if(user.avatarUrl() != null && !user.avatarUrl().isBlank())
              <img class="user-avatar" src="${user.avatarUrl()}" alt="" width="24" height="24">
            @else
              <span class="user-avatar-fallback" aria-hidden="true">${user.githubLogin().substring(0, 1).toUpperCase()}</span>
            @endif
            <span>${user.githubLogin()}</span>
          </span>
        </li>
        <li>
          <button type="button" class="btn btn-ghost btn-sm" data-logout-btn>Sign out</button>
        </li>
      </ul>
    </nav>
  </div>
</header>
