@import gg.jte.Content
@param String title
@param String defaultTheme = "snow"
@param String allowedThemesCsv = "snow"
@param Content content

<!DOCTYPE html>
<html lang="en" data-theme="${defaultTheme}" data-rg-themes="${allowedThemesCsv}">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>${title} — RedGreen</title>
  <link rel="icon" type="image/svg+xml" href="/favicon.svg">
  <script>
    (() => {
      try {
        const root = document.documentElement;
        const allowed = (root.dataset.rgThemes || '').split(',').map((s) => s.trim()).filter(Boolean);
        const saved = localStorage.getItem('rg.theme');
        if (saved && allowed.includes(saved)) {
          root.dataset.theme = saved;
        }
      } catch {}
    })();
  </script>
  <link rel="stylesheet" href="/css/themes.css">
  <link rel="stylesheet" href="/css/app.css">
  <script src="/js/app.js" defer></script>
</head>
<body>
  ${content}
  <div id="rg-announcer" class="visually-hidden" aria-live="polite"></div>
</body>
</html>
