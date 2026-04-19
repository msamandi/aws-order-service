output "role_arn" {
  value = aws_iam_role.order_service.arn
}

output "role_name" {
  value = aws_iam_role.order_service.name
}

output "instance_profile_arn" {
  value = aws_iam_instance_profile.order_service.arn
}

# Role ARN for the outbox publisher Lambda — passed into the lambda module.
output "lambda_role_arn" {
  description = "IAM role ARN for the outbox publisher Lambda"
  value       = aws_iam_role.outbox_lambda.arn
}
