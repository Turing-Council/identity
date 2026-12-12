#!/usr/bin/env bash
# MCP authorization checks against a throwaway Keycloak (CI's ephemeral one, or a local one).
# Signs in as a test user through Claude's real CIMD client, so Keycloak needs internet access.
# Usage: KC_URL=http://localhost:8080 KEYCLOAK_CLIENT_ID=... KEYCLOAK_CLIENT_SECRET=... tofu/scripts/test-mcp.sh
set -euo pipefail

KC_URL=${KC_URL:-http://localhost:8080}
REALM=${REALM:-turing-council}
COMPASS_URL=${COMPASS_URL:-https://compass.turingcouncil.com}
RESOURCE=$COMPASS_URL/mcp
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

authorize() { # client_id redirect_uri [resource] [scope] -> writes $work/page, prints "status location"
  local args=(-G "$R/protocol/openid-connect/auth" --data-urlencode "client_id=$1" --data-urlencode "redirect_uri=$2"
    -d response_type=code --data-urlencode "scope=${4:-openid}" -d "code_challenge=$challenge" -d code_challenge_method=S256 -d state=s1)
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

# --- email-first sign-up wiring (ADR-002; the flows themselves run in e2e/ with Playwright) ---
A="$KC_URL/admin/realms/$REALM"
check "sign-up: registration flow is tc-registration" "$(admin "$A" | jq -r .registrationFlow)" tc-registration
check "sign-up: the provider's step is the flow's only execution" \
  "$(admin "$A/authentication/flows/tc-registration/executions" | jq -c '[.[] | "\(.requirement) \(.providerId)"]')" \
  '["REQUIRED tc-signup-email-code"]'
check "sign-up: required actions enabled" \
  "$(admin "$A/authentication/required-actions" | jq -c '[.[] | select(.enabled and (.alias | IN("tc-app-opt-in", "tc-offer-passkey", "webauthn-register-passwordless"))) | .alias] | sort')" \
  '["tc-app-opt-in","tc-offer-passkey","webauthn-register-passwordless"]'
# The opt-in question only on council web apps: never on agent clients (ChatGPT, CIMD-created Claude).
council_app() { admin "$A/clients" -G --data-urlencode "clientId=$1" | jq -r '.[0].attributes["tc.council-app"] // "unset"'; }
check "opt-in: dtu-compass-web is a council app" "$(council_app dtu-compass-web)" true
check "opt-in: chatgpt is not" "$(council_app dtu-compass-chatgpt)" unset
check "opt-in: claude (CIMD) is not" "$(council_app "$CLAUDE_ID")" unset
check "profile: tc.apps user-editable, tc.passkey-offered admin-only" \
  "$(admin "$A/users/profile" | jq -c '[.attributes[] | select(.name | startswith("tc.")) | [.name, .permissions.edit]]')" \
  '[["tc.apps",["admin","user"]],["tc.passkey-offered",["admin"]]]'
admin -o /dev/null "$KC_URL/admin/realms/$REALM/users" -d "$(jq -n --arg e "$USER_EMAIL" --arg p "$USER_PASSWORD" \
  '{username:$e,email:$e,emailVerified:true,enabled:true,firstName:"Mcp",lastName:"Test",
    credentials:[{type:"password",value:$p,temporary:false}]}')"
uid=$(admin "$KC_URL/admin/realms/$REALM/users" -G --data-urlencode "email=$USER_EMAIL" -d exact=true | jq -r '.[0].id')

# The React theme (theme/) renders in the browser: the raw page holds kcContext, not the form markup.
# Its URLs are JS strings: `&` stays raw, but a leading `/` comes as `\/` (FreeMarker ?js_string).
page_is() { grep -q "kcContext.pageId = \"$1\"" "$work/page"; }

form_action() { # the page's first form; the consent form's action is relative
  local a key=loginAction
  a=$(grep -o 'action="[^"]*"' "$work/page" | head -1 | sed 's/^action="//;s/"$//;s/&amp;/\&/g')
  if [ -z "$a" ]; then
    page_is login-oauth-grant.ftl && key=oauthAction
    a=$(sed -n "s/.*\"$key\": \"\([^\"]*\)\".*/\1/p" "$work/page" | head -1 | sed 's|\\/|/|g')
  fi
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

# signin NAME CLIENT_ID REDIRECT RESOURCE SCOPE [SECRET]: browser sign-in as the test user, accepts
# consent if asked, redeems the code. Sets $tok (token response) and $claims (access token payload).
signin() {
  local name=$1 cid=$2 redirect=$3 resource=$4 scope=$5 secret=${6:-} out loc code payload
  local extra=()
  tok='' claims='{}'
  rm -f "$work/jar"
  out=$(authorize "$cid" "$redirect" "$resource" "$scope")
  check "$name: login page" "${out%% *}" 200
  out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' \
    --data-urlencode "username=$USER_EMAIL" --data-urlencode "password=$USER_PASSWORD" "$(form_action)")
  # Follow Keycloak-internal redirects (required actions such as the consent screen).
  while [ "${out%% *}" = 302 ] && [[ "${out#* }" == "$KC_URL"* ]]; do
    out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' "${out#* }")
  done
  if grep -q 'name="accept"' "$work/page" || page_is login-oauth-grant.ftl; then
    consent=yes
    out=$(curl -s -b "$work/jar" -c "$work/jar" -o "$work/page" -w '%{http_code} %{redirect_url}' -d accept=Yes "$(form_action)")
  else
    consent=no
  fi
  loc=${out#* }
  check "$name: redirect carries iss (RFC 9207)" "$(grep -c '[?&]iss=' <<<"$loc")" 1
  code=$(sed -n 's/.*[?&]code=\([^&]*\).*/\1/p' <<<"$loc")
  [ -n "$code" ] || {
    fail "$name: no authorization code ($out)"
    return
  }
  [ -n "$resource" ] && extra+=(--data-urlencode "resource=$resource")
  [ -n "$secret" ] && extra+=(--data-urlencode "client_secret=$secret")
  tok=$(curl -s "$R/protocol/openid-connect/token" -d grant_type=authorization_code --data-urlencode "client_id=$cid" \
    --data-urlencode "redirect_uri=$redirect" --data-urlencode "code=$code" --data-urlencode "code_verifier=$verifier" ${extra[@]+"${extra[@]}"})
  payload=$(jq -r '.access_token // empty' <<<"$tok" | cut -d. -f2 | tr '_-' '/+')
  [ -n "$payload" ] || {
    fail "$name: token request failed: $tok"
    return
  }
  while [ $((${#payload} % 4)) -ne 0 ]; do payload="$payload="; done
  claims=$(base64 -d <<<"$payload")
}

has_scope() { jq -r --arg s "$1" '.scope | split(" ") | index($s) != null' <<<"$claims"; }

# --- Claude via CIMD ---
signin claude "$CLAUDE_ID" "$CLAUDE_REDIRECT" "$RESOURCE" "openid compass.plans.read"
check "claude: consent screen" "$consent" yes
check "claude: aud is the MCP resource" "$(jq -c .aud <<<"$claims")" "\"$RESOURCE\""
check "claude: compass.plans.read granted" "$(has_scope compass.plans.read)" true
err=$(curl -s "$R/protocol/openid-connect/token" -d grant_type=refresh_token --data-urlencode "client_id=$CLAUDE_ID" \
  --data-urlencode "refresh_token=$(jq -r .refresh_token <<<"$tok")" --data-urlencode "resource=https://evil.example.com/mcp" | jq -r .error)
check "claude: unknown resource on refresh -> invalid_target" "$err" invalid_target

# --- ChatGPT: pre-registered public client, resource indicator via dtu-compass-mcp's resource_url ---
signin chatgpt dtu-compass-chatgpt https://chatgpt.com/connector_platform_oauth_redirect "$RESOURCE" "openid compass.plans.write"
check "chatgpt: consent screen" "$consent" yes
check "chatgpt: aud is the MCP resource" "$(jq -c .aud <<<"$claims")" "\"$RESOURCE\""
check "chatgpt: compass.plans.write granted" "$(has_scope compass.plans.write)" true
check "chatgpt: no roles in its token" "$(jq -c '[.realm_access, .resource_access, .groups]' <<<"$claims")" '[null,null,null]'
no_pkce dtu-compass-chatgpt https://chatgpt.com/connector_platform_oauth_redirect chatgpt

# --- web: confidential client, aud dtu-compass-api, groups limited to compass-admin ---
gid=$(admin "$KC_URL/admin/realms/$REALM/groups" -G -d search=compass-admin | jq -r '.[] | select(.name=="compass-admin") | .id')
admin -X PUT "$KC_URL/admin/realms/$REALM/users/$uid/groups/$gid"
web_id=$(admin "$KC_URL/admin/realms/$REALM/clients" -G -d clientId=dtu-compass-web | jq -r '.[0].id')
web_secret=$(admin "$KC_URL/admin/realms/$REALM/clients/$web_id/client-secret" | jq -r .value)
signin web dtu-compass-web "$COMPASS_URL/api/auth/callback" "" openid "$web_secret"
check "web: no consent screen" "$consent" no
check "web: aud includes dtu-compass-api" "$(jq -r '[.aud] | flatten | index("dtu-compass-api") != null' <<<"$claims")" true
# The ID token names the client only: Compass refuses any non-api token whose aud includes the api.
idp=$(jq -r '.id_token // empty' <<<"$tok" | cut -d. -f2 | tr '_-' '/+')
while [ $((${#idp} % 4)) -ne 0 ]; do idp="$idp="; done
check "web: ID token aud is only dtu-compass-web" "$(base64 -d <<<"$idp" | jq -c '[.aud] | flatten')" '["dtu-compass-web"]'
check "web: groups is exactly [compass-admin]" "$(jq -c .groups <<<"$claims")" '["compass-admin"]'
check "web: access token lives 5 min" "$(jq '.exp - .iat' <<<"$claims")" 300

no_pkce "$CLAUDE_ID" "$CLAUDE_REDIRECT" "claude (registered)"

created=$(admin "$KC_URL/admin/realms/$REALM/clients" -G --data-urlencode "clientId=$CLAUDE_ID" | jq -c '.[0] | {consentRequired, publicClient}')
check "CIMD client is public with consent required" "$created" '{"consentRequired":true,"publicClient":true}'

admin -X DELETE "$KC_URL/admin/realms/$REALM/users/$uid"

# --- email-first sign-up wiring (ADR-002; the flows themselves run in e2e/ with Playwright) ---
A="$KC_URL/admin/realms/$REALM"
check "sign-up: registration flow is tc-registration" "$(admin "$A" | jq -r .registrationFlow)" tc-registration
check "sign-up: the provider's step is the flow's only execution" \
  "$(admin "$A/authentication/flows/tc-registration/executions" | jq -c '[.[] | "\(.requirement) \(.providerId)"]')" \
  '["REQUIRED tc-signup-email-code"]'
check "sign-up: required actions enabled" \
  "$(admin "$A/authentication/required-actions" | jq -c '[.[] | select(.enabled and (.alias | IN("tc-app-opt-in", "tc-offer-passkey", "webauthn-register-passwordless"))) | .alias] | sort')" \
  '["tc-app-opt-in","tc-offer-passkey","webauthn-register-passwordless"]'
# The opt-in question only on council web apps: never on agent clients (ChatGPT, CIMD-created Claude).
council_app() { admin "$A/clients" -G --data-urlencode "clientId=$1" | jq -r '.[0].attributes["tc.council-app"] // "unset"'; }
check "opt-in: dtu-compass-web is a council app" "$(council_app dtu-compass-web)" true
check "opt-in: chatgpt is not" "$(council_app dtu-compass-chatgpt)" unset
check "opt-in: claude (CIMD) is not" "$(council_app "$CLAUDE_ID")" unset
check "profile: tc.apps user-editable, tc.passkey-offered admin-only" \
  "$(admin "$A/users/profile" | jq -c '[.attributes[] | select(.name | startswith("tc.")) | [.name, .permissions.edit]]')" \
  '[["tc.apps",["admin","user"]],["tc.passkey-offered",["admin"]]]'

# --- Microsoft broker (test realm; CI turns it on with fake ids): every Microsoft sign-in runs the
# browser flow's OTP subflows, so admins can't skip OTP. Structure only: CI can't sign in to Microsoft.
T="$KC_URL/admin/realms/turing-council-test"
otp_shape() { # FLOW_ALIAS SKIP -> JSON list of [level, requirement, step, role-condition config]
  local e cfg c
  admin "$T/authentication/flows/$(jq -rn --arg a "$1" '$a|@uri')/executions" | jq -c --argjson n "$2" '.[$n:][]' |
    while read -r e; do
      c=null
      cfg=$(jq -r '.authenticationConfig // empty' <<<"$e")
      [ -n "$cfg" ] && c=$(admin "$T/authentication/config/$cfg" | jq -c '[.config.condUserRole, .config.negate]')
      jq -c --argjson c "$c" '[.level, .requirement,
        (if .authenticationFlow then (.displayName | sub("^.* (?<r>[a-z]+ otp)$"; "\(.r)")) else .providerId end), $c]' <<<"$e"
    done | jq -sc .
}
if ms=$(admin "$T/identity-provider/instances/microsoft" 2>/dev/null); then
  check "microsoft: first-login flow" "$(jq -r .firstBrokerLoginFlowAlias <<<"$ms")" microsoft-first-login
  check "microsoft: post-login flow" "$(jq -r .postBrokerLoginFlowAlias <<<"$ms")" microsoft-post-login
  check "microsoft: prompt not fixed (the client's prompt=login reaches Microsoft)" "$(jq -r '.config.prompt // ""' <<<"$ms")" ""
  browser=$(otp_shape "browser-admin-otp forms" 1) # after the password form
  post=$(otp_shape microsoft-post-login 1)         # after allow-access
  check "microsoft: post-login OTP subflows equal the browser flow's" "$post" "$browser"
  check "microsoft: admin role always needs OTP" \
    "$(jq 'any(.[]; .[2] == "conditional-user-role" and .[3] == ["admin", "false"])' <<<"$post")" true
  check "microsoft: post-login starts with allow-access" \
    "$(admin "$T/authentication/flows/microsoft-post-login/executions" | jq -r '.[0] | "\(.requirement) \(.providerId)"')" \
    "REQUIRED allow-access-authenticator"
elif [ -n "${TF_VAR_microsoft_test_client_id:-}" ]; then
  fail "microsoft: broker configured (TF_VAR_microsoft_test_client_id set) but not readable in turing-council-test"
else
  echo "skip - no Microsoft broker in turing-council-test"
fi

if [ "$fails" != 0 ]; then
  echo "$fails check(s) failed" >&2
  exit 1
fi
echo "all checks passed"
