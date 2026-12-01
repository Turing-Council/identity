output "web_client_secret" {
  description = "Generated secret; null when it is set write-only from COMPASS_WEB_CLIENT_SECRET."
  value       = var.web_client_secret_version == null ? keycloak_openid_client.web.client_secret : null
  sensitive   = true
}

output "plan_scopes" {
  value = local.plan_scopes
}
