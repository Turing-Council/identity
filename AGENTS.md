# Rules for AI coding agents

This repo runs the council's sign-in for every app; a mistake here locks everyone out or leaks
accounts. Read [ADR-001](docs/decisions/001-keycloak-deployment.md) and the
[runbook](docs/runbook.md) first.

- **Never apply to production.** No `tofu apply` against `id.turingcouncil.com`, no admin-console
  or admin-REST changes there. Production changes only by a human merging a reviewed PR.
- **Never touch the Dokploy `identity` project or its database**: no deploy, env change, restart,
  backup restore or shell, even when a tool lets you.
- **Keycloak config changes only via a reviewed PR** to this repo. Never merge your own PR.
- **No secrets anywhere**: not in files, commits, PR text, logs or chat. Secrets are generated
  by a human ([`scripts/bootstrap-secrets.sh`](scripts/bootstrap-secrets.sh)) and live in the
  `identity-prod` environment, Dokploy and the vault. No real personal data in tests or fixtures.
- Local and CI Keycloaks (`compose.ci.yml`) are fine to boot and break.
