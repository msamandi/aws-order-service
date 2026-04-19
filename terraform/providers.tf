terraform {
  required_version = ">= 1.6.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.40"
    }
    archive = {
      source  = "hashicorp/archive"
      version = "~> 2.4"
    }
  }

  # ──────────────────────────────────────────────────────────────────────────
  # Remote state – uncomment and fill in your S3 bucket + DynamoDB lock table
  # to enable team-shared state with locking.
  # ──────────────────────────────────────────────────────────────────────────
   backend "s3" {
     bucket         = "my-terraform-state-bucket-med-sam-1"
     key            = "aws-order-service/dev/terraform.tfstate"
     region         = "eu-west-2"
     dynamodb_table = "terraform-state-lock"
     encrypt        = true
   }
}

provider "aws" {
  region = var.aws_region

  default_tags {
    tags = {
      Project     = "aws-order-service"
      Environment = var.environment
      ManagedBy   = "terraform"
      Repository  = "aws-order-service"
    }
  }
}
