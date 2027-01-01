@param boolean approve
@param String repo
@param String incident

@template.layout.approval(
  title = approve ? "Fix approved" : "Incident dismissed",
  repo = repo,
  incident = incident,
  content = @`
    <p class="auth-desc">Your decision has been recorded.</p>
    <a class="btn btn-primary" href="/incidents/${incident}" rel="noreferrer">${approve ? "Track fix progress" : "View incident"}</a>
  `
)
