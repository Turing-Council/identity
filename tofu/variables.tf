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
  description = "Brevo SMTP login; empty = no mail (CI)."
  type        = string
  default     = ""
}

variable "smtp_from" {
  description = "Sender address (a Brevo-verified council address)."
  type        = string
  default     = ""
}

variable "smtp_password" {
  description = "Brevo SMTP key (secret BREVO_SMTP_KEY). Write-only: never in state or plans."
  type        = string
  default     = null
  sensitive   = true
  ephemeral   = true
}

variable "smtp_password_version" {
  description = "Bump to push a new SMTP key; Keycloak only receives the key when this changes."
  type        = string
  default     = "1"
}

variable "compass_mcp_url" {
  description = "Production Compass MCP endpoint (RFC 8707 resource)."
  type        = string
  default     = "https://compass.turingcouncil.com/mcp"
}

variable "compass_test_mcp_url" {
  description = "Test Compass MCP endpoint. Placeholder host until a Compass test deployment exists."
  type        = string
  default     = "https://compass-test.turingcouncil.com/mcp"
}
