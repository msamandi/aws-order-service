###############################################################################
# Bootstrap outputs
###############################################################################

output "gha_deploy_role_arn" {
  description = "Paste this into the GitHub repo secret AWS_DEPLOY_ROLE_ARN."
  value       = aws_iam_role.gha_deploy.arn
}

output "gha_deploy_role_name" {
  description = "IAM role name — useful for CloudTrail / IAM Access Analyzer filters."
  value       = aws_iam_role.gha_deploy.name
}

output "github_oidc_provider_arn" {
  description = "ARN of the GitHub OIDC provider this stack is using (created or pre-existing)."
  value       = local.oidc_provider_arn
}
