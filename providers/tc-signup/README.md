# tc-signup

Keycloak provider for the email-first sign-up of [ADR-002](../../docs/decisions/) (phases 3 and 5).
Java 21, built against the Keycloak SPI pinned in `pom.xml` (keep it equal to the image tag).

```sh
mvn -B verify   # compile + unit tests; jar in target/tc-signup-<version>.jar
```

## What's inside

| Id | Kind | Does |
|---|---|---|
| `tc-signup-email-code` | Authenticator (put it alone, REQUIRED, in the registration flow) | Email → code or link → "About you" → creates the user, email verified |
| `tc-signup` | Realm resource, `/realms/{realm}/tc-signup/confirm` | The link in the email: signed (realm HMAC key), attempt id only, single use, 1 h. GET only shows "Continue only if it was you"; the POST continues sign-up in the browser that posted |
| `tc-idp-link-verified` | Authenticator (first broker login, ALTERNATIVE, before review profile) | For an IdP in `idpAliases` (config, default `microsoft`) with trusted email, and only when the IdP's email matches `emailPattern` (config, the realm's DTU pattern; empty = never acts, so a B2B guest in DTU's tenant with an outside address falls through): links the enabled account whose email equals the IdP's and is verified; deletes an enabled never-verified account with no credential or linked IdP and falls through so it is created fresh; otherwise falls through. Disabled accounts are never linked or deleted. Events: `IDENTITY_PROVIDER_FIRST_LOGIN` / `DELETE_ACCOUNT` with detail `tc_idp_link` |
| `tc-app-opt-in` | Required action | "Use your Turing Council account in {app}?" when `tc.apps` is set and lacks the client; only for clients with `tc.council-app = true` |
| `tc-offer-passkey` | Required action | "Add a passkey?" once after sign-up; "Add passkey" hands over to `webauthn-register-passwordless` |

### Code or link

- The **code** continues in the tab that started sign-up.
- The **link** (GET) shows "…an account for x@dtu.dk… Continue only if it was you", so mail
  scanners and Safe Links prefetches do nothing. Its **Continue** button POSTs the token. The POST
  is accepted only from that page (`Sec-Fetch-Site: same-origin`, or a matching `Origin` where the
  browser doesn't send it), so another site can't post its own token (login CSRF). It spends the
  link, re-checks the stored `redirect_uri` against the client, starts a fresh auth session in
  *that* browser for that client, already confirmed, and shows "About you" there. The tab that started is closed for this attempt ("Finish on the device
  where you opened the link"); there is no "I've clicked the link" button, so whoever started a
  sign-up for someone else's address can't finish it when the owner clicks.
- That session ends on `/realms/{realm}/tc-signup/done`, not on the app: the app's `state`,
  nonce and PKCE live in the first browser. Keycloak still sets the SSO cookie; the authorization
  code it appends is ignored. The page says "Your account is ready" and links to the client's base
  URL (or root URL, or the account console), where the app's own sign-in passes silently via SSO.
  If the code and the link race, whichever claims the attempt first wins; the other gets "closed".

### Limits

Authenticator config: `dailyCap` (sign-up emails per realm per UTC day, default 300). The other
limits are fixed in `SignupGuard` (code 10 min, 5 wrong tries, resend 60 s, 5 emails per address
per hour, link 1 h). A non-number `dailyCap` falls back to 300 with a warning. The cooldown and
the tries are claimed with `putIfAbsent`, so they hold under parallel requests. Counters live in Keycloak's single-use object store keyed by email address.
When the daily cap is first hit each day, Keycloak logs an ERROR line starting
`TC-SIGNUP-DAILY-CAP`; alert on it. Wrong codes and limit hits are `REGISTER_ERROR` events
(`invalid_code` / `tc_signup_limit`, detail `tc_signup`), so brute force shows in the events log.

User attributes:

- `tc.apps`: client ids the account may be used in. Missing = all apps. Set to the sign-up client
  when "Use my account in all Turing Council apps" is unticked; `tc-app-opt-in` adds to it.
- `tc.passkey-offered`: `true` once the passkey page was answered.

## Pages and form fields

The pages are React pages in the council login theme ([`theme/src/login/pages/Signup.tsx`](../../theme/src/login/pages/Signup.tsx)),
which Keycloakify ships as `.ftl` templates with these names; the provider has no templates of its
own, so the realm's login theme must be `turing-council`. Their copy is in the theme's `i18n.ts`;
error messages come from `theme-resources/messages` (en, da), resolved by Keycloak. Each page posts
these fields to `${url.loginAction}`:

| Template | Attributes it gets | Posts |
|---|---|---|
| `tc-signup-email.ftl` | `tcEmail` | `step=email`, `email` |
| `tc-signup-code.ftl` | `tcEmail` | `step=code` + `code`; `step=resend`; `step=change` |
| `tc-signup-about.ftl` | `tcEmail`, `tcFirstName`, `tcLastName`, `tcAllApps` (boolean) | `step=about`, `firstName`, `lastName` (optional), `password`, `allApps` (checkbox, present = all apps) |
| `tc-signup-confirm.ftl` (link GET) | `tcEmail`, `tcToken`, `tcConfirmUrl` | `token` (hidden) to `tcConfirmUrl` |
| `tc-app-opt-in.ftl` | `tcAppName` | `answer=yes` or `answer=no` |
| `tc-offer-passkey.ftl` | – | `answer=add` or `answer=later` |

Field errors use the field names above (`messagesPerField`); page-wide errors have no field.

Emails are in the email theme (`themes/turing-council/email`): `tc-signup-code.ftl` (attributes
`code`, `link`, `codeMinutes`, `linkMinutes`) and `tc-signup-registered.ftl` (`signInLink`),
sent instead of a code when the address already has an account, so the page reveals nothing.
An old account that was never verified and has no credential or linked identity provider counts
as not registered; it is deleted when the new sign-up completes. A first Microsoft sign-in with that
address deletes it earlier: before "About you" is shown, so it is gone even if the student then
abandons the form. That includes an account an admin created as an invitation (enabled, email not
verified) whose owner hasn't set a password yet.

## Wiring

Done in this repo: the `Dockerfile` builds this jar into our image; `tofu/modules/realm` binds the
`tc-registration` flow (this step alone, with `dailyCap`), enables the three required actions
(`tc-app-opt-in`, `tc-offer-passkey`, `webauthn-register-passwordless`) and declares `tc.apps` and
`tc.passkey-offered` in the user profile; `tofu/modules/compass` marks `dtu-compass-web` as a council
app (`tc.council-app = true`). A new council web client needs that attribute too. The flows run end
to end in CI with Mailpit and Playwright ([`e2e/`](../../e2e/)).

Cancelling the browser's passkey prompt after "Add passkey" leaves Keycloak's
`webauthn-register-passwordless` with only "Try again" (it has no skip outside app-initiated
actions), so the theme adds "Not now: sign in with your password instead" to those two pages. It
restarts the sign-in; the offer isn't asked again. The e2e test covers it.
