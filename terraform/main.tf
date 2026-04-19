###############################################################################
# Root module – wires together DynamoDB, SQS, SNS, IAM, Outbox and Lambda
#
# Naming convention: <project>-<env>-<resource>
#   e.g.  order-service-dev-orders            (DynamoDB table)
#         order-service-dev-outbox-events      (Outbox DynamoDB table)
#         order-service-dev-orders-queue       (SQS queue)
#         order-service-dev-orders-dlq         (SQS DLQ for orders)
#         order-service-dev-outbox-lambda-dlq  (SQS DLQ for Lambda failures)
#         order-service-dev-orders-topic       (SNS topic)
#         order-service-dev-outbox-publisher   (Lambda function)
###############################################################################

locals {
  prefix = "${var.project_name}-${var.environment}"
  common_tags = merge(var.tags, {
    Project     = var.project_name
    Environment = var.environment
  })
}

# ─── SNS topic ────────────────────────────────────────────────────────────────
module "sns" {
  source = "./modules/sns"

  topic_name    = "${local.prefix}-orders-topic"
  environment   = var.environment
  sqs_queue_arn = module.sqs.queue_arn
  tags          = local.common_tags

  depends_on = [module.sqs]
}

# ─── SQS queue + DLQ (consumed by the Spring Boot @SqsListener) ───────────────
module "sqs" {
  source = "./modules/sqs"

  queue_name    = "${local.prefix}-orders-queue"
  dlq_name      = "${local.prefix}-orders-dlq"
  environment   = var.environment
  sns_topic_arn = "arn:aws:sns:${var.aws_region}:${data.aws_caller_identity.current.account_id}:${local.prefix}-orders-topic"

  visibility_timeout_seconds = var.sqs_visibility_timeout
  max_receive_count          = var.sqs_max_receive_count
  tags                       = local.common_tags
}

# ─── DynamoDB orders table ────────────────────────────────────────────────────
module "dynamodb" {
  source = "./modules/dynamodb"

  table_name   = "${local.prefix}-orders"
  environment  = var.environment
  billing_mode = var.dynamodb_billing_mode
  tags         = local.common_tags
}

# ─── DynamoDB outbox-events table (Transactional Outbox pattern) ──────────────
#
# The Spring Boot app writes Order + OutboxEvent atomically via
# TransactWriteItems. DynamoDB Streams on this table trigger the Lambda.
module "outbox_dynamodb" {
  source = "./modules/outbox_dynamodb"

  table_name   = "${local.prefix}-outbox-events"
  environment  = var.environment
  billing_mode = var.dynamodb_billing_mode
  tags         = local.common_tags
}

# ─── SQS DLQ for Lambda failures ─────────────────────────────────────────────
#
# When the Lambda exhausts all retries for a batch, the failed records are
# forwarded here. Use this queue to inspect and manually replay events.
# NOTE: This is a separate DLQ from the orders-dlq (which handles failed
# @SqsListener messages). Keeping them separate makes monitoring unambiguous.
resource "aws_sqs_queue" "lambda_dlq" {
  name                      = "${local.prefix}-outbox-lambda-dlq"
  message_retention_seconds = 1209600  # 14 days

  tags = merge(local.common_tags, {
    Name      = "${local.prefix}-outbox-lambda-dlq"
    ManagedBy = "terraform"
  })
}

# ─── IAM ──────────────────────────────────────────────────────────────────────
module "iam" {
  source = "./modules/iam"

  role_name          = "${local.prefix}-order-service-role"
  environment        = var.environment
  dynamodb_table_arn = module.dynamodb.table_arn
  sqs_queue_arn      = module.sqs.queue_arn
  sqs_dlq_arn        = module.sqs.dlq_arn
  sns_topic_arn      = module.sns.topic_arn

  # New: outbox table and stream ARNs for the Lambda role
  outbox_table_arn  = module.outbox_dynamodb.table_arn
  outbox_stream_arn = module.outbox_dynamodb.stream_arn
  lambda_dlq_arn    = aws_sqs_queue.lambda_dlq.arn

  # Local dev only: IAM users that can assume this role via a named profile.
  # Set via -var or terraform.tfvars. Leave empty in staging/prod.
  dev_user_arns = var.dev_user_arns

  tags = local.common_tags
}

# ─── Lambda outbox publisher ──────────────────────────────────────────────────
#
# Triggered by DynamoDB Streams on the outbox-events table.
# Publishes OrderEvent payloads to SNS with the original W3C trace headers.
module "lambda" {
  source = "./modules/lambda"

  function_name     = "${local.prefix}-outbox-publisher"
  environment       = var.environment
  lambda_role_arn   = module.iam.lambda_role_arn
  outbox_stream_arn = module.outbox_dynamodb.stream_arn
  sns_topic_arn     = module.sns.topic_arn
  lambda_dlq_arn    = aws_sqs_queue.lambda_dlq.arn
  tags              = local.common_tags
}

# ─── CloudWatch alarm: Lambda DLQ depth ──────────────────────────────────────
#
# Alert when any message lands in the Lambda DLQ — this means an outbox event
# failed all retries and requires manual investigation.
resource "aws_cloudwatch_metric_alarm" "lambda_dlq_depth" {
  alarm_name          = "${local.prefix}-outbox-lambda-dlq-not-empty"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "ApproximateNumberOfMessagesVisible"
  namespace           = "AWS/SQS"
  period              = 60
  statistic           = "Sum"
  threshold           = 1
  alarm_description   = "Outbox Lambda DLQ has messages — events failed all retries and need manual replay"
  treat_missing_data  = "notBreaching"

  dimensions = {
    QueueName = aws_sqs_queue.lambda_dlq.name
  }
}

data "aws_caller_identity" "current" {}

  # ─── Networking lookups (for ECS) ─────────────────────────────────────────────
#
# If the caller passes explicit vpc_id + subnet IDs, we use those; otherwise we
# fall back to the account's default VPC and its subnets. Default VPC is fine
# for dev. For prod, pass dedicated VPC/subnet IDs via terraform.tfvars.

data "aws_vpc" "default" {
  count   = var.vpc_id == "" ? 1 : 0
  default = true
}

data "aws_subnets" "default" {
  count = var.vpc_id == "" ? 1 : 0

  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default[0].id]
  }
}

locals {
  effective_vpc_id            = var.vpc_id != "" ? var.vpc_id : data.aws_vpc.default[0].id
  effective_public_subnet_ids = length(var.public_subnet_ids) > 0 ? var.public_subnet_ids : data.aws_subnets.default[0].ids
  effective_task_subnet_ids   = length(var.task_subnet_ids) > 0 ? var.task_subnet_ids : data.aws_subnets.default[0].ids
}

# ─── ECR repository (container image registry) ────────────────────────────────
#
# Used by both the CI pipeline (docker push) and the ECS task definition
# (container_image). Image tags are immutable to guarantee the SHA you think
# you deployed is the SHA that's actually running.
resource "aws_ecr_repository" "app" {
  name                 = "${local.prefix}-app"
  image_tag_mutability = "IMMUTABLE"

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "AES256"
  }

  tags = merge(local.common_tags, {
    Name = "${local.prefix}-app"
  })
}

# Automatic cleanup — keep the most recent 20 images, expire untagged after 1 day.
resource "aws_ecr_lifecycle_policy" "app" {
  repository = aws_ecr_repository.app.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Keep last 20 tagged images"
        selection = {
          tagStatus     = "tagged"
          tagPatternList = ["*"]
          countType     = "imageCountMoreThan"
          countNumber   = 20
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Expire untagged images after 1 day"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      }
    ]
  })
}

# ─── ECS Fargate service + ALB ────────────────────────────────────────────────
#
# Reuses the existing task role (module.iam.role_arn) which already trusts
# ecs-tasks.amazonaws.com and has DynamoDB/SQS/SNS/CloudWatch permissions.
# The module creates its own execution role (for ECR pull + logs).
module "ecs" {
  source = "./modules/ecs"

  name_prefix = local.prefix
  environment = var.environment
  aws_region  = var.aws_region

  # Networking
  vpc_id            = local.effective_vpc_id
  public_subnet_ids = local.effective_public_subnet_ids
  task_subnet_ids   = local.effective_task_subnet_ids
  assign_public_ip  = var.ecs_assign_public_ip

  # Image — tag is driven by CI (passes ecs_image_tag), falls back to "latest"
  # for first-time local runs. CI should ALWAYS pass the git SHA.
  container_image = "${aws_ecr_repository.app.repository_url}:${var.ecs_image_tag}"
  container_port  = 8080

  # Task sizing
  task_cpu      = var.ecs_task_cpu
  task_memory   = var.ecs_task_memory
  desired_count = var.ecs_desired_count

  # Auto-scaling
  enable_autoscaling       = var.ecs_enable_autoscaling
  autoscaling_min_capacity = var.ecs_autoscaling_min
  autoscaling_max_capacity = var.ecs_autoscaling_max
  autoscaling_cpu_target   = var.ecs_autoscaling_cpu_target

  # IAM — reuse the app's existing role
  task_role_arn = module.iam.role_arn

  # Inject the same env vars the app already expects. We reuse the app_env_vars
  # map from outputs.tf so there's exactly one source of truth for resource names.
  app_environment_variables = {
    ORDERS_TABLE_NAME        = module.dynamodb.table_name
    OUTBOX_EVENTS_TABLE_NAME = module.outbox_dynamodb.table_name
    ORDERS_QUEUE_NAME        = module.sqs.queue_name
    ORDERS_TOPIC_ARN         = module.sns.topic_arn
    AWS_REGION               = var.aws_region
    # Disable the listener's CREATE fallback — queues come from Terraform only.
    SPRING_CLOUD_AWS_SQS_LISTENER_QUEUE_NOT_FOUND_STRATEGY = "FAIL"
  }

  # HTTPS (optional — leave blank for HTTP-only in dev)
  acm_certificate_arn = var.ecs_acm_certificate_arn

  tags = local.common_tags
}
