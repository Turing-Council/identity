# tofu/

Keycloak realm configuration as OpenTofu code, using the official `keycloak/keycloak` provider.

## Layout

`modules/realm` is one realm; `main.tf` instantiates it as `turing-council` and `turing-council-test`.

## How it runs

| Event | Workflow | What happens |
|---|---|---|
| Pull request | `tofu-pr.yml` | `fmt`, a guard (lock file lists only `keycloak/keycloak`, no provisioners or other providers), boots Keycloak 26.8.2 in Docker, `validate`, applies, re-plans (must show no changes), runs `scripts/` tests. No production access. |
| Merge to `main` | `tofu-apply.yml` | Applies to production (environment `identity-prod`, one apply at a time). The PR merge is the human approval. |

Deviation from the plan (§2 "PRs: CI ... posts the prod plan"): there is no production plan on PRs: `identity-prod` is restricted to `main`, and a read-only
plan path would still need the state passphrase (the state holds client secrets) and a
Keycloak client that can read client secrets, so PR code would see both. The ephemeral apply
shows what a change does; the apply log on `main` shows what it changed.

## Merge order

1. The compose / ADR-001 PR (Keycloak running at `id.turingcouncil.com`, Access app, secrets set).
2. This skeleton, then realm settings, then the MCP client policy and the Compass clients together
   (a CIMD client created between those two keeps a scope list without `compass.plans.*`).

Every merge to `main` applies to production.

## Secrets (environment `identity-prod`, deployments from `main` only)

| Secret | What |
|---|---|
| `KEYCLOAK_CLIENT_ID`, `KEYCLOAK_CLIENT_SECRET` | Bootstrap service-account client (`KC_BOOTSTRAP_ADMIN_CLIENT_ID/SECRET`) |
| `CF_ACCESS_CLIENT_ID`, `CF_ACCESS_CLIENT_SECRET` | Access service token `github-actions-identity`; sent by the provider's `additional_headers` on every request, the token request included |
| `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` | R2 API token with read/write on the state bucket |
| `R2_BUCKET`, `R2_ENDPOINT` | Bucket name and `https://<account-id>.r2.cloudflarestorage.com` |
| `TOFU_STATE_PASSPHRASE` | State/plan encryption passphrase (≥ 16 chars). Losing it loses the state. |
| `SMTP_PASSWORD` | SMTP password or key; write-only (`password_wo`), never in state. Bump the variable `SMTP_PASSWORD_VERSION` to push a new one. Falls back to the legacy `BREVO_SMTP_KEY`. |
| `COMPASS_WEB_CLIENT_SECRET` | `dtu-compass-web` secret in `turing-council`, write-only, with variable `COMPASS_WEB_CLIENT_SECRET_VERSION`. If unset, Keycloak generates one (see below). |
| `MICROSOFT_CLIENT_SECRET`, `MICROSOFT_TEST_CLIENT_SECRET` | Entra app secrets for the Microsoft broker (prod / test realm); kept in the encrypted state |

Variables (not secrets) on the same environment: `SMTP_HOST` (default `smtp-relay.brevo.com`), `SMTP_PORT` (default 587, STARTTLS), `SMTP_USER` (falls back to the legacy `BREVO_SMTP_USER`), `SMTP_FROM` (verified sender) and `SMTP_PASSWORD_VERSION` (default `1`). Without an SMTP user the realms get no SMTP config.

State and plans are encrypted (`pbkdf2` + `aes_gcm`, enforced) because they hold client secrets.

## Run locally

```sh
cd tofu
export KEYCLOAK_CLIENT_ID=... KEYCLOAK_CLIENT_SECRET=... TF_VAR_state_passphrase=...
# against a local Keycloak with local state:
printf 'terraform {\n  backend "local" {}\n}\n' > backend_override.tf   # gitignored
TF_VAR_keycloak_url=http://localhost:8080 tofu init && tofu apply
# against production (needs the Access token and R2 credentials as above):
tofu init -backend-config="bucket=$R2_BUCKET" -backend-config="key=identity/tofu.tfstate" \
  -backend-config="endpoints={s3=\"$R2_ENDPOINT\"}"
```

Access headers were checked against a stand-in proxy that returns 403 without them: the token request and every admin call carried them (provider 5.11.0), so no `cloudflared` fallback is needed.

## Sign-in

Combined email + password form (a split email-first form would reveal which emails have accounts),
with passkey autofill (`web_authn_passwordless_policy`). Last name is optional.

## Admins

No human users in `master`; the bootstrap service account is the break-glass there. People
administer each council realm as members of group `admins` (realm role `admin` +
`realm-management/realm-admin`) at `/admin/<realm>/console/`, behind Cloudflare Access, with OTP
always required. Password grants are off in both realms (direct-grant flow `no-direct-grant`).

## Microsoft sign-in (ADR-002 §3)

Off in a realm until `MICROSOFT_TENANT_ID` (DTU's tenant), its client id (`MICROSOFT_CLIENT_ID` for
`turing-council`, `MICROSOFT_TEST_CLIENT_ID` for `turing-council-test`, all Actions variables) and the
matching secret are set. The broker uses Keycloak's `microsoft` provider (scope `User.read`, email
trusted, shown on the sign-in page) and two flows (`modules/realm/microsoft.tf`):

- `microsoft-first-login`: first our `tc-idp-link-verified` step, on the email exactly as Microsoft
  returned it: an account with that email and `emailVerified = true` is linked with no password
  asked (safe only because the broker is locked to DTU's tenant, and only for addresses matching the
  realm's DTU email pattern, so a B2B guest keeps the password step); a never-verified account with
  no password or linked IdP is deleted before "About you" is shown, so it is gone even if the
  student abandons the form (this includes an admin-created invitee who hasn't set a password yet),
  and the account is created fresh. Disabled accounts are never linked or deleted. Otherwise review profile (no password), then
  create the account; if an account with that email exists (unverified, with a password), its
  password is asked once to link it.
  Known limit of that password step (Keycloak's default flow has it too): someone who knows an
  account's password can change the email in "About you" and link their own DTU Microsoft account
  to that account; the link survives a password reset. Admins still need OTP. The auto-link step
  runs before "About you", so it never uses an edited email.
- `microsoft-post-login`: the browser flow's OTP subflows, so `admin` holders can't skip OTP via
  Microsoft. `scripts/test-mcp.sh` checks they match (CI turns the broker on in the test realm with
  fake ids).

`prompt=login` from the client reaches Microsoft; `max_age` doesn't (the `microsoft` provider has no
"pass max_age"), so re-auth must send `prompt=login`, as Compass does.

## MCP clients (CIMD)

Client policy `mcp-cimd` (both realms): Keycloak fetches a client ID metadata document only for
`https://claude.ai/...` client_ids, so client_id URLs on other hosts, loopback, private IPs or
port 9000 are refused before any fetch (SSRF). Redirects may go to `claude.ai`, `localhost`,
`127.0.0.1` (Claude Code/Desktop). Consent is required; `resource` must be the realm's own Compass MCP
URL. A second policy, `pkce-public`, requires PKCE S256 from every public client (CIMD-created
ones included). The `client-id-uri` condition matches hosts, not paths, so any https client_id on
`claude.ai` is fetched; the fetched document must still pass the executor. `scripts/test-mcp.sh` checks all of this against a local Keycloak (CI runs it).

## DTU Compass (`modules/compass`, both realms)

| Client | What |
|---|---|
| `dtu-compass-web` | Confidential, code + PKCE S256, redirect `<compass>/api/auth/callback` (test realm also `http://localhost:3000`), post-logout `<compass>/`, aud `dtu-compass-api`, `groups` claim = client role `compass-admin` (held by group `compass-admin`) |
| `dtu-compass-api` | No flows; audience only |
| `dtu-compass-mcp` | No flows; `resource_url` = `<compass>/mcp` (`extra_config`), so `resource=<compass>/mcp` yields that `aud` |
| `dtu-compass-chatgpt` | Public, PKCE S256, consent, redirect from `var.chatgpt_redirect_uris` |

Scopes `compass.plans.read` and `compass.plans.write` are optional on the clients and realm-wide
(so CIMD-registered clients get them). A CIMD client created before these scopes existed keeps
its old scope list; delete it in the admin console and it is re-created on next use. The realm's
scope lists are set in `modules/realm` (built-ins plus the scopes each app module passes in).

Residual risk, `dtu-compass-chatgpt`: its client id is public and its redirect is ChatGPT's shared
`connector_platform_oauth_redirect`, so any ChatGPT connector, not only ours, can start a sign-in
with it. The consent screen names the client and scopes, tokens are limited to the Compass MCP
audience and the requested `compass.plans.*` scopes (`full_scope_allowed = false`), and consent is
per user; a per-connector redirect (`/connector/oauth/{callback_id}`) would close this once known.

`dtu-compass-web` secret: if `COMPASS_WEB_CLIENT_SECRET` is set, it is sent write-only (never in
state) and `vars.COMPASS_WEB_CLIENT_SECRET_VERSION` must be set too (bump it to rotate); if not,
Keycloak generates the secret and `tofu output -json compass_web_client_secret` shows it.

## Weekly contract test

`.github/workflows/contract.yml` runs `scripts/contract-live.sh` every Monday against the deployed
`turing-council-test` realm: discovery (CIMD, `none`, S256, RFC 9207 `iss`), an untrusted
client_id refused, PKCE required, an unknown resource refused (`invalid_target`). It needs no
secrets and creates no users or clients except, at most once, the Claude CIMD client Claude itself would create; each run leaves a transient login session and a few LOGIN_ERROR events (kept 30 days).
It is off until the repository variable `CONTRACT_ENABLED` is `true` (set it after go-live). The PR
workflow runs the same script against the ephemeral Keycloak, so the script itself stays tested.
