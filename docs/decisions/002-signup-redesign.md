# ADR-002: Email-first sign-up, Microsoft and passkeys, React login theme

- **Status:** Proposed
- **Date:** 2026-12-12
- **Related Issue / Requirement:** dtu-compass `ACC-02`, `AGT-07`, dtu-compass ADR-010; amends ADR-001 (image)

## Context

The council login (`id.turingcouncil.com`, realm `turing-council`) is the one account for every
council app. Students find sign-up confusing:

- Registration asks for email, first name and last name, but no password. The password is set
  afterwards on Keycloak's generic "Update password" page, which also shows a
  "Sign out from other devices" checkbox that makes no sense for a brand-new account.
- Last name is required. We don't need it.
- Nothing says that this one account works for every council app, and students can't keep it to
  a single app.
- The only sign-in method is email and password. No "Sign in with Microsoft", no passkeys.

The look (CSS-only theme on `keycloak.v2`, ADR-001) is fine. The flow is the problem.

Facts checked on 12/12/2026:

- **Passkeys** are built into Keycloak since 26.3 and officially supported since 26.4: one realm
  switch ("Enable Passkeys" in the WebAuthn Passwordless Policy) turns on passkey autofill in the
  sign-in form, including the combined username/password form. We run 26.8.2.
- **Email codes:** Keycloak has no built-in email OTP or email-code registration. Community
  extensions do email OTP as a second factor at sign-in, not during registration. So this needs
  our own small provider.
- **Keycloak action tokens need an existing user** (`LoginActionsService.handleActionToken`
  checks the token's user), so a link sent before the account exists can't be a standard
  action token.
- **Consent can't be granted through the admin API** (`UserResource` only reads and revokes
  consents), so pre-granting consent for existing users is not possible.
- **The split username form reveals accounts**: `auth-username-form` re-shows the username page
  with "Invalid username or email" for an unknown address. Only the combined form avoids that.
- **Microsoft:** a multi-tenant Entra app ("Turing Council sign-in (test)", Turing Development Hub
  tenant, redirect only to the `turing-council-test` broker) was tested with a real DTU account
  on 12/12/2026. A DTU student can approve it themselves; DTU IT approval is not needed.
  Keycloak's `microsoft` provider reads the profile from Graph `/me` (scope `User.read`), maps
  `mail` to the email with UPN as fallback, and doesn't check `tid` itself.
- **Keycloakify** is maintained (11.16.4, October 2026). Whether that release supports Keycloak
  26.8 is **not verified yet**. That is the first check in phase 1.

## Decision

### 1. Screens

**Sign in** (one page, today's combined form)

- "DTU email" (with passkey autofill) and "Password", **Sign in**, "Forgot password?",
  a divider, **Continue with Microsoft**, and "New here? **Create account**".
- Wrong email or password gives one generic error, as today. No separate email-then-password
  step, because Keycloak's split forms reveal which emails have accounts.

**Create account** (email first)

1. **Email:** "DTU email" plus Continue, and the Microsoft button again. Only `@dtu.dk` and
   `@student.dtu.dk` are accepted (the existing user-profile validator; the message stays
   "Use your DTU email address"). No user is created at this step.
2. **Check your email:** a 6-digit code field, "Resend code" (after 60 s) and
   "Wrong email? Change it". The email holds the code **and** a link:
   - the code continues on the same page;
   - the link opens a page saying "Someone started creating a Turing Council account with this
     address. Continue only if it was you." with a **Continue** button (a POST, so mail scanners
     that prefetch links can't use it). Continue finishes sign-up **in the browser that pressed
     it** (phone or laptop), starting there from the app the sign-up began in.
   - The original tab can only continue with the code. Once the link is used, that attempt is
     closed there ("Finish on the device where you opened the link"). So whoever controls the
     mailbox finishes sign-up: someone who typed another person's address can't take the account
     when that person clicks the link. A second use of the link shows "This link was already used."
   - The browser that continues from the link has no sign-in request from the app, so after
     "About you" it lands on the app signed in to the council but may need one more click on the
     app's "Sign in" (the council session is already there, so no password is asked).
3. **About you:** first name (required), last name (optional), password (show/hide; existing
   policy: 12–128 characters, not the email), and a checkbox
   **"Use my account in all Turing Council apps"** (ticked by default). **Create account.**
   The account is created here, with the email already verified. There's no "Sign out from other
   devices" checkbox, because the password is set on this page, not on the Update password page.
4. **Add a passkey?** "Sign in with your fingerprint or face next time." **Add passkey** or
   **Not now**. This is our own skippable step: Keycloak's built-in passkey registration can't be
   skipped. It is shown once and not again at sign-in; the account console can add one later.
5. Back to the app the student came from, signed in.

**Already registered:** the Email step looks exactly the same. The email that is sent says
"You already have an account, sign in or reset your password" instead of a code, so the page
reveals nothing. Exception: an old account that was **never verified and has no password** (left
over from today's flow) counts as not registered. It is deleted when the new sign-up for that
address completes.

### 2. Components (all in this repo)

| Piece | What it does | Where |
|---|---|---|
| React login theme | Keycloakify port of today's theme (same colours, font, logo), plus the new screens above. Built into a jar baked into the image | `theme/` (new Vite + Keycloakify project); replaces `themes/turing-council/login` |
| Email theme | Stays FreeMarker (`themes/turing-council/email`), adds the "code + link" and "already registered" templates | `themes/turing-council/email` |
| Provider jar (Java 21, Maven) | Four small pieces, listed below | `providers/tc-signup/` |
| ↳ Email-code registration step | Sends the code + link, checks either, then shows "About you" and creates the verified user | |
| ↳ Confirm-link endpoint | A realm resource (`/realms/{realm}/tc-signup/confirm`) that shows a confirm page; its POST checks a signed, single-use token (sign-up attempt id only, valid 1 h) and continues that sign-up in the posting browser | |
| ↳ App opt-in required action | Asks "Use your Turing Council account in {app}?" the first time an opted-out student signs in to an app they haven't approved (§4) | |
| ↳ Offer-passkey required action | The skippable step 4; on "Add passkey" it hands over to Keycloak's built-in passkey registration | |
| Realm config | New registration flow, passkeys on, last name optional, Microsoft broker, first-broker-login and post-broker-login flows (§3), the opt-in action on every council web client's browser flow | `tofu/modules/realm/`, per-app modules |
| Image | Keycloak image built in CI from the pinned upstream image, with both jars and the features (`cimd`, `resource-indicators`) baked in by `kc.sh build`, pushed to GHCR and pinned by digest. Amends ADR-001's "pull upstream image" and the runbook's Upgrade and Theme sections | `Dockerfile`, CI, `docs/runbook.md`, ADR-001 |

**Codes and limits** (all stored in Keycloak's single-use object store, keyed by **email
address**, with a TTL, so opening new sessions doesn't reset them):

- Code: 6 digits, valid 10 minutes, 5 wrong tries then a new code is needed.
- Link: valid 1 hour (codes are typed straight away, links often wait in the spam folder; the
  realm's 12 h for other links stays as it is).
- Resend after 60 s; at most 5 emails per address per hour.
- A realm-wide cap of 300 sign-up emails a day protects the Brevo quota and the sender
  reputation against someone cycling through many `@dtu.dk` addresses. Above it, sign-up shows
  "Sign-up is busy, try again later" and an alert goes to the admins.
- A per-IP limit needs the real client IP, still open (ADR-001, runbook "Client IP").
  **Solving it is a prerequisite of phase 3.**

### 3. Microsoft

- Keycloak's `microsoft` provider with **Tenant ID set to DTU's tenant** and the default scope
  `User.read` (the provider reads the profile from Graph `/me`). Accounts from other organisations
  are refused by Microsoft itself, on Microsoft's own error page (AADSTS); Keycloak never gets
  the chance to show its own message.
- The email Microsoft returns (`mail`, UPN as fallback) still goes through the user-profile
  validator, so it must end in `@dtu.dk` or `@student.dtu.dk`.
- **First-broker-login flow** (custom):
  - email matches an account with `emailVerified = true`: linked automatically. This is safe only
    because the tenant is DTU's, whose emails DTU controls;
  - email matches an old never-verified account without a password: that account is replaced;
  - new email: "About you" without the password field (name prefilled from Microsoft, editable),
    with the all-apps checkbox.
  - *Implemented* by the provider's `tc-idp-link-verified` step, first in `microsoft-first-login`
    and before "About you", so it uses the email as Microsoft returned it, never an edited one;
    it acts only for IdP aliases in its allow-list (`microsoft`) and emails matching the realm's
    DTU pattern (a B2B guest in DTU's tenant keeps its own address). Any other existing account
    (unverified, with a password) still links by typing that password once; there the email can be
    edited in "About you", a limit Keycloak's default flow shares.
- **Post-broker-login flow:** the same conditional-role OTP subflow as the browser flow, so a
  holder of `admin` / `realm-admin` can't skip OTP by signing in with Microsoft. Tested in CI with
  a mock IdP.
- **Re-authentication:** the broker passes `prompt=login` and `max_age` on to Microsoft, so
  Compass's recent-sign-in check (account deletion, approvals) can't be satisfied silently by a
  Microsoft session left open on a shared computer.
- Test realm: reuse the test app (client ID `f4bc31fe-9c05-47bd-b748-928834eca807`); a human adds
  its secret. Production: a separate Entra app with only the production redirect, whose secret a
  human creates and stores (`scripts/bootstrap-secrets.sh`).
- **To check in phase 4:** that a guest user in DTU's tenant is refused, and which address DTU
  students get (`mail` vs UPN, `@dtu.dk` vs `@student.dtu.dk`).

### 4. Per-app opt-out

- Stored as a user attribute `tc.apps`: **no attribute means all apps**. A student who unticks the
  sign-up checkbox gets `tc.apps = [<client they signed up from>]`.
- The opt-in required action runs only for clients with attribute `tc.council-app = true` (council web apps; not the account console or agent clients). If the client isn't in
  `tc.apps`, it asks "Use your Turing Council account in {app}?". **Yes** adds it; **No** returns
  to the app with `error=access_denied`.
- Existing accounts have no attribute, so they count as all apps. No backfill script, and nothing
  changes for them.
- Agent clients (ChatGPT, Claude) keep Keycloak's consent screen as today. Council web clients
  keep `consent_required = false`, so `test-mcp.sh`'s "web: no consent screen" check still holds.
- Students can change the choice in the account console (the attribute shows as
  "Apps using this account").

### 5. Errors and limits

| Situation | What the student sees |
|---|---|
| Not a DTU email | Inline: "Use your DTU email address (@dtu.dk or @student.dtu.dk)." |
| Wrong code | "That code isn't right." After 5 tries: "Too many tries. Send a new code." |
| Expired code or link | "This code has expired." plus **Send a new code** |
| Link used twice, or after sign-up finished | "This link was already used. Sign in." |
| More than 5 emails in an hour | "Too many emails to this address. Try again in N minutes." |
| Realm-wide daily cap reached | "Sign-up is busy right now, try again later." |
| Email doesn't arrive | Hint on the code page: "Check your spam folder" plus Resend |
| Microsoft account outside DTU | Microsoft's own error page (AADSTS); students use "Back" |
| Microsoft cancelled | Back to sign-in with "Microsoft sign-in was cancelled." |
| "No" to using the account in an app | Back to the app, signed out, with `error=access_denied` (apps show a message, §7) |
| Passkey not supported or cancelled | The passkey step is skipped; password sign-in still works |

Password reset keeps today's link flow and its "Sign out from other devices" checkbox (it makes
sense there).

### 6. Testing

- Provider: JUnit tests for code generation, expiry, attempt counter per address, cooldown, hourly
  and daily caps, single-use link, the already-registered and the never-verified paths.
- End to end in CI: `compose.ci.yml` gains Mailpit and the CI realm gets SMTP settings pointing at
  it. Playwright runs sign-up by code, by link in the same browser, by link in a second browser
  context, already registered, wrong code ×5, opt-out → opt-in question, passkey offer with a
  virtual authenticator, and admin OTP via a mock OIDC IdP.
- Microsoft is tested by hand on the test realm (there's no DTU account in CI).
- **Phase 1 acceptance:** the contract tests (`tofu/scripts/test-mcp.sh`, `contract-live.sh`)
  still drive a full sign-in and consent through the React theme. Keycloakify renders pages in
  the browser, so the raw HTML carries the page data (`kcContext`: `pageId`, `loginAction`,
  `oauthAction`) instead of the form markup; the scripts read either. The form field names the
  server expects (`username`, `password`, `accept`) are unchanged. CI's ephemeral Keycloak runs
  our image, so this path is exercised on every PR, and the check that the `turing-council` login
  and email themes are listed still passes. Every later PR that changes a flow updates
  `test-mcp.sh` in the same PR.
- The theme renders every page in Keycloakify's Storybook for review without a running Keycloak.

### 7. Changes in the apps

The apps keep redirecting to the same issuer. Small changes are needed:

- **DTU Compass:** show a message when sign-in returns `error=access_denied` (today it returns
  signed out with no message, `backend/dtuca/api/web_auth.py`). Re-auth already sends
  `prompt=login` / `max_age=0`; §3 makes that reach Microsoft too.
- **Study, Careers:** same `access_denied` message; check that a sign-in finished in another tab
  or browser recovers (Compass already retries). Not reviewed yet.

### 8. Rollout (each phase is its own PR, test realm first, a human applies to production)

1. **Theme port and image:** Keycloakify project, same screens as today, GHCR image, ADR-001 and
   runbook amended. Confirms 26.8 support and the theme-name merge (React login jar + FreeMarker
   email folder both named `turing-council`; rename one if they don't combine).
2. **Quick wins:** last name optional, passkeys on.
3. **Email-first sign-up:** provider (registration step, confirm link, passkey offer), new
   registration flow, email templates, Mailpit in CI. Needs the client-IP item solved first.
4. **Microsoft:** broker, first- and post-broker-login flows on the test realm; production after
   the human creates the production app and secret.
5. **Per-app opt-out:** opt-in required action, `tc.apps` attribute, the apps' `access_denied`
   message.

## Alternatives Considered

- **CSS-only theme plus FreeMarker overrides (no React):** no Node build or Keycloakify
  dependency, and Keycloak upgrades need no checks. But multi-step pages in FreeMarker are harder
  for us and our agents to write and change. Rejected by the maintainer (12/12/2026).
- **Replace Keycloak with Zitadel:** it does email-first sign-up and passkeys natively, with a
  modern login UI. It would mean redoing dtu-compass ADR-010, every client, the MCP policy and
  the contract tests: weeks of work. Rejected.
- **Keycloak consent as the opt-out:** built in, but existing users can't be pre-granted (no
  admin API), so everyone would see consent screens, and the web client's no-consent contract
  test breaks. Replaced by the `tc.apps` attribute.
- **Create a disabled user at the Email step** (so the link can be a standard action token):
  every typed address would leave a user row behind, including addresses typed by someone else.
  Replaced by the confirm-link endpoint.
- **Split email-then-password sign-in:** the modern look, but Keycloak's split form reveals
  which emails have accounts. Keeping the combined form.
- **Magic link only** breaks when the email opens on another device. **Code only** has no
  cross-device path. Both were chosen together.
- **Account linking by email from any Microsoft tenant:** lets a foreign tenant take over an
  account with the same email. Restricted to DTU's tenant and verified accounts.

## Consequences

- The repo gains a Java provider, a Node theme build and an image build. We publish our own
  Keycloak image instead of pulling upstream as-is.
- Every Keycloak upgrade needs a Keycloakify compatibility check and the provider rebuilt against
  the new version (CI fails if the SPI changed).
- Brevo sends more mail (one email per sign-up attempt). The per-address and daily caps limit
  abuse.
- Students get passkeys and Microsoft sign-in, and existing passwords keep working.
- Not part of this ADR, found during review: the realm's default roles don't include
  `account/manage-consent`, so the account console's "Applications" revoke that dtu-compass
  ADR-010's amendment relies on may not work. Check it separately.

## Revisit Trigger

- Keycloak ships built-in email-code registration (drop our registration step).
- Keycloak's split username form stops revealing unknown emails (switch to email-then-password).
- Keycloakify stops supporting the Keycloak version we need.
- DTU IT changes its Entra consent policy (Microsoft sign-in would then need their approval).
