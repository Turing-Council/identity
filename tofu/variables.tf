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
