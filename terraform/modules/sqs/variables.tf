variable "queue_name" {
  description = "Name of the main SQS queue"
  type        = string
}

variable "dlq_name" {
  description = "Name of the dead-letter queue"
  type        = string
}

variable "environment" {
  type = string
}

variable "sns_topic_arn" {
  description = "ARN of the SNS topic allowed to send messages to this queue"
  type        = string
}

variable "visibility_timeout_seconds" {
  description = "SQS visibility timeout (should be >= your Lambda/consumer timeout)"
  type        = number
  default     = 60
}

variable "message_retention_seconds" {
  description = "How long messages are retained (default 4 days)"
  type        = number
  default     = 345600
}

variable "max_receive_count" {
  description = "Number of retries before a message moves to the DLQ"
  type        = number
  default     = 3
}

variable "tags" {
  type    = map(string)
  default = {}
}
