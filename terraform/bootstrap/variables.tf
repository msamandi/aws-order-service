###############################################################################
# Bootstrap variables
###############################################################################

variable "aws_region" {
  description = "AWS region — must match the region the main stack deploys into."
  type        = string
  default     = "eu-west-2"
}

variable "project_name" {
  description = "Project prefix used in every resource name (matches the main stack)."
  type        = string
  default     = "order-service"
}

variable "environments" {
  description = <<-EOT
    Environments the gha-deploy-role is permitted to push to. Also used to
    build the ECR repo ARN list and the PassRole resource list so the role
    only has access to this project's task/execution roles.
  EOT
  type        = list(string)
  default     = ["dev", "staging", "prod"]
}

variable "github_org" {
  description = <<-EOT
    GitHub organisation (or user) that owns the repo. The role's trust policy
    pins sts:AssumeRoleWithWebIdentity to repo:$${github_org}/$${github_repo}:*,
    so getting this wrong means GitHub Actions cannot assume the role.
  EOT
  type        = string
}

variable "github_repo" {
  description = "GitHub repository name (default matches this repo)."
  type        = string
  default     = "aws-order-service"
}

variable "role_name" {
  description = "Name of the IAM role that GitHub Actions assumes via OIDC."
  type        = string
  default     = "gha-deploy-role"
}

variable "create_oidc_provider" {
  description = <<-EOT
    AWS only allows one OIDC provider per issuer URL per account. Set this
    to false if an aws_iam_openid_connect_provider for
    token.actions.githubusercontent.com already exists in this account; then
    also set existing_oidc_provider_arn so the trust policy can reference it.
  EOT
  type        = bool
  default     = true
}

variable "existing_oidc_provider_arn" {
  description = "ARN of a pre-existing GitHub OIDC provider (only used when create_oidc_provider = false)."
  type        = string
  default     = ""
}
