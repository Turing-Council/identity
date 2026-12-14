variable "state_passphrase" {
  description = "OpenTofu state encryption passphrase (TF_VAR_state_passphrase), at least 16 characters."
  type        = string
  sensitive   = true
}

variable "keycloak_url" {
  description = "Keycloak base URL."
  type        = string
  default     = "https://id.turingcouncil.com"
}

variable "cf_access_client_id" {
  description = "Cloudflare Access service token id; empty when Keycloak is not behind Access (CI's ephemeral Keycloak)."
  type        = string
  default     = ""
}

variable "cf_access_client_secret" {
  description = "Cloudflare Access service token secret."
  type        = string
  default     = ""
  sensitive   = true
}

variable "smtp_user" {
  description = "SMTP login (variable SMTP_USER); empty = no mail (CI)."
  type        = string
  default     = ""
}

variable "smtp_host" {
  description = "SMTP server (variable SMTP_HOST); CI points it at Mailpit (compose.ci.yml)."
  type        = string
  default     = "smtp-relay.brevo.com"
}

variable "smtp_port" {
  description = "SMTP port (variable SMTP_PORT; 587 = STARTTLS)."
  type        = number
  default     = 587
}

variable "smtp_starttls" {
  description = "STARTTLS (required by Keycloak when on). Off only for CI's Mailpit, which has no TLS."
  type        = bool
  default     = true
}

variable "smtp_from" {
  description = "Sender address (variable SMTP_FROM), verified with the SMTP provider."
  type        = string
  default     = ""
}

variable "smtp_password" {
  description = "SMTP password (secret SMTP_PASSWORD). Write-only: never in state or plans."
  type        = string
  default     = null
  sensitive   = true
  ephemeral   = true
}

variable "smtp_password_version" {
  description = "Bump (variable SMTP_PASSWORD_VERSION) to push a new SMTP password; Keycloak only receives it when this changes."
  type        = string
  default     = "1"
}

variable "compass_url" {
  description = "Production DTU Compass origin; the MCP resource is <origin>/mcp."
  type        = string
  default     = "https://compass.turingcouncil.com"
}

variable "compass_test_url" {
  description = "Test DTU Compass origin. Placeholder host until a Compass test deployment exists."
  type        = string
  default     = "https://compass-test.turingcouncil.com"
}

variable "compass_web_client_secret" {
  description = "dtu-compass-web secret (COMPASS_WEB_CLIENT_SECRET), write-only. Unset: Keycloak generates one, kept in the encrypted state."
  type        = string
  default     = null
  sensitive   = true
  ephemeral   = true
}

variable "compass_web_client_secret_version" {
  description = "Required with compass_web_client_secret (vars.COMPASS_WEB_CLIENT_SECRET_VERSION); bump to push a new secret."
  type        = string
  default     = ""
}

variable "chatgpt_redirect_uris" {
  description = "ChatGPT connector redirect URIs."
  type        = list(string)
  # Stable URI, used because Keycloak sends the RFC 9207 iss parameter;
  # source: https://developers.openai.com/apps-sdk/build/auth ("Redirect URL", read 01/12/2026).
  default = ["https://chatgpt.com/connector_platform_oauth_redirect"]
}

# Microsoft sign-in (ADR-002 §3). Empty = off for that realm, so unset Actions variables/secrets
# leave it off. Each realm has its own Entra app (redirect only to its own broker).
variable "microsoft_tenant_id" {
  description = "DTU's Entra tenant id (vars.MICROSOFT_TENANT_ID); only DTU accounts can sign in."
  type        = string
  default     = ""
}

variable "microsoft_client_id" {
  description = "Production Entra app client id (vars.MICROSOFT_CLIENT_ID)."
  type        = string
  default     = ""
}

variable "microsoft_client_secret" {
  description = "Production Entra app secret (secrets.MICROSOFT_CLIENT_SECRET)."
  type        = string
  default     = ""
  sensitive   = true
}

variable "microsoft_test_client_id" {
  description = "Test-realm Entra app client id (vars.MICROSOFT_TEST_CLIENT_ID)."
  type        = string
  default     = ""
}

variable "microsoft_test_client_secret" {
  description = "Test-realm Entra app secret (secrets.MICROSOFT_TEST_CLIENT_SECRET)."
  type        = string
  default     = ""
  sensitive   = true
}
