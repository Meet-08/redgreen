@param String repo
@param String incident
@param String summary
@param String cause
@param String approveUrl
@param String dismissUrl
<!doctype html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>RedGreen incident review</title>
</head>
<body style="margin:0;background:#f2f5f4;color:#192f29;font:16px/1.5 Arial,sans-serif">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0">
  <tr><td align="center" style="padding:24px 12px">
    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:600px;background:#ffffff;border:1px solid #dce5e1;border-radius:12px">
      <tr><td style="padding:18px 24px;background:#15332c;color:#ffffff;border-radius:12px 12px 0 0">
        <strong>RedGreen</strong> &nbsp; / &nbsp; Incident review
      </td></tr>
      <tr><td style="padding:24px;overflow-wrap:anywhere">
        <h1 style="margin:0;font-size:22px;line-height:1.3">Review a new incident in ${repo}</h1>
        <p style="margin:6px 0 24px;font:12px monospace;color:#566963">${incident}</p>
        <h2 style="font-size:16px;margin:0">AI summary</h2>
        <p style="margin:4px 0 20px">${summary}</p>
        <h2 style="font-size:16px;margin:0">Possible cause</h2>
        <p style="margin:4px 0 24px">${cause}</p>
        <p style="border-top:1px solid #dce5e1;padding-top:18px">Choose an action and confirm it on the next page. Both links expire in 24 hours.</p>
        <a href="${approveUrl}" style="display:inline-block;padding:12px 16px;margin:0 8px 8px 0;border-radius:6px;background:#09634a;color:#ffffff;font-weight:bold;text-decoration:none">Approve fix</a>
        <a href="${dismissUrl}" style="display:inline-block;padding:11px 15px;border:1px solid #bdc9c5;border-radius:6px;color:#243c35;text-decoration:none">Dismiss incident</a>
        <p style="font-size:14px;color:#566963;margin:16px 0 0">For organization projects, sign in as the project creator first. Keep these links private.</p>
      </td></tr>
    </table>
  </td></tr>
</table>
</body>
</html>
