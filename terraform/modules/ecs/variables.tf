###############################################################################
# ECS module inputs
###############################################################################

# ── Naming / tagging ─────────────────────────────────────────────────────────

variable "name_prefix" {
  description = "Prefix used for every resource this module creates (e.g. order-service-dev)"
  type        = string
}

variable "environment" {
  description = "Deployment environment (dev, staging, prod)"
  type        = string
}

variable "aws_region" {
  description = "AWS region — used to build the ECR image URI"
  type        = string
}

variable "tags" {
  description = "Additional tags applied to every resource"
  type        = map(string)
  default     = {}
}

# ── Networking ───────────────────────────────────────────────────────────────

variable "vpc_id" {
  description = "VPC ID where the ALB and ECS tasks run"
  type        = string
}

variable "public_subnet_ids" {
  description = "Public subnet IDs for the ALB (minimum 2 across AZs)"
  type        = list(string)

  validation {
    condition     = length(var.public_subnet_ids) >= 2
    error_message = "ALB requires at least two subnets in different AZs."
  }
}

variable "task_subnet_ids" {
  description = "Subnet IDs where Fargate tasks run. Public subnets work (with assign_public_ip=true); private subnets recommended for prod (requires NAT for ECR pulls)."
  type        = list(string)
}

variable "assign_public_ip" {
  description = "Whether to assign a public IP to each Fargate task. True if running in public subnets without NAT; false if in private subnets with NAT."
  type        = bool
  default     = true
}

# ── Container image ──────────────────────────────────────────────────────────

variable "container_image" {
  description = "Full ECR image URI including tag (e.g. 123456789012.dkr.ecr.eu-west-2.amazonaws.com/order-service:abc1234)"
  type        = string
}

variable "container_port" {
  description = "Port the Spring Boot app listens on inside the container"
  type        = number
  default     = 8080
}

# ── Task sizing ──────────────────────────────────────────────────────────────

variable "task_cpu" {
  description = "Fargate task CPU units (256, 512, 1024, 2048, 4096)"
  type        = number
  default     = 512
}

variable "task_memory" {
  description = "Fargate task memory in MiB (must be compatible with task_cpu — see AWS docs)"
  type        = number
  default     = 1024
}

variable "desired_count" {
  description = "How many task replicas to run"
  type        = number
  default     = 1
}

# ── Auto-scaling (optional) ──────────────────────────────────────────────────

variable "enable_autoscaling" {
  description = "Whether to register the ECS service with Application Auto Scaling"
  type        = bool
  default     = false
}

variable "autoscaling_min_capacity" {
  description = "Minimum number of tasks when autoscaling is enabled"
  type        = number
  default     = 1
}

variable "autoscaling_max_capacity" {
  description = "Maximum number of tasks when autoscaling is enabled"
  type        = number
  default     = 4
}

variable "autoscaling_cpu_target" {
  description = "Target CPU utilization (percent) for the target-tracking policy"
  type        = number
  default     = 60
}

# ── IAM ──────────────────────────────────────────────────────────────────────

variable "task_role_arn" {
  description = "IAM role ARN assumed by the container at runtime (app SDK calls). Reuse module.iam.role_arn."
  type        = string
}

# ── Application env vars ─────────────────────────────────────────────────────

variable "app_environment_variables" {
  description = "Key/value pairs injected as container environment variables. Expect the app_env_vars map from outputs.tf."
  type        = map(string)
  default     = {}
}

# ── Observability ────────────────────────────────────────────────────────────

variable "log_retention_days" {
  description = "CloudWatch Logs retention for the container log group"
  type        = number
  default     = 30
}

# ── Health check ─────────────────────────────────────────────────────────────

variable "health_check_path" {
  description = "HTTP path the ALB target group uses to health-check tasks"
  type        = string
  default     = "/actuator/health"
}

# ── HTTPS (optional) ─────────────────────────────────────────────────────────

variable "acm_certificate_arn" {
  description = "ACM certificate ARN for HTTPS listener. If set, a listener on 443 is added. Leave empty for HTTP-only."
  type        = string
  default     = ""
}
