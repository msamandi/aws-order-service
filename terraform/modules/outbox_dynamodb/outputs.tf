output "table_name" {
  description = "Outbox DynamoDB table name"
  value       = aws_dynamodb_table.outbox_events.name
}

output "table_arn" {
  description = "Outbox DynamoDB table ARN"
  value       = aws_dynamodb_table.outbox_events.arn
}

output "stream_arn" {
  description = "DynamoDB Streams ARN — used as the Lambda event source mapping trigger"
  value       = aws_dynamodb_table.outbox_events.stream_arn
}
