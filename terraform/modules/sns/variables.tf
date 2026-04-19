variable "topic_name" {
  description = "Name of the SNS orders topic"
  type        = string
}

variable "environment" {
  type = string
}

variable "sqs_queue_arn" {
  description = "ARN of the SQS queue to subscribe to this topic"
  type        = string
}

variable "tags" {
  type    = map(string)
  default = {}
}
