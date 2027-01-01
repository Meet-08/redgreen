@param String title
@param String step
@param String reason
@param String incidentUrl
@param String run
<!doctype html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>RedGreen fix update</title>
</head>
<body style="margin:0;background:#f2f5f4;color:#192f29;font:16px/1.5 Arial,sans-serif">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0">
  <tr><td align="center" style="padding:24px 12px">
    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:600px;background:#ffffff;border:1px solid #dce5e1;border-radius:12px">
      <tr><td style="padding:18px 24px;background:#15332c;color:#ffffff;border-radius:12px 12px 0 0">
        <strong>RedGreen</strong> &nbsp; / &nbsp; Fix run update
      </td></tr>
      <tr><td style="padding:24px">

        <h1 style="margin:0 0 20px;font-size:22px">${title}</h1>
        <h2 style="font-size:16px;margin:0">Step</h2>
        <p style="margin:4px 0 16px">${step}</p>
        <h2 style="font-size:16px;margin:0">Reason</h2>
        <p style="margin:4px 0 24px">${reason}</p>
        <a href="${incidentUrl}" style="display:inline-block;padding:12px 16px;border-radius:6px;background:#09634a;color:#ffffff;font-weight:bold;text-decoration:none">View incident</a>
        <p style="font-size:13px;color:#566963;overflow-wrap:anywhere">Run ${run}</p>
      </td></tr>
    </table>
  </td></tr>
</table>
</body>
</html>
