# ADR-001: One council Keycloak on the council VM, configured from this repo

- **Status:** Accepted (maintainer decisions 1–3 and 8, 2026-12-01)
- **Date:** 2026-12-01
- **Related Issue / Requirement:** study `#30`, dtu-compass `#79`, `#87`, study ADR-003 and ADR-008

## Context

The council apps (Turing Study, DTU Compass, Turing Careers) need one sign-in at
`id.turingcouncil.com`, with the MCP authorization features of Keycloak 26.8 (client ID metadata
documents, resource indicators). Study ADR-003 chose Keycloak but put its config in the Study
repo; it now belongs to every app. The council has one Azure VM (16 GB) running Dokploy behind a
Cloudflare Tunnel, with Traefik as the only ingress. Agents can't create Dokploy projects, and
Cloudflare Access is human-only.

## Decision

- **Runtime.** One replica of `quay.io/keycloak/keycloak:26.8.2` with its own `postgres:18.7`, as
  the Dokploy compose app `keycloak` in project `identity` → `production`, built from
  [`compose.yml`](../../compose.yml) on `main`, Autodeploy off (on since 2026-12-13, see the
  amendment below). Isolated Deployment on; the
  stack joins no shared network, and Postgres sits on a separate `internal` network that Keycloak
  reaches by an alias defined only there. Memory limit 2 GB, default heap (70%). Health and metrics on management port 9000,
  never routed.
- **Experimental features pinned.** `start --features=cimd,resource-indicators` lives in the
  compose file next to the pinned image tag, so a feature change and an upgrade are both reviewed
  PRs that CI boots.
- **Edge.** Cloudflare terminates TLS (`KC_HTTP_ENABLED=true`, `KC_PROXY_HEADERS=xforwarded`,
  `KC_HOSTNAME=https://id.turingcouncil.com`). Traefik routes only `/realms/`, `/resources/`,
  `/.well-known/` (the paths the Keycloak reverse-proxy guide exposes) and `/admin/`; `/` alone is
  a Traefik 302 to the `turing-council` account page and never reaches Keycloak. A Cloudflare
  Access app `id-admin` covers `/admin`, `/admin/*`, `/realms/master`, `/realms/master/*`: group
  `admins`, plus the service token `github-actions-identity` for CI.
- **Realms.** One realm `turing-council` for all apps and `turing-council-test` from the same
  code. `master` is for administration only.
- **Config as code.** Realms, clients and policies are OpenTofu in this repo. A PR shows the plan;
  merging to `main` applies it to production. The merge, under the org ruleset (human review,
  agents never merge), is the human approval. OpenTofu signs in with the bootstrap service-account
  client (`KC_BOOTSTRAP_ADMIN_CLIENT_ID/SECRET`), whose secret only GitHub (`identity-prod`) and
  Dokploy hold.
- **Ownership.** Owner: Alessandro. A second Keycloak admin and the GDPR data controller are named
  before go-live.

## Alternatives Considered

- **Two replicas.** No availability gain on one VM, twice the memory, and a cache cluster to run.
- **Joining `dokploy-network` for Traefik.** The usual Dokploy setup, but every app on the node
  could then reach Keycloak's management port and its database. Isolated Deployment gives Traefik
  a route to this stack only, and the separate `internal` network keeps Postgres off the network
  Traefik is on, the same pattern as DTU Compass's `internal` network. Whether Dokploy still adds
  the database to the isolated network is checked after the first deploy (runbook, "Verify
  network isolation").
- **A realm per app.** Separate users per app defeats one council login; app separation is done
  with clients and scopes.
- **Config in each app repo (study ADR-003).** Council-wide settings would be owned by one app's
  reviewers.
- **Admin console clicks instead of code.** No review, no history, no test realm built the same
  way.

## Consequences

- A Keycloak restart or upgrade briefly blocks sign-in for every app. Public pages and Compass
  personal access tokens keep working.
- Every upgrade is a reviewed PR (Dependabot), booted by CI, deployed by a human in Dokploy after
  a manual backup ([runbook](../runbook.md)). The experimental flags are re-tested on each one.
- The bootstrap client is labelled temporary by Keycloak but stays as OpenTofu's identity. It is
  reachable only through Access.
- Nightly Postgres backup to R2 and a quarterly restore drill: losing the database means new user
  ids (`sub`) in every app.
- The backups hold the realms' private signing keys, OTP secrets, client secrets and password
  hashes. Whoever holds the R2 bucket key can mint tokens every app accepts, so that key is
  treated like the signing keys: vault only, bucket-scoped, rotated with the Access token. A
  downloaded dump is deleted after the drill.
- **Open item, client IP.** Keycloak takes the client IP from `X-Forwarded-For`. Dokploy's Traefik
  probably replaces it with the tunnel's address, and trusting it blindly would let clients spoof
  it (Keycloak takes the leftmost entry). It only affects events and audit: brute-force lockouts
  count per user, not per IP. Options are in the runbook ("Client IP"); deciding is its own PR.
- Zone-wide Browser Integrity Check may challenge non-browser clients on the token endpoint; the
  MCP spike checks it.

**Rollback.**
- Bad compose change: revert the PR, then Deploy in Dokploy.
- Bad Keycloak upgrade: Keycloak migrates its schema forward and can't run on a newer schema, so
  revert the tag **and** restore the pre-upgrade backup (runbook, "Upgrade").
- Bad realm change: revert the PR; the merge applies the revert.
- Keycloak unusable: apps fall back to what they had before (Compass: unset `OIDC_ISSUER`, PATs
  only).

## Revisit Trigger

The council gets a second VM or needs sign-in to survive a node restart; Keycloak drops or breaks
`cimd` / `resource-indicators`; Keycloak's memory no longer fits next to the other apps.

## Amendment (2026-12-12, ADR-002 phase 1): our own image

The runtime is no longer the upstream image as-is. [`Dockerfile`](../../Dockerfile) builds ours
`FROM quay.io/keycloak/keycloak:<pinned tag>`: it adds the React login theme jar
([`theme/`](../../theme/), Keycloakify) to `providers/`, copies the email and account themes
(`themes/turing-council`) and runs `kc.sh build` with the build options (`postgres`, health,
metrics, `cimd`, `resource-indicators`). Keycloak starts with `start --optimized`. The pinned
upstream tag and the experimental features now live in the Dockerfile, still reviewed PRs that CI
builds and boots; Dependabot bumps the `FROM` line. `compose.yml` builds the image (Dokploy builds
it from the clone on Deploy); CI also publishes it to `ghcr.io/turing-council/identity-keycloak`
on every merge to `main`, with the digest to pin in the job summary.

## Amendment (2026-12-13): Autodeploy on

The Dokploy app `keycloak` now has Autodeploy on: every push to `main` rebuilds the image and
restarts Keycloak, with no Deploy click. Merging a PR is therefore the deploy, and a merge means a
minute or two without sign-in. What has to happen before a deploy (the backup before a Keycloak
upgrade) now happens before the merge. A rollback of an upgrade, and a restore, turn Autodeploy off
first, so that no merge starts Keycloak on a database it can't run on
([runbook](../runbook.md#rollback)).
