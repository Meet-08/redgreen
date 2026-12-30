@import java.util.List
@import com.meet.redgreen.features.ui.UiThemes.ThemeOption
@param List<ThemeOption> themes
@param String defaultTheme = "snow"

<label class="theme-switcher" title="Theme">
  <span class="theme-switcher-dot" aria-hidden="true"></span>
  <span class="visually-hidden">Theme</span>
  <select class="theme-select" data-theme-select aria-label="Theme">
    @for(ThemeOption theme : themes)
      <option value="${theme.id()}" selected="${theme.id().equals(defaultTheme)}">${theme.label()}</option>
    @endfor
  </select>
</label>
