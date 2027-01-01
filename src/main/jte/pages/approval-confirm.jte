@param boolean approve
@param String repo
@param String incident

@template.layout.approval(
  title = approve ? "Approve fix" : "Dismiss incident",
  repo = repo,
  incident = incident,
  content = @`
    <p class="auth-desc">Confirming this decision will disable both links in your email.</p>
    <form method="post">
      @if(approve)
        <button type="submit" class="btn btn-primary btn-block">Confirm approval</button>
      @else
        <button type="submit" class="btn btn-danger btn-block">Confirm dismissal</button>
      @endif
    </form>
  `
)
