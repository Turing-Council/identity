# Runbook

How the council Keycloak at `id.turingcouncil.com` is set up and run ([ADR-001](decisions/001-keycloak-deployment.md)).
Every step here is done by a human admin. Agents never touch the Dokploy `identity` project, its
database or Cloudflare Access ([AGENTS.md](../AGENTS.md)). Log each production step in the Notion
Infra Change Log (Planned → Done).

## S3: generate the secrets (once, before S4)

On your own machine, logged in with `gh` as an admin of `Turing-Council/identity`, with your
Brevo SMTP key at hand:

```
git clone https://github.com/Turing-Council/identity && cd identity
scripts/bootstrap-secrets.sh
```

It creates the GitHub environment `identity-prod` if missing, stores `KEYCLOAK_CLIENT_ID`,
`KEYCLOAK_CLIENT_SECRET`, `COMPASS_WEB_CLIENT_SECRET` and `BREVO_SMTP_KEY` there, and prints the
Dokploy env block and the Compass client secret once. Copy them into the Turing Council vault
straight away. It refuses to run a second time (the bootstrap client is read only on Keycloak's
first start). Then, in GitHub → the repo → Settings → Environments → `identity-prod` →
Deployment branches and tags → **Selected branches and tags** → add `main` only.

## S4: deploy and protect (one sitting)

### Dokploy

1. Dokploy → **Projects** → **Create Project** → name `identity`.
2. Open `identity` → environment **production** → **Create Service** → **Compose** → name
   `keycloak`, type **Docker Compose** → Create.
3. The `keycloak` app → **General** → Provider **Git**: repository
   `https://github.com/Turing-Council/identity.git` (use the **GitHub** provider instead if the
   repo is private), branch `main`, compose path `./compose.yml` → **Save**.
4. **Advanced** → **Isolated Deployment** on → Save. Note the app name Dokploy shows (`appName`).
5. **Environment** → paste the block from S3, with `EDGE_NETWORK=<appName>` → **Save**.
6. **Domains**: add nothing (the compose labels route).
7. **Deploy**. Watch **Logs**: `keycloak` must become healthy (about a minute; Keycloak builds
   itself on first start).
8. **Backups** → **Create backup**: destination the R2 destination (`turing-backups-prod`), service
   `keycloak-db`, type **PostgreSQL**, database `keycloak`, user `keycloak`, schedule `0 3 * * *`
   (03:00 server time), keep latest **30**, enabled → Create. Press **Run manually** and check
   that a file appears in R2.

### Cloudflare Access

1. Cloudflare → **Zero Trust** → **Access** → **Service credentials** → **Create Service Token**
   `github-actions-identity` (duration: 1 year; note the expiry in the vault). Copy the Client ID
   and Client Secret (shown once) into GitHub → the repo → Settings → Environments →
   `identity-prod` as secrets `CF_ACCESS_CLIENT_ID` and `CF_ACCESS_CLIENT_SECRET`, and into the
   vault.
2. **Access** → **Applications** → **Add an application** → **Self-hosted** → name `id-admin`,
   public hostnames: `id.turingcouncil.com` with paths `admin`, `admin/*`, `realms/master`,
   `realms/master/*`.
3. Policies: **Allow** → include group `admins`; **Service Auth** → include service token
   `github-actions-identity` → Save.

### Check (from any machine)

```
curl -s https://id.turingcouncil.com/realms/master/.well-known/openid-configuration -o /dev/null -w '%{http_code}\n'  # 302 (Access)
curl -s https://id.turingcouncil.com/admin/ -o /dev/null -w '%{http_code}\n'                                         # 302 (Access)
curl -s https://id.turingcouncil.com/health/ready -o /dev/null -w '%{http_code}\n'                                   # 404 (not routed)
curl -s https://id.turingcouncil.com/metrics -o /dev/null -w '%{http_code}\n'                                        # 404 (not routed)
```

With the service token (`-H "CF-Access-Client-Id: …" -H "CF-Access-Client-Secret: …"`) the first
one returns 200 with `"issuer":"https://id.turingcouncil.com/realms/master"`. Once a realm with
events on exists (issue 2b), sign in to its account console and check that the event (Realm →
Events) shows your IP, not the tunnel's: if it doesn't, Traefik isn't passing `X-Forwarded-For` through and failed-login lockouts
would hit everyone at once.

No human admin user exists yet: admin accounts in `master` come from OpenTofu.

### Browser Integrity Check

Browser Integrity Check is on for the whole zone. It can challenge non-browser clients (Claude,
ChatGPT, GitHub runners) on `/realms/turing-council/protocol/openid-connect/token`. The MCP spike
(issue 6) checks it. If they are challenged: Cloudflare → the zone → **Rules** →
**Configuration Rules** → Create → hostname equals `id.turingcouncil.com` → Browser Integrity
Check **Off** → Deploy.

## Upgrade

Dependabot opens a PR when a new Keycloak or Postgres minor tag appears; CI boots it. Then:

1. Read the Keycloak release notes and upgrading guide for every version in between, especially
   anything about `cimd`, `resource-indicators` or the hostname/proxy options.
2. Merge the PR.
3. Dokploy → `keycloak` → **Backups** → **Run manually**, and wait for the file in R2. This is
   the rollback point: Keycloak migrates its schema on start and an older Keycloak can't run on
   it.
4. **Deploy**. Watch the logs until `keycloak` is healthy, run the checks above, then sign in to
   the `turing-council-test` account console once.

Postgres majors are ignored by Dependabot: they need a dump, a new volume and a restore, planned
as their own change.

## Rollback

- **Compose change** (not an image): revert the PR, then **Deploy**.
- **Keycloak upgrade:** revert the image PR, then restore the pre-upgrade backup (below) **before**
  the old version starts: stop the app, restore, **Deploy**.
- **Realm change:** revert the PR; the merge applies the revert.
- **Keycloak unusable:** apps fall back to their pre-Keycloak sign-in (Compass: unset
  `OIDC_ISSUER`, PATs keep working).

## Restore

Restoring over production needs the owner's OK and a Change Log row. Keycloak caches realms in
memory, so restore with it stopped:

1. Dokploy → Web Server → **Terminal**: `docker stop <appName>-keycloak-1` (the database keeps
   running).
2. `keycloak` app → **Backups** → **Restore** → the R2 file, service `keycloak-db`, PostgreSQL,
   database `keycloak`, user `keycloak`.
3. **Deploy**, then run the checks above.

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
```

Compare the user counts with the admin console (Realm → Users). Log it:

| Date | Backup file | Restore time | Result |
|---|---|---|---|
