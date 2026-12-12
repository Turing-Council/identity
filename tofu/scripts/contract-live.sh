#!/usr/bin/env bash
# Read-only contract checks of the MCP features on a DEPLOYED realm (default: turing-council-test).
# No credentials. Creates no users and no clients except, at most once, the Claude CIMD client that
# Claude itself would create; one run leaves a transient login session (~30 min) and a few
# LOGIN_ERROR events (kept 30 days). Catches an upgrade that drops or changes the experimental
# cimd / resource-indicators behaviour (plan §2 Ops, work item 13).
# Usage: tofu/scripts/contract-live.sh   (env: KC_URL, REALM, COMPASS_URL)
set -euo pipefail

KC_URL=${KC_URL:-https://id.turingcouncil.com}
REALM=${REALM:-turing-council-test}
COMPASS_URL=${COMPASS_URL:-https://compass-test.turingcouncil.com}
R="$KC_URL/realms/$REALM"
CLAUDE_ID=https://claude.ai/oauth/mcp-oauth-client-metadata
CLAUDE_REDIRECT=https://claude.ai/api/mcp/auth_callback
CHATGPT_ID=dtu-compass-chatgpt
CHATGPT_REDIRECT=https://chatgpt.com/connector_platform_oauth_redirect

fails=0
pass() { echo "ok   - $1"; }
fail() {
  echo "FAIL - $1" >&2
  fails=$((fails + 1))
}
check() { if [ "$2" = "$3" ]; then pass "$1"; else fail "$1 (got '$2', want '$3')"; fi; }

page=$(mktemp)
trap 'rm -f "$page"' EXIT

disc=$(curl -sf "$R/.well-known/openid-configuration")
check "discovery advertises CIMD" "$(jq -r .client_id_metadata_document_supported <<<"$disc")" true
check "discovery lists token auth method none" "$(jq -r '.token_endpoint_auth_methods_supported | index("none") != null' <<<"$disc")" true
check "discovery lists PKCE S256" "$(jq -r '.code_challenge_methods_supported | index("S256") != null' <<<"$disc")" true
check "authorization response iss supported (RFC 9207)" "$(jq -r .authorization_response_iss_parameter_supported <<<"$disc")" true

auth() { # extra curl args... -> prints "status location", body in $page
  curl -s -o "$page" -w '%{http_code} %{redirect_url}' -G "$R/protocol/openid-connect/auth" \
    -d response_type=code -d scope=openid -d state=contract "$@"
}
challenge=$(openssl rand -hex 32 | openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d =)

# An untrusted client_id URL is refused before any fetch or registration.
out=$(auth --data-urlencode client_id=https://evil.example.com/client.json \
  --data-urlencode redirect_uri=https://evil.example.com/cb -d "code_challenge=$challenge" -d code_challenge_method=S256)
# "Client not found" = the CIMD policy condition never matched, so nothing was fetched.
if [ "${out%% *}" = 400 ] && grep -q 'Client not found' "$page"; then
  pass "untrusted client_id refused without fetch"
else
  fail "untrusted client_id not refused as expected ($out)"
fi

# PKCE is required for the public ChatGPT client: no challenge, or method plain.
out=$(auth --data-urlencode "client_id=$CHATGPT_ID" --data-urlencode "redirect_uri=$CHATGPT_REDIRECT")
case "$out" in *error=invalid_request*challenge*) pass "no PKCE -> invalid_request" ;; *) fail "no PKCE accepted ($out)" ;; esac
out=$(auth --data-urlencode "client_id=$CHATGPT_ID" --data-urlencode "redirect_uri=$CHATGPT_REDIRECT" \
  -d code_challenge=abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqr -d code_challenge_method=plain)
case "$out" in *error=invalid_request*challenge*) pass "PKCE plain -> invalid_request" ;; *) fail "PKCE plain accepted ($out)" ;; esac

# Resource indicators: the CIMD policy's allow-list refuses an unknown resource at authorization
# (pre-registered clients like ChatGPT's are only checked at the token endpoint). This is the one
# request that may make Keycloak fetch Claude's public metadata document, as Claude itself would.
# One retry: Keycloak's fetch of Claude's metadata document can fail transiently (seen once on CI).
for try in 1 2; do
  out=$(auth --data-urlencode "client_id=$CLAUDE_ID" --data-urlencode "redirect_uri=$CLAUDE_REDIRECT" \
    -d "code_challenge=$challenge" -d code_challenge_method=S256 --data-urlencode resource=https://evil.example.com/mcp)
  if [[ "$out" == *error=invalid_target* ]] || { [ "${out%% *}" = 400 ] && grep -q 'requested resource is invalid' "$page"; }; then
    pass "unknown resource -> invalid_target"
    break
  elif [ "$try" = 2 ]; then
    fail "unknown resource not refused ($out; page: $(grep -oE 'kc-feedback-text[^<]*|"summary": "[^"]*"' "$page" | head -1))"
  fi
  sleep 5
done
# Positive control for the same allow-list: the realm's own MCP URL reaches the login form.
out=$(auth --data-urlencode "client_id=$CLAUDE_ID" --data-urlencode "redirect_uri=$CLAUDE_REDIRECT" \
  -d "code_challenge=$challenge" -d code_challenge_method=S256 --data-urlencode "resource=$COMPASS_URL/mcp")
# The React theme renders in the browser: the raw page holds kcContext, not the form markup.
if [ "${out%% *}" = 200 ] && grep -qE 'name="username"|kcContext\.pageId = "login\.ftl"' "$page"; then
  pass "own MCP resource reaches the login form"
else
  fail "own MCP resource refused ($out)"
fi

[ "$fails" -eq 0 ] || {
  echo "$fails check(s) failed" >&2
  exit 1
}
echo "all contract checks passed"
