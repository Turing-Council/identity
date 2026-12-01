#!/usr/bin/env bash
# Human step S3 (docs/runbook.md): run once, on your own machine, before the first Dokploy deploy.
# Generates the Keycloak secrets, prints them once for the vault and Dokploy, then stores the ones
# CI needs in the `identity-prod` environment of Turing-Council/identity.
# The script writes no file: values go only to your terminal and, through a pipe, to gh.
# Secrets never pass through an agent: don't paste the output into a chat or a ticket.
set -euo pipefail

repo=Turing-Council/identity
env=identity-prod

gh auth status >/dev/null 2>&1 || { echo "gh is not logged in: run 'gh auth login' first." >&2; exit 1; }

# Keycloak reads the bootstrap client only when it creates the master realm, so new values after
# the first deploy would lock OpenTofu out. Rotate instead (docs/runbook.md, "Rotating secrets").
# KEYCLOAK_CLIENT_SECRET is stored last, so a run that failed half-way can simply be run again.
if gh api "repos/$repo/environments/$env" --silent 2>/dev/null &&
  [[ -n $(gh secret list --repo "$repo" --env "$env" --json name --jq '.[] | select(.name == "KEYCLOAK_CLIENT_SECRET") | .name') ]]; then
  echo "$env already has KEYCLOAK_CLIENT_SECRET; refusing to overwrite it." >&2
  exit 1
fi

read -rsp "Brevo SMTP key (input hidden): " brevo_key
echo
[[ -n $brevo_key ]] || { echo "The Brevo SMTP key is empty." >&2; exit 1; }

db_password=$(openssl rand -hex 32)
client_id="tofu-$(openssl rand -hex 4)"
client_secret=$(openssl rand -hex 32)
compass_secret=$(openssl rand -hex 32)

# printf, not a here-doc: bash 3.2 (macOS) backs here-docs with a temp file.
printf '\n%s\n\n' "1. Dokploy -> identity -> production -> keycloak -> Environment (replace <appName> with the app name Dokploy shows):"
printf 'EDGE_NETWORK=<appName>\nKC_DB_PASSWORD=%s\nKC_BOOTSTRAP_ADMIN_CLIENT_ID=%s\nKC_BOOTSTRAP_ADMIN_CLIENT_SECRET=%s\n' \
  "$db_password" "$client_id" "$client_secret"
printf '\n%s\n\n%s\n' "2. The dtu-compass-web client secret, for the dtu-compass app's environment later (S9):" "$compass_secret"
printf '\n%s\n' "3. Store all of the above in the Turing Council vault now. This is the only time it is shown."
read -rp "Press Enter once it is in the vault to store the CI secrets in GitHub (Ctrl-C to stop): " _

gh api -X PUT "repos/$repo/environments/$env" --silent # creates the environment if missing

# Through stdin, so no value shows up in the process list.
set_secret() { printf '%s' "$2" | gh secret set "$1" --repo "$repo" --env "$env"; }
set_secret KEYCLOAK_CLIENT_ID "$client_id"
set_secret COMPASS_WEB_CLIENT_SECRET "$compass_secret"
set_secret BREVO_SMTP_KEY "$brevo_key"
set_secret KEYCLOAK_CLIENT_SECRET "$client_secret" # last: it arms the guard above
# KC_DB_PASSWORD stays out of GitHub: only Dokploy needs it.

printf '\nStored in %s (%s): KEYCLOAK_CLIENT_ID, KEYCLOAK_CLIENT_SECRET, COMPASS_WEB_CLIENT_SECRET, BREVO_SMTP_KEY.\n' "$repo" "$env"
printf '%s\n' "If it failed before this line, run it again and replace the vault entries with the new values."
