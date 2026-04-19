output "topic_arn" {
  value = aws_sns_topic.orders.arn
}

output "topic_name" {
  value = aws_sns_topic.orders.name
}

output "subscription_arn" {
  value = aws_sns_topic_subscription.orders_to_sqs.arn
}
