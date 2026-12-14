# Runbook

How the council Keycloak at `id.turingcouncil.com` is set up and run ([ADR-001](decisions/001-keycloak-deployment.md)).
Every step here is done by a human admin. Agents never touch the Dokploy `identity` project, its
database or Cloudflare Access ([AGENTS.md](../AGENTS.md)). Log each production step in the Notion
Infra Change Log (Planned → Done).

## S3: generate the secrets (once, before S4)

Gather these first (keep them in the vault):

- **SMTP provider** (account and sender domain from S2): its SMTP host (`SMTP_HOST`), port
  (`SMTP_PORT`, default 587 STARTTLS), login (`SMTP_USER`) and password or key (`SMTP_PASSWORD`).
  The sender address (`SMTP_FROM`) is a verified sender on the council domain, for example
  `no-reply@turingcouncil.com`.
- **R2 bucket for the OpenTofu state** (once): Cloudflare → **R2 Object Storage** → **Create
  bucket** → name `identity-tofu-state`, location **Jurisdiction: EU**, no public access → Create.
  Then R2 → **Manage API tokens** → **Create API token** → permission **Object Read & Write**,
  applied to that bucket only → Create, and copy the Access Key ID (`R2_ACCESS_KEY_ID`), the Secret
  Access Key (`R2_SECRET_ACCESS_KEY`, shown once) and the EU endpoint
  `https://<account-id>.eu.r2.cloudflarestorage.com` (`R2_ENDPOINT`). The state holds client
  secrets: never reuse the backup bucket or its key.

Then, on your own machine, logged in with `gh` as an admin of `Turing-Council/identity`:

```
git clone https://github.com/Turing-Council/identity && cd identity
scripts/bootstrap-secrets.sh
```

It asks for those values, then prints the Dokploy env block, the Compass client secret and the
OpenTofu state passphrase once, and waits until you have copied them into the Turing Council
vault (losing the passphrase makes the encrypted state unreadable). Then it creates or updates
the GitHub environment `identity-prod` so that only the `main` branch can use it, checks that the
only deployment branch rule is `main` (and stops before writing anything if not), and stores
there:

- secrets `KEYCLOAK_CLIENT_ID`, `COMPASS_WEB_CLIENT_SECRET`, `SMTP_PASSWORD`,
  `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `R2_BUCKET`, `R2_ENDPOINT`, `TOFU_STATE_PASSPHRASE`;
- variables `SMTP_HOST`, `SMTP_USER`, `SMTP_FROM`, `COMPASS_WEB_CLIENT_SECRET_VERSION` (`1`; bump it when you rotate `COMPASS_WEB_CLIENT_SECRET`);
- last, the secret `KEYCLOAK_CLIENT_SECRET`.

Once that last one exists it refuses to run again (the bootstrap client is read only on
Keycloak's first start); if it fails before, run it again and
replace the vault entries. Check afterwards: GitHub → the repo → Settings → Environments →
`identity-prod` → Deployment branches and tags shows **Selected branches and tags** with `main`
only.

## S4: deploy and protect (one sitting)

### Cloudflare Access (before the first Deploy)

The Access app `id-admin` already exists (created 2026-12-01): self-hosted on
`id.turingcouncil.com`, paths `admin`, `admin/*`, `realms/master`, `realms/master/*` and the
master realm's root metadata paths (`.well-known/…/realms/master`), policy **Allow** group
`admins`. Check it is still there before the first Deploy: without it the admin console and the
master realm are public. S4 only adds CI's service token:

1. Cloudflare → **Zero Trust** → **Access** → **Service credentials** → **Create Service Token**
   `github-actions-identity` (duration: 1 year; note the expiry in the vault). Copy the Client ID
   and Client Secret (shown once) into GitHub → the repo → Settings → Environments →
   `identity-prod` as secrets `CF_ACCESS_CLIENT_ID` and `CF_ACCESS_CLIENT_SECRET`, and into the
   vault.
2. **Access** → **Applications** → `id-admin` → **Policies** → **Add a policy** → action
   **Service Auth** → include service token `github-actions-identity` → Save.

### Dokploy

1. Dokploy → **Projects** → **Create Project** → name `identity`.
2. Open `identity` → environment **production** → **Create Service** → **Compose** → name
   `keycloak`, type **Docker Compose** → Create.
3. The `keycloak` app → **General** → Provider **Git**: repository
   `https://github.com/Turing-Council/identity.git` (use the **GitHub** provider instead if the
   repo is private), branch `main`, compose path `./compose.yml` → **Autodeploy off** for now
   (step 10 turns it on) → **Save**.
4. **Advanced** → **Isolated Deployment** on → Save. Note the app name Dokploy shows (`appName`).
5. **Environment** → paste the block from S3, with `EDGE_NETWORK=<appName>` → **Save**.
6. **Domains**: add nothing (the compose labels route).
7. **Deploy**. Dokploy builds our image from the `Dockerfile` first (theme jar and `kc.sh build`,
   a few minutes). Watch **Logs**: `keycloak` must become healthy (one to a few minutes).
8. Run "Verify network isolation" below.
9. **Backups** → **Create backup**: destination the council R2 destination (`turing-backups-prod`;
   if it doesn't exist, set it up as in
   [DTU Compass's guide](https://github.com/Turing-Council/dtu-compass/blob/main/infra/dokploy/README.md#set-up-admin-dokploy-ui-once)), service
   `keycloak-db`, type **PostgreSQL**, database `keycloak`, user `keycloak`, schedule `0 3 * * *`
   (03:00 server time), keep latest **30**, enabled → Create. Press **Run manually** and check
   that a file appears in R2.
10. **General** → **Autodeploy on** → **Save**. From now on every merge to `main` deploys, with a
    minute or two without sign-in (upgrade order below).

### Check (from any machine)

```
curl -s https://id.turingcouncil.com/realms/master/.well-known/openid-configuration -o /dev/null -w '%{http_code}\n'  # 302 (Access)
curl -s https://id.turingcouncil.com/.well-known/oauth-authorization-server/realms/master -o /dev/null -w '%{http_code}\n'  # 302 (Access)
curl -s https://id.turingcouncil.com/admin/ -o /dev/null -w '%{http_code}\n'                                         # 302 (Access)
curl -s https://id.turingcouncil.com/health/ready -o /dev/null -w '%{http_code}\n'                                   # 404 (not routed)
curl -s https://id.turingcouncil.com/metrics -o /dev/null -w '%{http_code}\n'                                        # 404 (not routed)
```

With the service token (`-H "CF-Access-Client-Id: …" -H "CF-Access-Client-Secret: …"`) the first
one returns 200 with `"issuer":"https://id.turingcouncil.com/realms/master"`.

No human admin user exists yet: admin accounts in `master` come from OpenTofu.

### Verify network isolation

In Dokploy → Web Server → **Terminal**, after the first deploy and after any network change.
Dokploy runs `docker compose -p <appName>`:

```
docker network inspect <appName> -f '{{range .Containers}}{{.Name}} {{end}}'            # dokploy-traefik, <appName>-keycloak-1
docker network inspect <appName>_internal -f '{{range .Containers}}{{.Name}} {{end}}'   # only <appName>-keycloak-1, <appName>-keycloak-db-1
docker network inspect dokploy-network -f '{{range .Containers}}{{.Name}} {{end}}' | tr ' ' '\n' | grep keycloak  # must print nothing
```

If `<appName>-keycloak-db-1` also shows up on `<appName>`, Dokploy added it there: Traefik can
then reach Postgres (no other app can). Note it in the Change Log; keycloak still connects
through `keycloak-db-internal`, which exists on `internal` only.

### Client IP (open item)

Keycloak's events record the client IP from `X-Forwarded-For` (`KC_PROXY_HEADERS=xforwarded`).
The IP matters for events and audit only: brute-force lockouts count failures per user, not per
IP. Two problems are expected, not yet checked on the node:

- Dokploy's Traefik probably doesn't trust the tunnel and replaces `X-Forwarded-For`, so events
  show the tunnel's address. Check on the first event once issue 2b turns events on.
- Simply trusting the header would make the IP spoofable: a client can send its own
  `X-Forwarded-For`, Cloudflare appends to it, and Keycloak takes the leftmost entry.

Options, to decide in their own PR: Traefik's `forwardedHeaders.trustedIPs` on the `web`
entrypoint limited to cloudflared's address (node-wide, human change); `KC_PROXY_TRUSTED_ADDRESSES`
pinned to the isolated network's subnet, pre-created like DTU Compass's `EDGE_SUBNET`; and a way
to make the leftmost entry trustworthy, such as a Cloudflare rule that overwrites
`X-Forwarded-For` with the client IP on `id.` (check Cloudflare allows it) or a Traefik
middleware that copies `CF-Connecting-IP` into it.

### Browser Integrity Check

Browser Integrity Check is on for the whole zone. It can challenge non-browser clients (Claude,
ChatGPT, GitHub runners) on `/realms/turing-council/protocol/openid-connect/token`. The MCP spike
(issue 6) checks it. If they are challenged: Cloudflare → the zone → **Rules** →
**Configuration Rules** → Create → hostname equals `id.turingcouncil.com` → Browser Integrity
Check **Off** → Deploy.

## Upgrade

Dependabot opens a PR for each new Keycloak tag (the `FROM` line in the `Dockerfile`), each new
Postgres `18.x` minor (`compose.yml`) and Keycloakify (`theme/`); CI builds the image and boots
it. Autodeploy is on, so merging deploys: the backup comes before the merge. In this order:

1. Read the Keycloak release notes and upgrading guide for every version in between, especially
   anything about `cimd`, `resource-indicators`, the hostname/proxy options or the login theme
   (new or changed login pages). Check that the Keycloakify release we use supports the new
   Keycloak version (its release notes and issues); if not, wait for one that does.
2. Dokploy → `keycloak` → **Backups** → **Run manually**, and wait for the file in R2. This is
   the rollback point: Keycloak migrates its schema on start and an older Keycloak can't run on
   it.
3. Merge the PR at a quiet time. Dokploy deploys it (a minute or two without sign-in).
4. Watch the deployment's logs until `keycloak` is healthy, run the checks above, then sign in to
   the `turing-council-test` account console once.

Postgres majors are ignored by Dependabot: they need a dump, a new volume and a restore, planned
as their own change.

After every Keycloak upgrade, open the login page once and sign in: the login theme renders
Keycloakify's pages from the data Keycloak hands them, so a changed page can break it.

## Theme

The council look for the sign-in pages, the account console and emails, all named `turing-council`:

- **Login: [`theme/`](../theme/)**, a Vite + React + [Keycloakify](https://docs.keycloakify.dev)
  project (ADR-002). Keycloakify's default pages restyled
  (`src/login/turing-council.css`: navy, white, lilac), our sign-up pages
  (`src/login/pages/Signup.tsx`, for the provider in `providers/tc-signup`), the logo and favicon, self-hosted Poppins
  (OFL, licence next to the fonts; no Google Fonts, so no third-party request) and a few message
  overrides (`src/login/i18n.ts`: sentence case, "DTU email", the sign-up copy). `npm run build-keycloak-theme`
  (needs Node and Maven) builds `dist_keycloak/turing-council-theme.jar`; the `Dockerfile` does the
  same and puts the jar in `providers/`. The pages render in the browser from `kcContext`, so a
  curl of a login page shows `kcContext.pageId = "login.ftl"` and the form's URL as
  `"loginAction"`, not the form markup (`tofu/scripts/test-mcp.sh` and `contract-live.sh` read
  both).
- **Email: [`themes/turing-council/email/`](../themes/turing-council/email/)** extends `base`:
  `html/template.ftl` is the HTML layout, `messages/messages_en.properties` the English subjects
  and text. Plain-text parts and other languages stay Keycloak's. Mails load the logo from
  `https://id.turingcouncil.com/resources/…/email/turing-council/img/` (public route). The
  `Dockerfile` copies the folder into the image.
- **Account: [`themes/turing-council/account/`](../themes/turing-council/account/)** extends
  `keycloak.v3` (the React account console) and only swaps its favicon (`resources/favicon.svg`).
  The realms select it with `account_theme`. The `Dockerfile` copies it with the email theme.
- Keycloak picks a theme per name **and** type, so the jar's `login` and the folder's `email` and
  `account` combine under the one name. Don't add a `login/` folder under `themes/turing-council/` again:
  it would compete with the jar.
- Logo files come from the [brand kit](https://github.com/Turing-Council/brand-kit) (`02-lockup/`,
  `01-logo/`). Anything the brand book doesn't cover needs the Head of Marketing & Communications'
  OK.

Both realms select the themes in OpenTofu (`login_theme`, `email_theme`, `account_theme` in
[`tofu/modules/realm/main.tf`](../tofu/modules/realm/main.tf)). OpenTofu refuses a theme name the
server doesn't list (`theme ... does not exist on the server`), so `tofu-apply` stays red until the
theme is deployed. Deploy the image first, check `/admin/serverinfo` lists the theme, then merge the
realm change that names it.

To change it:

1. Login pages: `cd theme && npm ci && npx vite`, with a mocked `kcContext`
   (`createGetKcContextMock` from `keycloakify/login/KcContext`) for the page you work on; or
   `npx keycloakify start-keycloak` to run them in a real Keycloak. Emails: build the image and run
   it locally (`docker compose -f compose.yml -f compose.ci.yml up --build`, secrets as in
   `.github/workflows/compose.yml`), apply `tofu/` to it as in
   [tofu/README.md](../tofu/README.md#run-locally) with `TF_VAR_smtp_host=mailpit`,
   `TF_VAR_smtp_port=1025`, `TF_VAR_smtp_starttls=false` and throwaway `TF_VAR_smtp_user`/`_from`/`_password`, and read the mails
   in Mailpit on `http://127.0.0.1:18025`.
2. Open a PR. CI builds the image, boots it, checks that Keycloak lists all three themes and that the
   login page renders through the theme.
3. Merge at a quiet time: Dokploy deploys the merge. The theme is in the image, so the deploy
   rebuilds and restarts Keycloak, and sign-in is down for the minute or two Keycloak takes to
   start. Then open the login page and sign in.

## Sign-up (ADR-002)

Email-first sign-up, the per-app opt-in and the passkey offer need three pieces that ship together:
the provider jar ([`providers/tc-signup`](../providers/tc-signup/)) and the React pages for it
(`theme/`), both in our image, and the realm wiring in `tofu/modules/realm` (`tc-registration`
flow, the required actions `tc-app-opt-in`, `tc-offer-passkey` and `webauthn-register-passwordless`,
the `tc.apps` / `tc.passkey-offered` profile attributes) plus `tc.council-app = true` on every
council web client (today `dtu-compass-web`, in `tofu/modules/compass`).

**Deploy the image before the realm.** The realm names an authenticator and required actions
that only exist once Keycloak runs the new image; an apply before that fails on them. That failure
changes nothing students see: the flow is only bound once its step exists, so the old sign-up
stays. A merge to `main` changes both, so:

1. Merge the PR. `tofu-apply` runs and fails on `tc-signup-email-code` (or waits for approval in
   `identity-prod`: don't approve yet). The parts that don't need the image still apply, so from
   then on the account console shows an empty "Apps using this account" field before the feature
   exists. Harmless, but do steps 2 and 3 straight away.
2. Wait for the Dokploy deployment the merge started (Dokploy → `keycloak` → **Deployments**;
   it rebuilds the image with the jar, a minute or two of downtime). Check `/admin/serverinfo`
   (admin console → **Provider info**) lists `tc-signup-email-code`.
3. GitHub → Actions → `tofu-apply` → **Re-run** (or approve it). It must end green.
4. Create an account with a DTU address you own (code and link) on `turing-council-test` and
   sign in to the test Compass, then the same on `turing-council`. One `tofu-apply` changes both
   realms at once, so the test realm is no canary here: production already has the new sign-up
   when you test. CI's e2e run is the pre-merge check.

The same order holds whenever the provider gains a step the realm names, such as
`tc-idp-link-verified` in `microsoft-first-login` (realms with Microsoft sign-in only): Deploy the
image, check **Provider info** lists it, then re-run `tofu-apply`. Linking a Microsoft sign-in to a
verified account emits `IDENTITY_PROVIDER_FIRST_LOGIN`, replacing a never-verified one
`DELETE_ACCOUNT`, both with detail `tc_idp_link` (realm events, if enabled). A never-verified
account with no password or linked IdP (for example one an admin created as an invitation whose
owner hasn't set a password) is deleted as soon as its owner's first Microsoft sign-in reaches
"About you", even if they abandon the form there. To keep such an account, give it a password or
disable it first; disabled accounts are never linked or deleted.

Sign-up emails go through the SMTP provider like every other realm mail. Keep the cap below the provider's daily limit;
the daily cap is the realm module's `signup_daily_cap` (300). Alert on the log line
`TC-SIGNUP-DAILY-CAP`.

**Rollback** takes two PRs. The keycloak provider computes `registration_flow`, so a plain revert
leaves `tc-registration` bound (removing the argument changes nothing) and then fails to delete
the flow ("flow is used"). Not tested in CI; it follows from the provider's schema.

1. A PR that sets `registration_flow = "registration"` (Keycloak's own flow) in
   `keycloak_authentication_bindings.this` (`tofu/modules/realm/flows.tf`); merge it and let it
   apply. In a hurry, rebind it by hand instead: admin console → the realm → **Authentication** →
   `registration` → **Bind flow** → Registration flow, in both realms.
2. Then revert this PR (keeping `registration_flow = "registration"`), and Deploy the old image
   after its apply.

Accounts created meanwhile are normal accounts and keep working.

CI covers it end to end: `tofu-pr` boots the image with Mailpit (`compose.ci.yml`) as the realms'
SMTP server and runs the Playwright tests in [`e2e/`](../e2e/) (sign-up by code and by link, already
registered, wrong code ×5, opt-out then opt-in, passkey added and cancelled, a cross-site POST to
the confirm link).

## Rollback

- **Compose change** (not an image): merge a revert of the PR; Dokploy deploys it.
- **Keycloak upgrade:** first Dokploy → `keycloak` → **General** → **Autodeploy off** → Save,
  so the old version never starts on the migrated schema. Then merge a revert of the image PR,
  stop only the `keycloak` container (the database must stay up for Dokploy's restore), restore
  the pre-upgrade backup, then **Deploy** (Restore, steps 2–4), and turn Autodeploy back on.
- **Realm change:** revert the PR; the merge applies the revert.
- **Keycloak unusable:** apps fall back to their pre-Keycloak sign-in (Compass: unset
  `OIDC_ISSUER`, PATs keep working).

## Restore

Restoring over production needs the owner's OK and a Change Log row. Keycloak caches realms in
memory, so restore with it stopped. Turn **Autodeploy off** first (General → Save), so a merge
can't start Keycloak mid-restore, and back on after step 4.

1. Dump the current database first: `keycloak` app → **Backups** → **Run manually**, and wait
   for the file in R2.
2. Dokploy → Web Server → **Terminal**: `docker stop <appName>-keycloak-1`. Only that container:
   the database must keep running for Dokploy's restore.
3. `keycloak` app → **Backups** → **Restore** → the R2 file, service `keycloak-db`, PostgreSQL,
   database `keycloak`, user `keycloak`.
4. **Deploy**, then run the checks above.

Never use **Advanced → deploy with fresh volumes**, and never delete the app with "delete
volumes": both delete the database, and every app's users get new ids.

## Restore drill (quarterly)

Restore the latest R2 file into a throwaway Postgres 18 on your machine, never into
`keycloak-db`:

```
docker run -d --name kc-drill -e POSTGRES_USER=keycloak -e POSTGRES_PASSWORD=drill -e POSTGRES_DB=keycloak postgres:18
until docker exec kc-drill pg_isready -U keycloak -h localhost; do sleep 1; done
gunzip -c <latest>.sql.gz | docker exec -i kc-drill pg_restore -U keycloak -d keycloak -O --clean --if-exists
docker exec kc-drill psql -U keycloak -d keycloak -c "select r.name, count(u.id) as users from realm r left join user_entity u on u.realm_id = r.id group by r.name"
docker rm -f kc-drill
rm <latest>.sql.gz   # it holds signing keys, OTP secrets and password hashes
```

Compare the user counts with the admin console (Realm → Users). Log it:

| Date | Backup file | Restore time | Result |
|---|---|---|---|

## Rotating secrets

Log every rotation in the Change Log and update the vault.

- **Bootstrap client secret** (`KEYCLOAK_CLIENT_SECRET`): Keycloak ignores the
  `KC_BOOTSTRAP_ADMIN_*` env after the first start, so rotate it in Keycloak: admin console
  (`master` → Clients → the `tofu-…` client → **Credentials** → **Regenerate**), or
  `POST /admin/realms/master/clients/<id>/client-secret` with the current secret's token. Then
  update `KEYCLOAK_CLIENT_SECRET` in `identity-prod` and `KC_BOOTSTRAP_ADMIN_CLIENT_SECRET` in
  Dokploy (unused, but keeps one truth).
- **Database password** (`KC_DB_PASSWORD`): changing the env alone does **not** change the
  password of the existing database, and Keycloak then can't connect. First, in the
  `keycloak-db` container terminal: `psql -U keycloak -d keycloak -c '\password keycloak'`
  (prompts, so the value stays off the command line); then set the same value in Dokploy's
  Environment and **Deploy**.
- **`COMPASS_WEB_CLIENT_SECRET`**: `gh secret set` the new value in `identity-prod`, re-run the
  apply (merge or re-run the workflow), and update the dtu-compass env at the same time.
- **`SMTP_PASSWORD`** (rotating it, or switching SMTP provider): OpenTofu sends the SMTP password
  write-only (`password_wo`), and only when `SMTP_PASSWORD_VERSION` changes, so a new secret alone
  changes nothing. `gh secret set SMTP_PASSWORD --repo Turing-Council/identity --env identity-prod`
  (it prompts); to switch provider also set the variables `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`
  (and `SMTP_FROM` if the sender changes); bump the variable `SMTP_PASSWORD_VERSION` (unset means
  `1`); re-run the apply workflow. Send a test mail from the realm (Realm settings → Email → Test
  connection) or trigger a password reset; only then revoke the old key at the old provider. Until
  `SMTP_USER` and `SMTP_PASSWORD` are set the workflow falls back to the legacy `BREVO_SMTP_USER`
  and `BREVO_SMTP_KEY`; delete those once the new values work.
- **Access service token** `github-actions-identity`: before it expires, create a new one, add it
  to `id-admin`'s Service Auth policy, update `CF_ACCESS_CLIENT_ID/SECRET`, then delete the old
  token.
