#!/usr/bin/env bash
# Human step S3 (docs/runbook.md): run once, on your own machine, before the first Dokploy deploy.
# Generates the Keycloak secrets, stores the ones CI needs in the `identity-prod` environment of
# Turing-Council/identity, and prints the Dokploy env block once. Nothing is written to disk.
# Secrets never pass through an agent: don't paste the output into a chat or a ticket.
set -euo pipefail

repo=Turing-Council/identity
env=identity-prod

gh auth status >/dev/null 2>&1 || { echo "gh is not logged in: run 'gh auth login' first." >&2; exit 1; }

# Keycloak reads the bootstrap client only when it creates the master realm, so new values after
# the first deploy would lock OpenTofu out. Rotate through Keycloak instead (docs/runbook.md).
gh api -X PUT "repos/$repo/environments/$env" --silent # creates the environment if missing
existing=$(gh secret list --repo "$repo" --env "$env" --json name --jq '.[].name')
if grep -qx 'KEYCLOAK_CLIENT_SECRET' <<<"$existing"; then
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

# Through stdin, so no value shows up in the process list.
set_secret() { printf '%s' "$2" | gh secret set "$1" --repo "$repo" --env "$env"; }
set_secret KEYCLOAK_CLIENT_ID "$client_id"
set_secret KEYCLOAK_CLIENT_SECRET "$client_secret"
set_secret COMPASS_WEB_CLIENT_SECRET "$compass_secret"
set_secret BREVO_SMTP_KEY "$brevo_key"
# KC_DB_PASSWORD stays out of GitHub: only Dokploy needs it.

cat <<EOF

Stored in $repo ($env): KEYCLOAK_CLIENT_ID, KEYCLOAK_CLIENT_SECRET, COMPASS_WEB_CLIENT_SECRET, BREVO_SMTP_KEY.

1. Paste this block into Dokploy -> identity -> production -> keycloak (Compose) -> Environment,
   replacing <appName> with the app name Dokploy shows for the compose app:

EDGE_NETWORK=<appName>
KC_DB_PASSWORD=$db_password
KC_BOOTSTRAP_ADMIN_CLIENT_ID=$client_id
KC_BOOTSTRAP_ADMIN_CLIENT_SECRET=$client_secret

2. The dtu-compass-web client secret, for the dtu-compass app's environment later (S9):

$compass_secret

3. Store all of the above in the Turing Council vault now. This is the only time it is shown.
EOF
