<#-- ADR-002: sent instead of a code when the address already has an account, so the page reveals nothing. -->
<#import "template.ftl" as layout>
<@layout.emailLayout>
${kcSanitize(msg("tcSignupRegisteredBodyHtml", signInLink, realmName))?no_esc}
</@layout.emailLayout>
