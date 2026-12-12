resource "keycloak_realm" "this" {
  realm        = var.realm
  display_name = var.display_name
  enabled      = true

  # Council look (themes/turing-council). The account console is Keycloak's React app; its theme
  # only swaps the favicon.
  login_theme   = "turing-council"
  email_theme   = "turing-council"
  account_theme = "turing-council"

  attributes = {
    adminEventsExpiration = 30 * 24 * 3600
  }

  # Decision 4: self-registration with verified email; the domain check is the email validator below.
  registration_allowed     = true
  verify_email             = true
  login_with_email_allowed = true
  reset_password_allowed   = true
  # The email is the username, so nobody can take someone else's address as a username.
  registration_email_as_username = true
  password_policy                = "length(12) and maxLength(128) and notUsername and notEmail"

  # Decision 3.
  access_token_lifespan                = "5m"
  revoke_refresh_token                 = true
  refresh_token_max_reuse              = 0
  offline_session_idle_timeout         = "720h" # 30 d
  offline_session_max_lifespan_enabled = true
  offline_session_max_lifespan         = "4320h" # 180 d
  # Email verification / password reset links: Keycloak's 5 min default expires while students
  # look for the mail (it can land in spam). The link is single-use either way.
  action_token_generated_by_user_lifespan = "12h"

  # ADR-002 §1: passkey autofill in the combined username/password form (Keycloak 26.4+).
  # The provider sends its own defaults for every unset field of this block, so the two a passkey
  # needs are set explicitly: a discoverable credential with user verification.
  web_authn_passwordless_policy {
    passwordless_passkeys_enabled = true
    relying_party_entity_name     = var.display_name # shown in passkey prompts (provider default: "keycloak")
    discoverable_credential       = "required"
    user_verification_requirement = "required"
  }

  security_defenses {
    brute_force_detection {
      permanent_lockout = false
    }
  }

  dynamic "smtp_server" {
    for_each = var.smtp == null ? [] : [var.smtp]
    content {
      host              = smtp_server.value.host
      port              = smtp_server.value.port
      from              = smtp_server.value.from
      from_display_name = var.display_name
      # Replies reach a person, and a real reply-to helps the mail look less like spam.
      reply_to              = "contact@turingcouncil.com"
      reply_to_display_name = "Turing Council"
      starttls              = smtp_server.value.starttls
      auth {
        username            = smtp_server.value.user
        password_wo         = var.smtp_password
        password_wo_version = smtp_server.value.password_version
      }
    }
  }
}

resource "keycloak_realm_events" "this" {
  realm_id                     = keycloak_realm.this.id
  events_enabled               = true
  events_expiration            = 30 * 24 * 3600
  events_listeners             = ["jboss-logging"]
  admin_events_enabled         = true
  admin_events_details_enabled = true
}

resource "keycloak_group" "admins" {
  realm_id = keycloak_realm.this.id
  name     = "admins"
}

resource "keycloak_group" "compass_admin" {
  realm_id = keycloak_realm.this.id
  name     = "compass-admin"
}

# Flow conditions test roles, not groups, so group `admins` carries realm role `admin`.
resource "keycloak_role" "admin" {
  realm_id    = keycloak_realm.this.id
  name        = "admin"
  description = "Council admin; sign-in always requires OTP."
}

# Humans administer each council realm through this group (console /admin/<realm>/console/,
# behind Cloudflare Access and OTP). No humans live in master: the bootstrap service account
# is the break-glass there.
data "keycloak_openid_client" "realm_management" {
  realm_id  = keycloak_realm.this.id
  client_id = "realm-management"
}

data "keycloak_role" "realm_admin" {
  realm_id  = keycloak_realm.this.id
  client_id = data.keycloak_openid_client.realm_management.id
  name      = "realm-admin"
}

resource "keycloak_group_roles" "admins" {
  realm_id = keycloak_realm.this.id
  group_id = keycloak_group.admins.id
  role_ids = [keycloak_role.admin.id, data.keycloak_role.realm_admin.id]
}

# Account-console self-deletion: the required action plus account/delete-account for every user.
resource "keycloak_required_action" "delete_account" {
  realm_id = keycloak_realm.this.id
  alias    = "delete_account"
  enabled  = true
}

# ADR-002 (providers/tc-signup): the per-app question, the passkey offer after sign-up, and
# Keycloak's passkey registration the offer hands over to. None is a default action: the sign-up
# step adds the offer to new users, and the opt-in asks only when `tc.apps` lacks the client.
resource "keycloak_required_action" "signup" {
  for_each = toset(["tc-app-opt-in", "tc-offer-passkey", "webauthn-register-passwordless"])
  realm_id = keycloak_realm.this.id
  alias    = each.key
  enabled  = true
}

resource "keycloak_default_roles" "this" {
  realm_id = keycloak_realm.this.id
  default_roles = [
    "offline_access",
    "uma_authorization",
    "account/view-profile",
    "account/manage-account",
    "account/delete-account",
  ]
}

# Keycloak's default user profile, plus the DTU email pattern.
resource "keycloak_realm_user_profile" "this" {
  realm_id = keycloak_realm.this.id

  attribute {
    name         = "username"
    display_name = "$${username}"
    validator {
      name   = "length"
      config = { min = "3", max = "255" }
    }
    validator { name = "username-prohibited-characters" }
    validator { name = "up-username-not-idn-homograph" }
    permissions {
      view = ["admin", "user"]
      edit = ["admin", "user"]
    }
  }

  attribute {
    name               = "email"
    display_name       = "$${email}"
    required_for_roles = ["user"]
    validator { name = "email" }
    validator {
      name   = "length"
      config = { max = "255" }
    }
    validator {
      name = "pattern"
      config = {
        pattern       = var.email_pattern
        error-message = "Use your DTU email address (@dtu.dk or @student.dtu.dk)."
      }
    }
    permissions {
      view = ["admin", "user"]
      edit = ["admin", "user"]
    }
  }

  dynamic "attribute" {
    for_each = ["firstName", "lastName"]
    content {
      name         = attribute.value
      display_name = "$${${attribute.value}}"
      # ADR-002 §1: last name optional. Validators still run on a non-empty value.
      required_for_roles = attribute.value == "firstName" ? ["user"] : []
      validator {
        name   = "length"
        config = { max = "255" }
      }
      validator { name = "person-name-prohibited-characters" }
      permissions {
        view = ["admin", "user"]
        edit = ["admin", "user"]
      }
    }
  }

  # ADR-002 §4: the apps this account may be used in; none = all apps. Students change it in the
  # account console.
  attribute {
    name         = "tc.apps"
    display_name = "Apps using this account"
    multi_valued = true
    validator {
      name   = "multivalued"
      config = { max = "20" }
    }
    validator {
      name   = "length"
      config = { max = "255" }
    }
    permissions {
      view = ["admin", "user"]
      edit = ["admin", "user"]
    }
  }

  # Set by tc-offer-passkey once the student has answered; never shown to them.
  attribute {
    name = "tc.passkey-offered"
    permissions {
      view = ["admin"]
      edit = ["admin"]
    }
  }

  group {
    name                = "user-metadata"
    display_header      = "User metadata"
    display_description = "Attributes, which refer to user metadata"
  }
}

# Realm-wide scope assignments: Keycloak's built-ins plus the apps' optional scopes, so clients
# that CIMD registers (Claude) can ask for them. Only affects clients created afterwards.
resource "keycloak_client_scope_assignments" "realm" {
  realm_id       = keycloak_realm.this.id
  default_scopes = ["role_list", "saml_organization", "AuthnContextClassRef", "profile", "email", "roles", "web-origins", "acr", "basic"]
  optional_scopes = concat(
    ["offline_access", "address", "phone", "microprofile-jwt", "organization"],
    var.optional_scopes,
  )
}
