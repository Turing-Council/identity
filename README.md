# identity

The Turing Council's sign-in service: one Keycloak at `https://id.turingcouncil.com`, shared by
Turing Study, DTU Compass and Turing Careers. This repo holds its deployment, its configuration
and how to run it ([ADR-001](docs/decisions/001-keycloak-deployment.md)).

| Path | What |
|---|---|
| [`compose.yml`](compose.yml) | Keycloak 26.8.2 + Postgres 18.7, as the Dokploy compose app `keycloak` (project `identity`) |
| [`compose.ci.yml`](compose.ci.yml) | Override for CI and local runs: publishes the ports on loopback, adds Mailpit (catches the realms' mail) |
| [`theme/`](theme/) | The council's login theme (Vite + React + Keycloakify), built into a jar ([runbook](docs/runbook.md#theme)) |
| [`themes/turing-council/`](themes/turing-council/) | The council's email theme (FreeMarker) and account-console theme (favicon only) |
| [`providers/tc-signup/`](providers/tc-signup/) | Java provider: email-first sign-up, confirm link, per-app opt-in, passkey offer ([ADR-002](docs/decisions/), [runbook](docs/runbook.md#sign-up-adr-002)) |
| [`Dockerfile`](Dockerfile) | Our Keycloak image: upstream plus the themes, the sign-up provider and the build options |
| [`tofu/`](tofu/) | Both realms and their clients as code (OpenTofu) |
| [`e2e/`](e2e/) | Playwright tests of the sign-up, run in CI against the ephemeral Keycloak and Mailpit |
| [`scripts/bootstrap-secrets.sh`](scripts/bootstrap-secrets.sh) | One-time secret generation (human step S3) |
| [`docs/runbook.md`](docs/runbook.md) | First deploy, Cloudflare Access, upgrade, rollback, restore and drill |
| [`docs/decisions/`](docs/decisions/) | Architecture decision records |

Realms `turing-council` and `turing-council-test` are configured as code (OpenTofu); a merge to
`main` applies the change to production.

## Run it locally

```bash
export EDGE_NETWORK=local KC_DB_PASSWORD=dev KC_BOOTSTRAP_ADMIN_CLIENT_ID=dev KC_BOOTSTRAP_ADMIN_CLIENT_SECRET=dev
docker compose -f compose.yml -f compose.ci.yml up -d --wait
curl -s http://127.0.0.1:19000/health/ready
curl -s http://127.0.0.1:18080/realms/master/.well-known/openid-configuration
docker compose -f compose.yml -f compose.ci.yml down -v
```

The issuer stays `https://id.turingcouncil.com/...` locally. CI runs the same boot on every PR
([`compose.yml` workflow](.github/workflows/compose.yml)).

## Contributing

Branch from `main`, open a PR, squash-merge. The PR title must follow
[Conventional Commits](https://www.conventionalcommits.org/). See the
[org contributing guide](https://github.com/Turing-Council/.github/blob/main/CONTRIBUTING.md).
Every change to Keycloak's config is a reviewed PR; agents follow [AGENTS.md](AGENTS.md).

Owner: Alessandro.

## License

[MIT](LICENSE) © Turing Council
