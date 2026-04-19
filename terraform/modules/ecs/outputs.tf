###############################################################################
# ECS module outputs
###############################################################################

output "cluster_name" {
  description = "ECS cluster name (use with `aws ecs update-service`)"
  value       = aws_ecs_cluster.this.name
}

output "cluster_arn" {
  description = "ECS cluster ARN"
  value       = aws_ecs_cluster.this.arn
}

output "service_name" {
  description = "ECS service name — CI passes this to --force-new-deployment"
  value       = aws_ecs_service.this.name
}

output "task_definition_arn" {
  description = "Current task definition ARN (updates on each apply)"
  value       = aws_ecs_task_definition.this.arn
}

output "task_definition_family" {
  description = "Task definition family (stable across revisions)"
  value       = aws_ecs_task_definition.this.family
}

output "alb_dns_name" {
  description = "Public DNS of the ALB — point a Route 53 record at this"
  value       = aws_lb.this.dns_name
}

output "alb_zone_id" {
  description = "ALB hosted zone ID — needed for Route 53 alias records"
  value       = aws_lb.this.zone_id
}

output "alb_arn" {
  description = "ALB ARN (for CloudWatch metrics, WAF associations, etc.)"
  value       = aws_lb.this.arn
}

output "target_group_arn" {
  description = "Target group ARN (referenced by CodeDeploy if blue/green is added later)"
  value       = aws_lb_target_group.this.arn
}

output "execution_role_arn" {
  description = "ECS task execution role ARN"
  value       = aws_iam_role.execution.arn
}

output "log_group_name" {
  description = "CloudWatch Logs log group for container stdout/stderr"
  value       = aws_cloudwatch_log_group.app.name
}

output "alb_security_group_id" {
  description = "Security group attached to the ALB"
  value       = aws_security_group.alb.id
}

output "tasks_security_group_id" {
  description = "Security group attached to Fargate tasks"
  value       = aws_security_group.tasks.id
}
