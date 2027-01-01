@import gg.jte.Content
@param String title
@param String repo
@param String incident
@param Content content

<!DOCTYPE html>
<html lang="en" data-theme="snow">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${title} — RedGreen</title>
  <link rel="stylesheet" href="/css/themes.css">
  <link rel="stylesheet" href="/css/app.css">
</head>
<body class="auth-shell">
  <header class="auth-topbar"><span class="brand">RedGreen</span></header>
  <main class="auth-center">
    <section class="auth-card approval-card" aria-labelledby="approval-heading">
      <div>
        <h1 class="auth-heading" id="approval-heading">${title}</h1>
        <p class="auth-desc">${repo}</p>
        <p class="auth-footnote">Incident <span class="mono">${incident}</span></p>
      </div>
      ${content}
    </section>
  </main>
</body>
</html>
