# Auth: client credentials of the bootstrap service-account client in the master realm,
# from KEYCLOAK_CLIENT_ID / KEYCLOAK_CLIENT_SECRET.
provider "keycloak" {
  url = var.keycloak_url

  # Cloudflare Access service token; the provider sends these on the token request too.
  additional_headers = var.cf_access_client_id == "" ? {} : {
    "CF-Access-Client-Id"     = var.cf_access_client_id
    "CF-Access-Client-Secret" = var.cf_access_client_secret
  }
}
