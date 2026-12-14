#!/usr/bin/env bash
# Human step S3 (docs/runbook.md): run once, on your own machine, before the first Dokploy deploy.
# Generates the Keycloak secrets and the OpenTofu state passphrase, asks for the SMTP and R2
# values, prints the generated ones once for the vault and Dokploy, then stores what CI needs in
# the `identity-prod` environment of Turing-Council/identity.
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

ask() { # ask <var> <prompt> [hidden]: reads one non-empty value
  if [[ ${3:-} == hidden ]]; then read -rsp "$2 (input hidden): " "$1"; echo; else read -rp "$2: " "$1"; fi
  [[ -n ${!1} ]] || { echo "$2 is empty." >&2; exit 1; }
}
smtp_password='' smtp_host='' smtp_user='' smtp_from='' r2_key_id='' r2_secret='' r2_bucket='' r2_endpoint='' # set by ask()
ask smtp_password "SMTP password or key" hidden
ask smtp_host "SMTP host (port 587, STARTTLS)"
ask smtp_user "SMTP login"
ask smtp_from "Sender address for Keycloak mail (SMTP_FROM)"
ask r2_key_id "R2 access key ID for the OpenTofu state" hidden
ask r2_secret "R2 secret access key" hidden
ask r2_bucket "R2 bucket for the OpenTofu state"
ask r2_endpoint "R2 endpoint (https://<account-id>.eu.r2.cloudflarestorage.com)"

db_password=$(openssl rand -hex 32)
client_id="tofu-$(openssl rand -hex 4)"
client_secret=$(openssl rand -hex 32)
compass_secret=$(openssl rand -hex 32)
state_passphrase=$(openssl rand -hex 32) # OpenTofu state encryption; losing it makes the state unreadable

# printf, not a here-doc: bash 3.2 (macOS) backs here-docs with a temp file.
printf '\n%s\n\n' "1. Dokploy -> identity -> production -> keycloak -> Environment (replace <appName> with the app name Dokploy shows):"
printf 'EDGE_NETWORK=<appName>\nKC_DB_PASSWORD=%s\nKC_BOOTSTRAP_ADMIN_CLIENT_ID=%s\nKC_BOOTSTRAP_ADMIN_CLIENT_SECRET=%s\n' \
  "$db_password" "$client_id" "$client_secret"
printf '\n%s\n\n%s\n' "2. The dtu-compass-web client secret, for the dtu-compass app's environment later (S9):" "$compass_secret"
printf '\n%s\n\n%s\n' "3. The OpenTofu state passphrase (without it the encrypted state can't be read):" "$state_passphrase"
printf '\n%s\n' "4. Store all of the above in the Turing Council vault now. This is the only time it is shown."
read -rp "Press Enter once it is in the vault to store the CI secrets and variables in GitHub (Ctrl-C to stop): " _

# Lock the environment to `main` before any secret goes in: otherwise a workflow on any branch
# (an agent's workflow_dispatch included) could read them.
gh api -X PUT "repos/$repo/environments/$env" --silent \
  -F 'deployment_branch_policy[protected_branches]=false' \
  -F 'deployment_branch_policy[custom_branch_policies]=true' # creates the environment if missing
rules() { gh api "repos/$repo/environments/$env/deployment-branch-policies" --jq '[.branch_policies[] | "\(.type):\(.name)"] | join(",")'; }
[[ -n $(rules) ]] || gh api -X POST "repos/$repo/environments/$env/deployment-branch-policies" -f name=main -f type=branch --silent
custom=$(gh api "repos/$repo/environments/$env" --jq '.deployment_branch_policy.custom_branch_policies')
current=$(rules)
if [[ $custom != true || $current != "branch:main" ]]; then
  echo "$env must be limited to branch main (custom policy: $custom, rules: ${current:-none}); fix it in Settings -> Environments and run again." >&2
  exit 1
fi

# Through stdin, so no value shows up in the process list.
set_secret() { printf '%s' "$2" | gh secret set "$1" --repo "$repo" --env "$env"; }
set_secret KEYCLOAK_CLIENT_ID "$client_id"
set_secret COMPASS_WEB_CLIENT_SECRET "$compass_secret"
set_secret SMTP_PASSWORD "$smtp_password"
set_secret R2_ACCESS_KEY_ID "$r2_key_id"
set_secret R2_SECRET_ACCESS_KEY "$r2_secret"
set_secret R2_BUCKET "$r2_bucket"
set_secret R2_ENDPOINT "$r2_endpoint"
set_secret TOFU_STATE_PASSPHRASE "$state_passphrase"
gh variable set SMTP_HOST --body "$smtp_host" --repo "$repo" --env "$env"
gh variable set SMTP_USER --body "$smtp_user" --repo "$repo" --env "$env"
gh variable set SMTP_FROM --body "$smtp_from" --repo "$repo" --env "$env"
gh variable set COMPASS_WEB_CLIENT_SECRET_VERSION --body 1 --repo "$repo" --env "$env" # bump to push a rotated secret (tofu client_secret_wo)
set_secret KEYCLOAK_CLIENT_SECRET "$client_secret" # last: it arms the guard above
# KC_DB_PASSWORD stays out of GitHub: only Dokploy needs it.

printf '\nStored in %s (%s). Secrets: KEYCLOAK_CLIENT_ID, KEYCLOAK_CLIENT_SECRET, COMPASS_WEB_CLIENT_SECRET, SMTP_PASSWORD, R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY, R2_BUCKET, R2_ENDPOINT, TOFU_STATE_PASSPHRASE. Variables: SMTP_HOST, SMTP_USER, SMTP_FROM, COMPASS_WEB_CLIENT_SECRET_VERSION.\n' "$repo" "$env"
printf '%s\n' "If it failed before this line, run it again and replace the vault entries with the new values."
