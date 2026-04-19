###############################################################################
# DynamoDB – Orders table (single-table design)
#
# Primary key:
#   PK (String) = "ORDER#<uuid>"
#   SK (String) = "METADATA"
#
# GSI-1  customer-index:
#   PK (String) = "CUSTOMER#<customerId>"
#   SK (String) = <ISO-8601 createdAt>  ← enables time-ordered queries
###############################################################################

resource "aws_dynamodb_table" "orders" {
  name         = var.table_name
  billing_mode = var.billing_mode
  hash_key     = "PK"
  range_key    = "SK"

  attribute {
    name = "PK"
    type = "S"
  }

  attribute {
    name = "SK"
    type = "S"
  }

  attribute {
    name = "customerId"
    type = "S"
  }

  attribute {
    name = "createdAt"
    type = "S"
  }

  global_secondary_index {
    name            = "customer-index"
    hash_key        = "customerId"
    range_key       = "createdAt"
    projection_type = "ALL"
  }

  point_in_time_recovery {
    enabled = var.point_in_time_recovery
  }

  server_side_encryption {
    enabled = true  # AES-256 managed by AWS
  }

  ttl {
    attribute_name = "ttl"
    enabled        = true  # items can self-expire; set attribute in code
  }

  tags = merge(var.tags, {
    Name        = var.table_name
    Environment = var.environment
    ManagedBy   = "terraform"
  })
}
