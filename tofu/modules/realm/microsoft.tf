# ADR-002 §3: "Continue with Microsoft", DTU tenant only. Off (nothing created) while var.microsoft is null.
locals {
  microsoft      = var.microsoft == null ? {} : { on = true }
  microsoft_otps = var.microsoft == null ? {} : local.otp_subflows
}

# --- First sign-in with Microsoft: two alternatives, the first that succeeds wins ---
# 1. tc-idp-link-verified (our provider), before "About you" so it sees the email as Microsoft
#    returned it: an account with that email and emailVerified = true is linked; a never-verified one
#    with no password or linked IdP is deleted and falls through to 2 (fresh account); else falls through.
# 2. "About you" (review profile, no password field), then create the account, or, if an account
#    with that email exists (not verified, but with a password), ask its password once to link it.
# Known limit of 2 (Keycloak's default flow has it too): someone who knows an account's password can
# change the email in "About you" and link their own DTU Microsoft account to that account; the link
# survives a password reset. Admins still need OTP. Step 1 never sees an edited email.
resource "keycloak_authentication_flow" "microsoft_first" {
  for_each = local.microsoft
  realm_id = keycloak_realm.this.id
  alias    = "microsoft-first-login"
}

resource "keycloak_authentication_execution" "microsoft_link_verified" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.microsoft_first[each.key].alias
  authenticator     = "tc-idp-link-verified"
  requirement       = "ALTERNATIVE" # success ends the flow; attempted() moves on to "About you"
  priority          = 10
}

resource "keycloak_authentication_execution_config" "microsoft_link_verified" {
  for_each     = local.microsoft
  realm_id     = keycloak_realm.this.id
  execution_id = keycloak_authentication_execution.microsoft_link_verified[each.key].id
  alias        = "microsoft-link-verified"
  config = {
    idpAliases = "microsoft" # only DTU's tenant; another IdP added later never auto-links
    # A B2B guest in DTU's tenant keeps its own address: only DTU addresses link or replace.
    emailPattern = var.email_pattern
  }
}

resource "keycloak_authentication_subflow" "microsoft_create" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.microsoft_first[each.key].alias
  alias             = "microsoft-first-login create"
  requirement       = "ALTERNATIVE"
  priority          = 20
}

resource "keycloak_authentication_execution" "microsoft_review" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_create[each.key].alias
  authenticator     = "idp-review-profile"
  requirement       = "REQUIRED"
  priority          = 10
}

resource "keycloak_authentication_execution_config" "microsoft_review" {
  for_each     = local.microsoft
  realm_id     = keycloak_realm.this.id
  execution_id = keycloak_authentication_execution.microsoft_review[each.key].id
  alias        = "microsoft-review-profile"
  config = {
    # Always: new students see their Microsoft name and can edit it.
    "update.profile.on.first.login" = "on"
  }
}

resource "keycloak_authentication_subflow" "microsoft_create_or_link" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_create[each.key].alias
  alias             = "microsoft-first-login create or link"
  requirement       = "REQUIRED"
  priority          = 20
}

resource "keycloak_authentication_execution" "microsoft_create" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_create_or_link[each.key].alias
  authenticator     = "idp-create-user-if-unique"
  requirement       = "ALTERNATIVE"
  priority          = 10
}

resource "keycloak_authentication_execution" "microsoft_link" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_create_or_link[each.key].alias
  authenticator     = "idp-username-password-form"
  requirement       = "ALTERNATIVE"
  priority          = 20
}

# --- Every sign-in with Microsoft: the browser flow's OTP rule, so admins can't skip OTP ---
resource "keycloak_authentication_flow" "microsoft_post" {
  for_each = local.microsoft
  realm_id = keycloak_realm.this.id
  alias    = "microsoft-post-login"
}

# A flow whose only steps are conditions that don't apply ends unsuccessful, which would refuse
# every non-admin without OTP; this step makes it succeed for them.
resource "keycloak_authentication_execution" "microsoft_allow" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.microsoft_post[each.key].alias
  authenticator     = "allow-access-authenticator"
  requirement       = "REQUIRED"
  priority          = 10
}

# Same subflows as flows.tf (local.otp_subflows): admin role -> OTP always; others -> OTP if set up.
resource "keycloak_authentication_subflow" "microsoft_otp" {
  for_each          = local.microsoft_otps
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.microsoft_post["on"].alias
  alias             = "microsoft-post-login ${each.key} otp"
  requirement       = "CONDITIONAL"
  priority          = each.value.priority
}

resource "keycloak_authentication_execution" "microsoft_otp_role" {
  for_each          = local.microsoft_otps
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_otp[each.key].alias
  authenticator     = "conditional-user-role"
  requirement       = "REQUIRED"
  priority          = 10
}

resource "keycloak_authentication_execution_config" "microsoft_otp_role" {
  for_each     = local.microsoft_otps
  realm_id     = keycloak_realm.this.id
  execution_id = keycloak_authentication_execution.microsoft_otp_role[each.key].id
  alias        = "microsoft-${each.key}-otp-role"
  config = {
    condUserRole = keycloak_role.admin.name
    negate       = each.value.negate
  }
}

resource "keycloak_authentication_execution" "microsoft_otp_configured" {
  for_each          = local.microsoft
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_otp["user"].alias
  authenticator     = "conditional-user-configured"
  requirement       = "REQUIRED"
  priority          = 20
}

resource "keycloak_authentication_execution" "microsoft_otp_form" {
  for_each          = local.microsoft_otps
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.microsoft_otp[each.key].alias
  authenticator     = "auth-otp-form"
  requirement       = "REQUIRED"
  priority          = 30
}

resource "keycloak_oidc_microsoft_identity_provider" "this" {
  for_each      = local.microsoft
  realm         = keycloak_realm.this.id
  alias         = "microsoft"
  display_name  = "Microsoft"
  tenant_id     = var.microsoft.tenant_id # DTU only: Microsoft refuses accounts from other tenants
  client_id     = var.microsoft.client_id
  client_secret = var.microsoft_client_secret
  # Graph /me gives the profile; mail (UPN as fallback) still has to pass the DTU email validator.
  default_scopes     = "User.read"
  trust_email        = true
  store_token        = false # the provider defaults to true; nothing reads students' Microsoft tokens
  hide_on_login_page = false
  # `prompt` is left unset so Keycloak forwards the client's prompt=login to Microsoft.
  # Not expressible: Keycloak's microsoft provider (26.8.2) never forwards max_age (only the generic
  # OIDC provider has "pass max_age"), so a client that sends max_age without prompt=login can be
  # satisfied by a Microsoft session that is still open. Compass sends both.
  first_broker_login_flow_alias = keycloak_authentication_flow.microsoft_first[each.key].alias
  post_broker_login_flow_alias  = keycloak_authentication_flow.microsoft_post[each.key].alias

  lifecycle {
    precondition {
      condition     = nonsensitive(var.microsoft_client_secret != null && var.microsoft_client_secret != "")
      error_message = "Microsoft client id is set but its client secret is empty."
    }
  }

  # Enable sign-in only once both flows are complete.
  depends_on = [
    keycloak_authentication_execution_config.microsoft_link_verified,
    keycloak_authentication_execution_config.microsoft_review,
    keycloak_authentication_execution.microsoft_create,
    keycloak_authentication_execution.microsoft_link,
    keycloak_authentication_execution.microsoft_allow,
    keycloak_authentication_execution_config.microsoft_otp_role,
    keycloak_authentication_execution.microsoft_otp_configured,
    keycloak_authentication_execution.microsoft_otp_form,
  ]
}
