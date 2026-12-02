<#-- Layout for every HTML email. Tables and inline styles because mail clients (Outlook) ignore most CSS.
     The light logo on a light background, per the brand book; the body text comes from messages/. -->
<#macro emailLayout>
<!DOCTYPE html>
<html lang="${locale.language}" dir="${(ltr)?then('ltr','rtl')}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light">
<title>${realmName}</title>
</head>
<body style="margin:0;padding:0;background-color:#F4F4F8;">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#F4F4F8;">
<tr>
<td align="center" style="padding:32px 16px;">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:560px;background-color:#FFFFFF;border-radius:12px;">
<tr>
<td style="padding:32px 32px 0 22px;">
<img src="${url.resourcesUrl}/img/tc-lockup-horizontal-light-1200w.png" width="168" height="70" alt="Turing Council" style="display:block;border:0;width:168px;height:70px;">
</td>
</tr>
<tr>
<td style="padding:16px 32px 32px 32px;font-family:Poppins,Arial,sans-serif;font-size:16px;line-height:26px;color:#030F4F;">
<#nested>
</td>
</tr>
</table>
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:560px;">
<tr>
<td style="padding:16px 32px;font-family:Poppins,Arial,sans-serif;font-size:13px;line-height:18px;color:#2E386D;">
Turing Council · The voice of DTU Compute
</td>
</tr>
</table>
</td>
</tr>
</table>
</body>
</html>
</#macro>
