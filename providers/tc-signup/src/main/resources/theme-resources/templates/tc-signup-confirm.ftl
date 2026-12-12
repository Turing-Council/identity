<#-- ADR-002: the email link's page (GET). Only the POST continues, so mail scanners that prefetch
     links do nothing. Attributes: tcEmail, tcToken, tcConfirmUrl. Fields: token (hidden), posted to tcConfirmUrl. -->
<#import "template.ftl" as layout>
<@layout.registrationLayout; section>
<#if section = "header">
    ${msg("tcSignupConfirmTitle")}
<#elseif section = "form">
    <form id="tc-signup-confirm" class="${properties.kcFormClass!}" action="${tcConfirmUrl}" method="post">
        <input type="hidden" name="token" value="${tcToken}">
        <p>${msg("tcSignupConfirmText", tcEmail)}</p>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit">${msg("doContinue")}</button>
        </div>
    </form>
</#if>
</@layout.registrationLayout>
