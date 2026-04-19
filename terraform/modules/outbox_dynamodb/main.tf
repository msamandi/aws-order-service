###############################################################################
# DynamoDB – Outbox Events table (Transactional Outbox pattern)
#
# Primary key:
#   eventId (String) — UUID generated at write time in OutboxEventRepository
#
# No GSI is needed: the Lambda reads records via DynamoDB Streams, not queries.
#
# Key design decisions:
#   - stream_view_type = "NEW_IMAGE" → Lambda receives the full new item on
#     every INSERT, which is all it needs to publish to SNS. MODIFY and REMOVE
#     events are filtered out by the Lambda handler (outbox records are never
#     updated; TTL handles deletion automatically).
#
#   - TTL on the "ttl" attribute → records self-expire after 24 hours.
#     This keeps the table lean without any manual cleanup job.
#
#   - Separate table (not reusing the orders table) → the stream only fires for
#     outbox events. Using the orders table stream would require the Lambda to
#     filter out non-outbox records, adding complexity.
###############################################################################

resource "aws_dynamodb_table" "outbox_events" {
  name         = var.table_name
  billing_mode = var.billing_mode
  hash_key     = "eventId"

  attribute {
    name = "eventId"
    type = "S"
  }

  # Enable DynamoDB Streams — NEW_IMAGE gives the Lambda the full item on INSERT.
  stream_enabled   = true
  stream_view_type = "NEW_IMAGE"

  # TTL: DynamoDB automatically removes items where ttl < now (Unix epoch seconds).
  # OutboxEventRepository sets ttl = now + 24h.
  ttl {
    attribute_name = "ttl"
    enabled        = true
  }

  point_in_time_recovery {
    enabled = var.point_in_time_recovery
  }

  server_side_encryption {
    enabled = true  # AES-256 managed by AWS
  }

  tags = merge(var.tags, {
    Name        = var.table_name
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}
