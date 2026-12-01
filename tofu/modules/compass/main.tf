locals {
  # Keycloak's built-in defaults for an OpenID Connect client.
  client_default_scopes = ["profile", "email", "roles", "web-origins", "acr", "basic"]
  plan_scopes           = [for s in keycloak_openid_client_scope.plans : s.name]
  mcp_url               = "${var.url}/mcp"
  web_bases             = concat([var.url], var.dev_redirects ? ["http://localhost:3000"] : [])
}

# --- scopes ---

resource "keycloak_openid_client_scope" "plans" {
  for_each = {
    read  = "Read your DTU Compass study plans"
    write = "Change your DTU Compass study plans"
  }
  realm_id               = var.realm_id
  name                   = "compass.plans.${each.key}"
  consent_screen_text    = each.value
  include_in_token_scope = true
}

# MCP clients registered by CIMD (Claude) get the realm's optional scopes, so the Compass
# scopes must be among them.
# shortcut: this owns the realm-wide list; move it to the realm module when a second app needs realm scopes.
resource "keycloak_client_scope_assignments" "realm" {
  realm_id = var.realm_id
  # Keycloak's built-in realm defaults, unchanged.
  default_scopes = ["role_list", "saml_organization", "AuthnContextClassRef", "profile", "email", "roles", "web-origins", "acr", "basic"]
  optional_scopes = concat(
    ["offline_access", "address", "phone", "microprofile-jwt", "organization"],
    local.plan_scopes,
  )
}

# --- resource servers (no flows; audiences only) ---

resource "keycloak_openid_client" "api" {
  realm_id    = var.realm_id
  client_id   = "dtu-compass-api"
  name        = "DTU Compass API"
  access_type = "CONFIDENTIAL"
}

resource "keycloak_openid_client" "mcp" {
  realm_id    = var.realm_id
  client_id   = "dtu-compass-mcp"
  name        = "DTU Compass MCP"
  access_type = "CONFIDENTIAL"
  # RFC 8707: tokens requested with resource=<this URL> get it as their only aud.
  extra_config = {
    resource_url = local.mcp_url
  }
}

# --- web app (server-side sessions, code + PKCE) ---

resource "keycloak_openid_client" "web" {
  realm_id                        = var.realm_id
  client_id                       = "dtu-compass-web"
  name                            = "DTU Compass"
  access_type                     = "CONFIDENTIAL"
  client_secret                   = var.web_client_secret
  standard_flow_enabled           = true
  pkce_code_challenge_method      = "S256"
  valid_redirect_uris             = [for b in local.web_bases : "${b}/api/auth/callback"]
  valid_post_logout_redirect_uris = [for b in local.web_bases : "${b}/"]
  frontchannel_logout_enabled     = false # RP-initiated logout only
}

resource "keycloak_client_scope_assignments" "web" {
  realm_id        = var.realm_id
  client_id       = keycloak_openid_client.web.id
  default_scopes  = local.client_default_scopes
  optional_scopes = concat(["offline_access"], local.plan_scopes)
}

resource "keycloak_openid_audience_protocol_mapper" "web_api" {
  realm_id                 = var.realm_id
  client_id                = keycloak_openid_client.web.id
  name                     = "aud dtu-compass-api"
  included_client_audience = keycloak_openid_client.api.client_id
}

# `groups` claim limited to compass-admin: a client role of the web client, held by the
# realm group of the same name, mapped under the claim name `groups`.
resource "keycloak_role" "compass_admin" {
  realm_id  = var.realm_id
  client_id = keycloak_openid_client.web.id
  name      = "compass-admin"
}

resource "keycloak_group_roles" "compass_admin" {
  realm_id = var.realm_id
  group_id = var.compass_admin_group_id
  role_ids = [keycloak_role.compass_admin.id]
}

resource "keycloak_openid_user_client_role_protocol_mapper" "web_groups" {
  realm_id                    = var.realm_id
  client_id                   = keycloak_openid_client.web.id
  name                        = "groups"
  claim_name                  = "groups"
  multivalued                 = true
  client_id_for_role_mappings = keycloak_openid_client.web.client_id
}

# --- ChatGPT connector (pre-registered; ChatGPT's CIMD document is rejected by Keycloak) ---

# Public + PKCE: the client id is handed to every student, so a secret would not stay secret.
resource "keycloak_openid_client" "chatgpt" {
  realm_id                   = var.realm_id
  client_id                  = "dtu-compass-chatgpt"
  name                       = "ChatGPT (DTU Compass connector)"
  access_type                = "PUBLIC"
  standard_flow_enabled      = true
  pkce_code_challenge_method = "S256"
  valid_redirect_uris        = var.chatgpt_redirects
  consent_required           = true
}

resource "keycloak_client_scope_assignments" "chatgpt" {
  realm_id        = var.realm_id
  client_id       = keycloak_openid_client.chatgpt.id
  default_scopes  = local.client_default_scopes
  optional_scopes = concat(["offline_access"], local.plan_scopes)
}

resource "keycloak_openid_audience_protocol_mapper" "chatgpt_mcp" {
  realm_id                 = var.realm_id
  client_id                = keycloak_openid_client.chatgpt.id
  name                     = "aud dtu-compass-mcp"
  included_client_audience = keycloak_openid_client.mcp.client_id
}
