#!/usr/bin/env bash
# MCP authorization checks against a throwaway Keycloak (CI's ephemeral one, or a local one).
# Signs in as a test user through Claude's real CIMD client, so Keycloak needs internet access.
# Usage: KC_URL=http://localhost:8080 KEYCLOAK_CLIENT_ID=... KEYCLOAK_CLIENT_SECRET=... tofu/scripts/test-mcp.sh
set -euo pipefail

KC_URL=${KC_URL:-http://localhost:8080}
REALM=${REALM:-turing-council}
RESOURCE=${RESOURCE:-https://compass.turingcouncil.com/mcp}
CLAUDE_ID=https://claude.ai/oauth/mcp-oauth-client-metadata
CLAUDE_REDIRECT=https://claude.ai/api/mcp/auth_callback
USER_EMAIL=mcp-test@student.dtu.dk
USER_PASSWORD=$(openssl rand -hex 16)

# It creates a user, so never against a real server.
case "$KC_URL" in http://localhost:* | http://127.0.0.1:*) ;; *)
  echo "refusing: KC_URL must be a local Keycloak" >&2
  exit 2
  ;;
esac

fails=0
pass() { echo "ok   - $1"; }
fail() {
  echo "FAIL - $1" >&2
  fails=$((fails + 1))
}
check() { if [ "$2" = "$3" ]; then pass "$1"; else fail "$1 (got '$2', want '$3')"; fi; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
R="$KC_URL/realms/$REALM"

admin_token=$(curl -sf -d grant_type=client_credentials -d "client_id=$KEYCLOAK_CLIENT_ID" \
  --data-urlencode "client_secret=$KEYCLOAK_CLIENT_SECRET" "$KC_URL/realms/master/protocol/openid-connect/token" | jq -r .access_token)
admin() { curl -sf -H "Authorization: Bearer $admin_token" -H 'Content-Type: application/json' "$@"; }

# --- discovery ---
disc=$(curl -sf "$R/.well-known/openid-configuration")
check "discovery advertises CIMD" "$(jq -r .client_id_metadata_document_supported <<<"$disc")" true
check "discovery lists token auth method none" "$(jq -r '.token_endpoint_auth_methods_supported | index("none") != null' <<<"$disc")" true
check "discovery lists PKCE S256" "$(jq -r '.code_challenge_methods_supported | index("S256") != null' <<<"$disc")" true

# --- refused client_id URLs: untrusted host, http, loopback, private IP, management port ---
verifier=$(openssl rand -hex 32)
challenge=$(printf %s "$verifier" | openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d =)

authorize() { # client_id redirect_uri [resource] -> writes $work/page, prints "status location"
  local args=(-G "$R/protocol/openid-connect/auth" --data-urlencode "client_id=$1" --data-urlencode "redirect_uri=$2"
    -d response_type=code -d scope=openid -d "code_challenge=$challenge" -d code_challenge_method=S256 -d state=s1)
  [ -n "${3:-}" ] && args+=(--data-urlencode "resource=$3")
  curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' "${args[@]}"
}

for cid in \
  https://evil.example.com/oauth/client.json \
  http://claude.ai/oauth/mcp-oauth-client-metadata \
  https://127.0.0.1/client.json \
  https://localhost:9000/metrics \
  https://127.0.0.1:9000/health \
  https://10.0.0.5/client.json \
  https://192.168.1.10/client.json \
  https://172.17.0.1:9000/client.json \
  "https://[::1]/client.json"; do
  out=$(authorize "$cid" https://claude.ai/api/mcp/auth_callback)
  # "Client not found." = the policy condition never matched, so nothing was fetched.
  if [ "${out%% *}" = 400 ] && grep -q 'Client not found' "$work/page" &&
    [ "$(admin "$KC_URL/admin/realms/$REALM/clients" -G --data-urlencode "clientId=$cid" | jq length)" = 0 ]; then
    pass "client_id $cid refused without fetch"
  else
    fail "client_id $cid not refused ($out)"
  fi
done

# --- test user ---
uid=$(admin "$KC_URL/admin/realms/$REALM/users" -G --data-urlencode "email=$USER_EMAIL" -d exact=true | jq -r '.[0].id // empty')
[ -n "$uid" ] && admin -X DELETE "$KC_URL/admin/realms/$REALM/users/$uid"
admin -o /dev/null "$KC_URL/admin/realms/$REALM/users" -d "$(jq -n --arg e "$USER_EMAIL" --arg p "$USER_PASSWORD" \
  '{username:$e,email:$e,emailVerified:true,enabled:true,firstName:"Mcp",lastName:"Test",
    credentials:[{type:"password",value:$p,temporary:false}]}')"

form_action() { # the consent form's action is relative
  local a
  a=$(grep -o 'action="[^"]*"' "$work/page" | head -1 | sed 's/^action="//;s/"$//;s/&amp;/\&/g')
  [[ "$a" == /* ]] && a="$KC_URL$a"
  echo "$a"
}

# --- PKCE S256 required: no challenge, or method plain -> invalid_request ---
no_pkce() { # client_id redirect_uri name
  local out
  for pkce in none plain; do
    args=(-G "$R/protocol/openid-connect/auth" --data-urlencode "client_id=$1" --data-urlencode "redirect_uri=$2"
      -d response_type=code -d scope=openid -d state=s1)
    [ $pkce = plain ] && args+=(-d code_challenge=abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqr -d code_challenge_method=plain)
    out=$(curl -s -o "$work/page" -w '%{http_code} %{redirect_url}' "${args[@]}")
    case "$out" in
    *error=invalid_request*) pass "$3: PKCE $pkce -> invalid_request" ;;
    *) fail "$3: PKCE $pkce accepted ($out)" ;;
    esac
  done
}
no_pkce "$CLAUDE_ID" "$CLAUDE_REDIRECT" "claude (registering)"

# --- unknown resource at the authorization endpoint (an error page: the redirect is not trusted yet) ---
out=$(authorize "$CLAUDE_ID" "$CLAUDE_REDIRECT" https://evil.example.com/mcp)
if [ "${out%% *}" = 400 ] && grep -q 'requested resource is invalid' "$work/page"; then
  pass "unknown resource refused at authorization (invalid_target)"
else
  fail "unknown resource not refused at authorization ($out)"
fi

# --- Claude via CIMD: sign in, consent, token with resource -> aud ---
rm -f "$work/jar"
out=$(authorize "$CLAUDE_ID" "$CLAUDE_REDIRECT" "$RESOURCE")
check "Claude CIMD authorization request shows the login page" "${out%% *}" 200
out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' \
  --data-urlencode "username=$USER_EMAIL" --data-urlencode "password=$USER_PASSWORD" "$(form_action)")
# Follow Keycloak-internal redirects (required actions such as the consent screen).
while [ "${out%% *}" = 302 ] && [[ "${out#* }" == "$KC_URL"* ]]; do
  out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' "${out#* }")
done
if grep -q 'name="accept"' "$work/page"; then
  pass "consent screen shown"
  out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' -d accept=Yes "$(form_action)")
else
  fail "no consent screen ($out)"
fi
loc=${out#* }
code=$(sed -n 's/.*[?&]code=\([^&]*\).*/\1/p' <<<"$loc")
check "redirected to Claude with an iss parameter (RFC 9207)" "$(grep -c '[?&]iss=' <<<"$loc")" 1
if [ -z "$code" ]; then
  fail "no authorization code ($out)"
else
  tok=$(curl -s "$R/protocol/openid-connect/token" -d grant_type=authorization_code --data-urlencode "client_id=$CLAUDE_ID" \
    --data-urlencode "redirect_uri=$CLAUDE_REDIRECT" --data-urlencode "code=$code" --data-urlencode "code_verifier=$verifier" \
    --data-urlencode "resource=$RESOURCE")
  at=$(jq -r '.access_token // empty' <<<"$tok")
  if [ -z "$at" ]; then
    fail "token request failed: $tok"
  else
    payload=$(cut -d. -f2 <<<"$at" | tr '_-' '/+')
    while [ $((${#payload} % 4)) -ne 0 ]; do payload="$payload="; done
    check "access token aud is the resource" "$(base64 -d <<<"$payload" | jq -c .aud)" "\"$RESOURCE\""
    err=$(curl -s "$R/protocol/openid-connect/token" -d grant_type=refresh_token --data-urlencode "client_id=$CLAUDE_ID" \
      --data-urlencode "refresh_token=$(jq -r .refresh_token <<<"$tok")" --data-urlencode "resource=https://evil.example.com/mcp" | jq -r .error)
    check "unknown resource on refresh -> invalid_target" "$err" invalid_target
  fi
fi

no_pkce "$CLAUDE_ID" "$CLAUDE_REDIRECT" "claude (registered)"

created=$(admin "$KC_URL/admin/realms/$REALM/clients" -G --data-urlencode "clientId=$CLAUDE_ID" | jq -c '.[0] | {consentRequired, publicClient}')
check "CIMD client is public with consent required" "$created" '{"consentRequired":true,"publicClient":true}'

uid=$(admin "$KC_URL/admin/realms/$REALM/users" -G --data-urlencode "email=$USER_EMAIL" -d exact=true | jq -r '.[0].id')
admin -X DELETE "$KC_URL/admin/realms/$REALM/users/$uid"

if [ "$fails" != 0 ]; then
  echo "$fails check(s) failed" >&2
  exit 1
fi
echo "all checks passed"
