# ─── Dev environment configuration ───────────────────────────────────────────
aws_region   = "eu-west-2"
environment  = "dev"
project_name = "order-service"
dev_user_arns = ["arn:aws:iam::401165073653:user/med-sam"]


# DynamoDB: on-demand billing is cost-effective for dev
dynamodb_billing_mode = "PAY_PER_REQUEST"

# SQS: short visibility timeout is fine for dev; increase for prod
sqs_visibility_timeout = 60
sqs_max_receive_count  = 3

tags = {
  Team        = "platform"
  CostCenter  = "engineering"
}
