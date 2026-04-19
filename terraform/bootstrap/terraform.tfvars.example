# ─── Bootstrap stack tfvars ───────────────────────────────────────────────────
# Copy to terraform.tfvars and fill in real values, then `terraform apply`
# from this directory. Do NOT commit the filled-in terraform.tfvars.

# REQUIRED: the GitHub org (or user) that owns the repo.
# e.g. "med-sam" for a personal repo, or "my-company" for an org repo.
github_org  = "CHANGE_ME"

# Defaults below match the main stack; override only if you rename things.
github_repo   = "aws-order-service"
project_name  = "order-service"
aws_region    = "eu-west-2"
environments  = ["dev", "staging", "prod"]
role_name     = "gha-deploy-role"

# If a GitHub OIDC provider already exists in this AWS account (from another
# project), flip these two so Terraform reuses it instead of failing on a
# duplicate-provider error.
#
# create_oidc_provider       = false
# existing_oidc_provider_arn = "arn:aws:iam::401165073653:oidc-provider/token.actions.githubusercontent.com"
