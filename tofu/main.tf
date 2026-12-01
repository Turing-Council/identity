# Proves the provider can authenticate (through Access in prod) on every plan.
data "keycloak_realm" "master" {
  realm = "master"
}

locals {
  # study#30: DTU staff and students only.
  dtu_email_pattern = "(?i)^[^@\\s]+@(student\\.)?dtu\\.dk$"

  smtp = var.smtp_user == "" ? null : {
    host             = "smtp-relay.brevo.com"
    port             = 587
    from             = var.smtp_from
    user             = var.smtp_user
    password_version = var.smtp_password_version
  }
}

module "prod" {
  source        = "./modules/realm"
  realm         = "turing-council"
  display_name  = "Turing Council"
  email_pattern = local.dtu_email_pattern
  smtp          = local.smtp
  smtp_password = var.smtp_password

  mcp_resource_urls = ["${var.compass_url}/mcp"]
  optional_scopes   = module.compass_prod.plan_scopes
}

module "test" {
  source        = "./modules/realm"
  realm         = "turing-council-test"
  display_name  = "Turing Council (test)"
  email_pattern = local.dtu_email_pattern
  smtp          = local.smtp
  smtp_password = var.smtp_password

  mcp_resource_urls = ["${var.compass_test_url}/mcp"]
  optional_scopes   = module.compass_test.plan_scopes
}

module "compass_prod" {
  source                 = "./modules/compass"
  realm_id               = module.prod.realm_id
  compass_admin_group_id = module.prod.compass_admin_group_id
  url                    = var.compass_url
  web_client_secret      = var.compass_web_client_secret
  # Empty from an unset Actions variable means "no fixed secret".
  web_client_secret_version = var.compass_web_client_secret_version == "" ? null : var.compass_web_client_secret_version
  chatgpt_redirects         = var.chatgpt_redirect_uris
}

module "compass_test" {
  source                 = "./modules/compass"
  realm_id               = module.test.realm_id
  compass_admin_group_id = module.test.compass_admin_group_id
  url                    = var.compass_test_url
  dev_redirects          = true
  chatgpt_redirects      = var.chatgpt_redirect_uris
}
