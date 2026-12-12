<#-- ADR-002 sign-up email: the code and the confirm link (providers/tc-signup). -->
<#import "template.ftl" as layout>
<@layout.emailLayout>
${kcSanitize(msg("tcSignupCodeBodyHtml", code, link, realmName, codeMinutes, linkMinutes))?no_esc}
</@layout.emailLayout>
