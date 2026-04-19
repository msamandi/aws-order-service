variable "function_name" {
  description = "Name of the Lambda function"
  type        = string
}

variable "environment" {
  description = "Deployment environment (dev, staging, prod)"
  type        = string
}

variable "lambda_zip_path" {
  description = "Path to the Lambda deployment zip file (relative to the root module)"
  type        = string
  default     = "../lambda/outbox-publisher.zip"
}

variable "lambda_role_arn" {
  description = "ARN of the IAM role for the Lambda function"
  type        = string
}

variable "outbox_stream_arn" {
  description = "DynamoDB Streams ARN for the outbox-events table"
  type        = string
}

variable "sns_topic_arn" {
  description = "ARN of the SNS orders topic to publish events to"
  type        = string
}

variable "lambda_dlq_arn" {
  description = "ARN of the SQS dead-letter queue for failed Lambda batches"
  type        = string
}

variable "log_retention_days" {
  description = "CloudWatch log retention in days"
  type        = number
  default     = 14
}

variable "alarm_sns_topic_arn" {
  description = "ARN of the SNS topic for CloudWatch alarm notifications (empty = no alarm actions)"
  type        = string
  default     = ""
}

variable "tags" {
  description = "Resource tags"
  type        = map(string)
  default     = {}
}
