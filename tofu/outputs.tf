output "compass_web_client_secret" {
  description = "dtu-compass-web client secrets per realm (tofu output -json compass_web_client_secret)."
  value = {
    "turing-council"      = module.compass_prod.web_client_secret
    "turing-council-test" = module.compass_test.web_client_secret
  }
  sensitive = true
}
