output "web_client_secret" {
  value     = keycloak_openid_client.web.client_secret
  sensitive = true
}
