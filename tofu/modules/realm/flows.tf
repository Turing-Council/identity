# Browser flow = Keycloak's default (cookie, else kc_idp_hint redirect, else password + OTP if
# configured), except that
# holders of realm role `admin` always need OTP and are made to set it up on first sign-in.
resource "keycloak_authentication_flow" "browser" {
  realm_id = keycloak_realm.this.id
  alias    = "browser-admin-otp"
}

resource "keycloak_authentication_execution" "cookie" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.browser.alias
  authenticator     = "auth-cookie"
  requirement       = "ALTERNATIVE"
  priority          = 10
}

# Keeps kc_idp_hint working for the future DTU Entra ID / WAYF brokering.
resource "keycloak_authentication_execution" "idp_redirector" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.browser.alias
  authenticator     = "identity-provider-redirector"
  requirement       = "ALTERNATIVE"
  priority          = 15
}

resource "keycloak_authentication_subflow" "forms" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.browser.alias
  alias             = "browser-admin-otp forms"
  requirement       = "ALTERNATIVE"
  priority          = 20
}

resource "keycloak_authentication_execution" "password" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.forms.alias
  authenticator     = "auth-username-password-form"
  requirement       = "REQUIRED"
  priority          = 10
}

locals {
  # admin: role holders, OTP always. user: everyone else, OTP only once they set it up.
  otp_subflows = {
    admin = { priority = 20, negate = "false" }
    user  = { priority = 30, negate = "true" }
  }
}

resource "keycloak_authentication_subflow" "otp" {
  for_each          = local.otp_subflows
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.forms.alias
  alias             = "browser-admin-otp ${each.key} otp"
  requirement       = "CONDITIONAL"
  priority          = each.value.priority
}

resource "keycloak_authentication_execution" "otp_role" {
  for_each          = local.otp_subflows
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.otp[each.key].alias
  authenticator     = "conditional-user-role"
  requirement       = "REQUIRED"
  priority          = 10
}

resource "keycloak_authentication_execution_config" "otp_role" {
  for_each     = local.otp_subflows
  realm_id     = keycloak_realm.this.id
  execution_id = keycloak_authentication_execution.otp_role[each.key].id
  alias        = "${each.key}-otp-role"
  config = {
    condUserRole = keycloak_role.admin.name
    negate       = each.value.negate
  }
}

resource "keycloak_authentication_execution" "otp_configured" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.otp["user"].alias
  authenticator     = "conditional-user-configured"
  requirement       = "REQUIRED"
  priority          = 20
}

resource "keycloak_authentication_execution" "otp_form" {
  for_each          = local.otp_subflows
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_subflow.otp[each.key].alias
  authenticator     = "auth-otp-form"
  requirement       = "REQUIRED"
  priority          = 30
}

# No password grants in the council realms: admin-cli allows them by default, and they would
# skip the admin OTP above. (A flow, not an admin-cli setting: the provider's import = true
# only applies settings on the second apply.)
resource "keycloak_authentication_flow" "no_direct_grant" {
  realm_id = keycloak_realm.this.id
  alias    = "no-direct-grant"
}

resource "keycloak_authentication_execution" "deny" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.no_direct_grant.alias
  authenticator     = "deny-access-authenticator"
  requirement       = "REQUIRED"
}

# ADR-002 §1: email-first sign-up. The provider's step (providers/tc-signup) does every page
# (email, code or link, about you) and creates the verified user, so it is the only execution.
resource "keycloak_authentication_flow" "registration" {
  realm_id = keycloak_realm.this.id
  alias    = "tc-registration"
}

resource "keycloak_authentication_execution" "signup" {
  realm_id          = keycloak_realm.this.id
  parent_flow_alias = keycloak_authentication_flow.registration.alias
  authenticator     = "tc-signup-email-code"
  requirement       = "REQUIRED"
}

resource "keycloak_authentication_execution_config" "signup" {
  realm_id     = keycloak_realm.this.id
  execution_id = keycloak_authentication_execution.signup.id
  alias        = "tc-signup"
  # Sign-up emails per realm per UTC day (SMTP provider quota and sender reputation, ADR-002 §2).
  config = { dailyCap = tostring(var.signup_daily_cap) }
}

resource "keycloak_authentication_bindings" "this" {
  realm_id          = keycloak_realm.this.id
  browser_flow      = keycloak_authentication_flow.browser.alias
  registration_flow = keycloak_authentication_flow.registration.alias
  direct_grant_flow = keycloak_authentication_flow.no_direct_grant.alias

  # Bind only once the flow is complete.
  depends_on = [
    keycloak_authentication_execution.cookie,
    keycloak_authentication_execution.idp_redirector,
    keycloak_authentication_execution.password,
    keycloak_authentication_execution_config.otp_role,
    keycloak_authentication_execution.otp_configured,
    keycloak_authentication_execution.otp_form,
    keycloak_authentication_execution.deny,
    keycloak_authentication_execution_config.signup,
  ]
}
