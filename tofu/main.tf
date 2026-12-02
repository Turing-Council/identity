# Proves the provider can authenticate (through Access in prod) on every plan.
data "keycloak_realm" "master" {
  realm = "master"
}
