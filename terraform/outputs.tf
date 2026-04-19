output "dynamodb_table_name" {
  description = "DynamoDB table name"
  value       = module.dynamodb.table_name
}

output "dynamodb_table_arn" {
  description = "DynamoDB table ARN"
  value       = module.dynamodb.table_arn
}

output "sqs_queue_url" {
  description = "SQS queue URL"
  value       = module.sqs.queue_url
}

output "sqs_queue_arn" {
  description = "SQS queue ARN"
  value       = module.sqs.queue_arn
}

output "sqs_dlq_url" {
  description = "SQS dead-letter queue URL"
  value       = module.sqs.dlq_url
}

output "sns_topic_arn" {
  description = "SNS topic ARN"
  value       = module.sns.topic_arn
}

output "iam_role_arn" {
  description = "IAM role ARN for the order service"
  value       = module.iam.role_arn
}

output "outbox_table_name" {
  description = "DynamoDB outbox-events table name"
  value       = module.outbox_dynamodb.table_name
}

output "outbox_stream_arn" {
  description = "DynamoDB Streams ARN for the outbox-events table"
  value       = module.outbox_dynamodb.stream_arn
}

output "lambda_function_name" {
  description = "Outbox publisher Lambda function name"
  value       = module.lambda.function_name
}

output "lambda_dlq_url" {
  description = "URL of the SQS DLQ for failed Lambda batches"
  value       = aws_sqs_queue.lambda_dlq.url
}

output "app_env_vars" {
  description = "Environment variables to inject into the application"
  value = {
    ORDERS_TABLE_NAME        = module.dynamodb.table_name
    OUTBOX_EVENTS_TABLE_NAME = module.outbox_dynamodb.table_name
    ORDERS_QUEUE_NAME        = module.sqs.queue_name
    ORDERS_TOPIC_ARN         = module.sns.topic_arn
    AWS_REGION               = var.aws_region
  }
  sensitive = false
}

# ─── ECS / ALB / ECR ─────────────────────────────────────────────────────────
#
# Surfaced here so CI and operators can resolve deploy targets via
# `terraform output -json` without knowing module internals.

output "ecr_repository_url" {
  description = "ECR image repository URL — docker push goes here (use git SHA as the tag)"
  value       = aws_ecr_repository.app.repository_url
}

output "ecr_repository_name" {
  description = "ECR repository name (short form, no registry prefix)"
  value       = aws_ecr_repository.app.name
}

output "ecs_cluster_name" {
  description = "ECS cluster name — pass to `aws ecs update-service --cluster`"
  value       = module.ecs.cluster_name
}

output "ecs_service_name" {
  description = "ECS service name — pass to `aws ecs update-service --service`"
  value       = module.ecs.service_name
}

output "ecs_task_family" {
  description = "Task definition family name (stable across revisions)"
  value       = module.ecs.task_definition_family
}

output "ecs_execution_role_arn" {
  description = "ECS task execution role ARN (ECR pull + CW Logs)"
  value       = module.ecs.execution_role_arn
}

output "alb_dns_name" {
  description = "ALB DNS name — point a Route 53 alias record at this"
  value       = module.ecs.alb_dns_name
}

output "alb_zone_id" {
  description = "ALB hosted zone ID (needed for Route 53 alias records)"
  value       = module.ecs.alb_zone_id
}

output "alb_url" {
  description = "Public URL of the service (HTTP; HTTPS if ACM cert was supplied)"
  value       = "http://${module.ecs.alb_dns_name}"
}

output "cloudwatch_log_group" {
  description = "CloudWatch Logs log group carrying container stdout/stderr"
  value       = module.ecs.log_group_name
}
