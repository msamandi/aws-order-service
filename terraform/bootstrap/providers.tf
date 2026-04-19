###############################################################################
# Bootstrap stack — GitHub Actions OIDC provider + gha-deploy-role.
#
# This stack is applied ONCE by an admin with sufficient IAM privileges. It
# stands up the chicken-and-egg bits that the CI pipeline itself cannot
# create (since CI needs the role to already exist in order to authenticate).
#
# State is kept in the same S3 bucket as the main stack but under a separate
# key so the two stacks have independent lifecycles.
###############################################################################

terraform {
  required_version = ">= 1.6.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.40"
    }
  }

  backend "s3" {
    bucket         = "my-terraform-state-bucket-med-sam-1"
    key            = "aws-order-service/bootstrap/terraform.tfstate"
    region         = "eu-west-2"
    dynamodb_table = "terraform-state-lock"
    encrypt        = true
  }
}

provider "aws" {
  region = var.aws_region

  default_tags {
    tags = {
      Project    = "aws-order-service"
      Stack      = "bootstrap"
      ManagedBy  = "terraform"
      Repository = "aws-order-service"
    }
  }
}
