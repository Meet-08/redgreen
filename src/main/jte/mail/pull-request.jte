@param String title
@param String pullUrl
@param String incidentUrl
@param String run
<!doctype html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>RedGreen pull request</title>
</head>
<body style="margin:0;background:#f2f5f4;color:#192f29;font:16px/1.5 Arial,sans-serif">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0">
  <tr><td align="center" style="padding:24px 12px">
    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:600px;background:#ffffff;border:1px solid #dce5e1;border-radius:12px">
      <tr><td style="padding:18px 24px;background:#15332c;color:#ffffff;border-radius:12px 12px 0 0">
        <strong>RedGreen</strong> &nbsp; / &nbsp; Pull request ready
      </td></tr>
      <tr><td style="padding:24px">
        <h1 style="margin:0 0 12px;font-size:22px">Review ${title}</h1>
        <p>RedGreen opened a pull request for your approved incident. The regression test reproduced the failure before the fix. Both the regression test and the full suite passed after the change.</p>
        <p>Please review the test and source changes before merging.</p>
        <a href="${pullUrl}" style="display:inline-block;padding:12px 16px;border-radius:6px;background:#09634a;color:#ffffff;font-weight:bold;text-decoration:none">Review pull request</a>
        <p><a href="${incidentUrl}" style="color:#09634a">View incident and verification results</a></p>
        <p style="font-size:13px;color:#566963;overflow-wrap:anywhere">Run ${run}</p>
      </td></tr>
    </table>
  </td></tr>
</table>
</body>
</html>
