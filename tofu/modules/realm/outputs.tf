output "realm_id" {
  value = keycloak_realm.this.id
}

output "compass_admin_group_id" {
  value = keycloak_group.compass_admin.id
}
