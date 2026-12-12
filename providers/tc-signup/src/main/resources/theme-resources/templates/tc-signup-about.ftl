<#-- ADR-002 sign-up step 3. Fields: step=about, firstName, lastName (optional), password,
     allApps (checkbox, present = "use my account in all Turing Council apps"). -->
<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=!messagesPerField.existsError('firstName','lastName','password'); section>
<#if section = "header">
    ${msg("tcSignupAboutTitle")}
<#elseif section = "form">
    <form id="tc-signup-about" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post" novalidate>
        <input type="hidden" name="step" value="about">
        <#-- Lets password managers save the new account under the right address. -->
        <input type="hidden" name="username" autocomplete="username" value="${tcEmail!''}">
        <#list ["firstName", "lastName"] as f>
        <div class="${properties.kcFormGroupClass!}">
            <label for="${f}" class="${properties.kcLabelClass!}">${msg(f)}<#if f = "lastName"> ${msg("tcSignupOptional")}</#if></label>
            <input id="${f}" name="${f}" type="text" autocomplete="<#if f = "firstName">given-name<#else>family-name</#if>"
                   value="<#if f = "firstName">${tcFirstName!''}<#else>${tcLastName!''}</#if>"
                   class="${properties.kcInputClass!}" aria-invalid="<#if messagesPerField.existsError(f)>true</#if>"
                   <#if messagesPerField.existsError(f)>aria-describedby="input-error-${f}"</#if>>
            <#if messagesPerField.existsError(f)>
                <span id="input-error-${f}" class="${properties.kcInputErrorMessageClass!}" aria-live="polite">${kcSanitize(messagesPerField.get(f))?no_esc}</span>
            </#if>
        </div>
        </#list>
        <div class="${properties.kcFormGroupClass!}">
            <label for="password" class="${properties.kcLabelClass!}">${msg("password")}</label>
            <input id="password" name="password" type="password" autocomplete="new-password" minlength="12" maxlength="128"
                   class="${properties.kcInputClass!}" aria-invalid="<#if messagesPerField.existsError('password')>true</#if>"
                   aria-describedby="tc-password-hint<#if messagesPerField.existsError('password')> input-error-password</#if>">
            <label><input type="checkbox" onclick="document.getElementById('password').type = this.checked ? 'text' : 'password'"> ${msg("tcSignupShowPassword")}</label>
            <span id="tc-password-hint">${msg("tcSignupPasswordHint")}</span>
            <#if messagesPerField.existsError('password')>
                <span id="input-error-password" class="${properties.kcInputErrorMessageClass!}" aria-live="polite">${kcSanitize(messagesPerField.get('password'))?no_esc}</span>
            </#if>
        </div>
        <div class="${properties.kcFormGroupClass!}">
            <label><input type="checkbox" name="allApps" value="on" <#if tcAllApps!true>checked</#if>> ${msg("tcSignupAllApps")}</label>
        </div>
        <div class="${properties.kcFormGroupClass!}">
            <button class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!}" type="submit">${msg("tcSignupCreate")}</button>
        </div>
    </form>
</#if>
</@layout.registrationLayout>
