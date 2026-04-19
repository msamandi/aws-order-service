variable "aws_region" {
  description = "AWS region to deploy into"
  type        = string
  default     = "eu-west-2"
}

variable "environment" {
  description = "Deployment environment"
  type        = string
  default     = "dev"

  validation {
    condition     = contains(["dev", "staging", "prod"], var.environment)
    error_message = "environment must be one of: dev, staging, prod"
  }
}

variable "project_name" {
  description = "Base name used when naming resources"
  type        = string
  default     = "order-service"
}

variable "dynamodb_billing_mode" {
  description = "DynamoDB billing mode"
  type        = string
  default     = "PAY_PER_REQUEST"
}

variable "sqs_visibility_timeout" {
  description = "SQS visibility timeout in seconds"
  type        = number
  default     = 60
}

variable "sqs_max_receive_count" {
  description = "Number of retries before message goes to DLQ"
  type        = number
  default     = 3
}

variable "tags" {
  description = "Additional tags applied to all resources"
  type        = map(string)
  default     = {}
}

variable "dev_user_arns" {
  description = "IAM user ARNs allowed to assume the order-service role locally (dev only)"
  type        = list(string)
  default     = []
}

# ─── ECS Fargate ──────────────────────────────────────────────────────────────

variable "vpc_id" {
  description = "VPC ID for ALB + Fargate tasks. Leave empty to use the account's default VPC."
  type        = string
  default     = ""
}

variable "public_subnet_ids" {
  description = "Public subnet IDs for the ALB (need >= 2 across AZs). Empty = default VPC subnets."
  type        = list(string)
  default     = []
}

variable "task_subnet_ids" {
  description = "Subnet IDs where Fargate tasks run. Empty = default VPC subnets. Use private subnets with NAT in prod."
  type        = list(string)
  default     = []
}

variable "ecs_assign_public_ip" {
  description = "Assign public IP to Fargate tasks. True when running in public subnets (no NAT), false in private subnets with NAT."
  type        = bool
  default     = true
}

variable "ecs_image_tag" {
  description = "Image tag to deploy. CI overrides this with the git SHA; defaults to 'latest' for bootstrap only."
  type        = string
  default     = "latest"
}

variable "ecs_task_cpu" {
  description = "Fargate task CPU units"
  type        = number
  default     = 512
}

variable "ecs_task_memory" {
  description = "Fargate task memory (MiB)"
  type        = number
  default     = 1024
}

variable "ecs_desired_count" {
  description = "Number of task replicas. Ignored after initial apply (CI drives this via --desired-count)."
  type        = number
  default     = 1
}

variable "ecs_enable_autoscaling" {
  description = "Enable Application Auto Scaling target + CPU target-tracking policy"
  type        = bool
  default     = false
}

variable "ecs_autoscaling_min" {
  description = "Autoscaling minimum task count"
  type        = number
  default     = 1
}

variable "ecs_autoscaling_max" {
  description = "Autoscaling maximum task count"
  type        = number
  default     = 4
}

variable "ecs_autoscaling_cpu_target" {
  description = "Target CPU utilization percentage for autoscaling"
  type        = number
  default     = 60
}

variable "ecs_acm_certificate_arn" {
  description = "ACM certificate ARN for HTTPS on 443. Leave empty for HTTP-only (dev)."
  type        = string
  default     = ""
}
