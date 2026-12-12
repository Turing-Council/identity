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

The pages are FreeMarker templates in `src/main/resources/theme-resources/templates`, rendered
inside the realm's login theme (`template.ftl`'s `registrationLayout`). Copy is in
`theme-resources/messages` (en, da). A theme that ships a template with the same name wins, so the
React theme can replace each page and must post the same fields to `${url.loginAction}`:

| Template | Attributes it gets | Posts |
|---|---|---|
| `tc-signup-email.ftl` | `tcEmail` | `step=email`, `email` |
| `tc-signup-code.ftl` | `tcEmail` | `step=code` + `code`; `step=resend`; `step=change` |
| `tc-signup-about.ftl` | `tcEmail`, `tcFirstName`, `tcLastName`, `tcAllApps` (boolean) | `step=about`, `firstName`, `lastName` (optional), `password`, `allApps` (checkbox, present = all apps) |
| `tc-signup-confirm.ftl` (link GET) | `tcToken`, `tcConfirmUrl` | `token` (hidden) to `tcConfirmUrl` |
| `tc-app-opt-in.ftl` | `tcAppName` | `answer=yes` or `answer=no` |
| `tc-offer-passkey.ftl` | – | `answer=add` or `answer=later` |

Field errors use the field names above (`messagesPerField`); page-wide errors have no field.

Emails are in the email theme (`themes/turing-council/email`): `tc-signup-code.ftl` (attributes
`code`, `link`, `codeMinutes`, `linkMinutes`) and `tc-signup-registered.ftl` (`signInLink`),
sent instead of a code when the address already has an account, so the page reveals nothing.
An old account that was never verified and has no credential or linked identity provider counts
as not registered; it is deleted when the new sign-up completes.

## Wiring (not done here)

1. Put the jar in the image (`/opt/keycloak/providers/`, then `kc.sh build`).
2. Realm: a registration flow with only `tc-signup-email-code` (REQUIRED), bound as the
   registration flow; `verify_email` can stay on (the user is created verified).
3. Enable the required actions `tc-offer-passkey`, `tc-app-opt-in` and `webauthn-register-passwordless`.
   Set client attribute `tc.council-app = true` on every council web client (not on
   `account-console` or agent clients), or the opt-in question never shows.
4. User profile: declare `tc.apps` (multivalued, user-editable, "Apps using this account") and
   `tc.passkey-offered` (admin-only); make `lastName` optional (phase 2).
5. SMTP in CI (Mailpit) and Playwright end-to-end tests (ADR-002 §6).
6. **TODO (Playwright):** "Add passkey" then cancelling the browser's passkey prompt. Check that
   `webauthn-register-passwordless` doesn't trap the student (it has no skip of its own); if it
   does, offer the passkey only from the account console instead.
7. **TODO (Playwright):** the link's POST lands on "About you" in a second browser context (the
   fresh auth session and the `login-actions/registration` redirect aren't unit-tested), and the
   first context then gets "Finish on the device where you opened the link".
