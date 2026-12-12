<#-- ADR-002 sign-up step 2. One form; the pressed button's step value says what to do:
     code (with field code), check ("I've clicked the link"), resend, change. -->
<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=!messagesPerField.existsError('code') displayInfo=true; section>
<#if section = "header">
    ${msg("tcSignupCodeTitle")}
<#elseif section = "form">
    <p>${msg("tcSignupCodeSent", tcEmail)}</p>
    <form id="tc-signup-code" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post" novalidate>
        <div class="${properties.kcFormGroupClass!}">
            <label for="code" class="${properties.kcLabelClass!}">${msg("tcSignupCodeLabel")}</label>
            <input id="code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code" maxlength="6" autofocus
                   class="${properties.kcInputClass!}" aria-invalid="<#if messagesPerField.existsError('code')>true</#if>"
                   <#if messagesPerField.existsError('code')>aria-describedby="input-error-code"</#if>>
            <#if messagesPerField.existsError('code')>
                <span id="input-error-code" class="${properties.kcInputErrorMessageClass!}" aria-live="polite">${kcSanitize(messagesPerField.get('code'))?no_esc}</span>
            </#if>
        </div>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="step" value="code">${msg("doContinue")}</button>
            <button class="${properties.kcButtonClass!} ${properties.kcButtonSecondaryClass!} ${properties.kcButtonBlockClass!}" type="submit" name="step" value="check">${msg("tcSignupClickedLink")}</button>
        </div>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonLinkClass!}" type="submit" name="step" value="resend">${msg("tcSignupResend")}</button>
            <button class="${properties.kcButtonClass!} ${properties.kcButtonLinkClass!}" type="submit" name="step" value="change">${msg("tcSignupChangeEmail")}</button>
        </div>
    </form>
<#elseif section = "info">
    ${msg("tcSignupSpamHint")}
</#if>
</@layout.registrationLayout>
