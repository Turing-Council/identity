# MCP clients register themselves by Client ID Metadata Document (CIMD).
# The policy condition decides which client_id URLs Keycloak will fetch at all: https on
# claude.ai only, so client_id URLs on loopback, private IPs or :9000 never cause a fetch
# (SSRF). Both realms run on the production server, so neither allows http or loopback here.
resource "keycloak_realm_client_policy_profile" "mcp" {
  realm_id    = keycloak_realm.this.id
  name        = "mcp-cimd"
  description = "MCP clients registered by Client ID Metadata Document"

  executor {
    name = "client-id-metadata-document"
    configuration = {
      cimd-allow-http-scheme = false
      # Also checked on redirect_uri: Claude Code and Desktop redirect to localhost.
      cimd-allow-permitted-domains       = jsonencode(["claude.ai", "localhost", "127.0.0.1"])
      cimd-restrict-same-domain          = false
      cimd-resource-indicator-allow-list = jsonencode(var.mcp_resource_urls)
      only-allow-confidential-client     = false
      # Claude's document lists the jwt-bearer grant; Keycloak drops it instead of rejecting Claude.
      accept-public-client-with-confidential-client-only-grant = true
    }
  }

  executor {
    name          = "consent-required"
    configuration = { auto-configure = true }
  }

  executor {
    name          = "pkce-enforcer"
    configuration = { auto-configure = true }
  }
}

resource "keycloak_realm_client_policy_profile_policy" "mcp" {
  realm_id    = keycloak_realm.this.id
  name        = "mcp-cimd"
  description = "Fetch client metadata only for https client_id URLs on claude.ai"
  profiles    = [keycloak_realm_client_policy_profile.mcp.name]

  condition {
    name = "client-id-uri"
    configuration = {
      is-negative-logic                     = false
      client-id-uri-scheme                  = jsonencode(["https"])
      client-id-uri-allow-permitted-domains = jsonencode(["claude.ai"])
    }
  }
}
