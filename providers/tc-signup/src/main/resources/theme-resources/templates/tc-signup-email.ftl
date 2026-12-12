<#-- ADR-002 sign-up step 1. Fields: step=email, email. -->
<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=!messagesPerField.existsError('email'); section>
<#if section = "header">
    ${msg("tcSignupEmailTitle")}
<#elseif section = "form">
    <form id="tc-signup-email" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post" novalidate>
        <input type="hidden" name="step" value="email">
        <div class="${properties.kcFormGroupClass!}">
            <label for="email" class="${properties.kcLabelClass!}">${msg("tcSignupEmailLabel")}</label>
            <input id="email" name="email" type="email" autocomplete="email" autofocus value="${tcEmail!''}"
                   class="${properties.kcInputClass!}" aria-invalid="<#if messagesPerField.existsError('email')>true</#if>"
                   <#if messagesPerField.existsError('email')>aria-describedby="input-error-email"</#if>>
            <#if messagesPerField.existsError('email')>
                <span id="input-error-email" class="${properties.kcInputErrorMessageClass!}" aria-live="polite">${kcSanitize(messagesPerField.get('email'))?no_esc}</span>
            </#if>
        </div>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit">${msg("doContinue")}</button>
        </div>
    </form>
<#elseif section = "info">
    <a href="${url.loginUrl}">${msg("tcSignupHaveAccount")}</a>
</#if>
</@layout.registrationLayout>
