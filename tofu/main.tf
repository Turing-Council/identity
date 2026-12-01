# Proves the provider can authenticate (through Access in prod) on every plan.
data "keycloak_realm" "master" {
  realm = "master"
}

locals {
  mcp_resource_urls = [var.compass_mcp_url, var.compass_test_mcp_url]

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

  mcp_resource_urls = local.mcp_resource_urls
}

module "test" {
  source        = "./modules/realm"
  realm         = "turing-council-test"
  display_name  = "Turing Council (test)"
  email_pattern = local.dtu_email_pattern
  smtp          = local.smtp
  smtp_password = var.smtp_password

  mcp_resource_urls = local.mcp_resource_urls
}
