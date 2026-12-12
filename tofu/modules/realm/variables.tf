variable "realm" {
  description = "Realm name."
  type        = string
}

variable "display_name" {
  description = "Name on the login page."
  type        = string
}

variable "email_pattern" {
  description = "Java regex every user's email must match (registration, profile and admin edits)."
  type        = string
}

variable "smtp" {
  description = "Brevo SMTP sender; null leaves the realm without mail (CI)."
  type = object({
    host             = string
    port             = number
    starttls         = bool
    from             = string
    user             = string
    password_version = string
  })
  default = null
}

variable "smtp_password" {
  description = "SMTP password; write-only, never stored in state or plans."
  type        = string
  default     = null
  sensitive   = true
  ephemeral   = true
}

variable "mcp_resource_urls" {
  description = "RFC 8707 resource values MCP clients may request tokens for."
  type        = list(string)
}

variable "optional_scopes" {
  description = "App client scopes added to the realm's optional scopes (CIMD-registered clients get these)."
  type        = list(string)
  default     = []
}

variable "microsoft" {
  description = "Microsoft (Entra ID) broker: DTU's tenant id and the Entra app's client id. null = no Microsoft sign-in."
  type = object({
    tenant_id = string
    client_id = string
  })
  default = null
}

variable "microsoft_client_secret" {
  description = "Entra app client secret (kept in the encrypted state: the provider has no write-only field for it)."
  type        = string
  default     = null
  sensitive   = true
}

variable "signup_daily_cap" {
  description = "Sign-up emails (code or \"already registered\") per realm per UTC day; above it sign-up shows \"busy\"."
  type        = number
  default     = 300
}
