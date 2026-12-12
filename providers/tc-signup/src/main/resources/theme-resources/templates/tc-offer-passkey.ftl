<#-- ADR-002 §1 step 4. Field: answer=add|later. "Add passkey" is hidden where the browser has no WebAuthn. -->
<#import "template.ftl" as layout>
<@layout.registrationLayout; section>
<#if section = "header">
    ${msg("tcPasskeyTitle")}
<#elseif section = "form">
    <form id="tc-offer-passkey" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post">
        <p>${msg("tcPasskeyText")}</p>
        <div class="${properties.kcFormGroupClass!}">
            <button id="tc-passkey-add" class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="answer" value="add">${msg("tcPasskeyAdd")}</button>
            <button class="${properties.kcButtonClass!} ${properties.kcButtonSecondaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="answer" value="later">${msg("tcPasskeyLater")}</button>
        </div>
    </form>
    <script>if (!window.PublicKeyCredential) document.getElementById("tc-passkey-add").hidden = true;</script>
</#if>
</@layout.registrationLayout>
