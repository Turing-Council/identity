<#-- ADR-002 §4. Field: answer=yes|no. -->
<#import "template.ftl" as layout>
<@layout.registrationLayout; section>
<#if section = "header">
    ${msg("tcAppOptInTitle", tcAppName)}
<#elseif section = "form">
    <form id="tc-app-opt-in" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post">
        <p>${msg("tcAppOptInText")}</p>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="answer" value="yes">${msg("tcAppOptInYes")}</button>
            <button class="${properties.kcButtonClass!} ${properties.kcButtonSecondaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="answer" value="no">${msg("tcAppOptInNo")}</button>
        </div>
    </form>
</#if>
</@layout.registrationLayout>
