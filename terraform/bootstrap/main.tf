###############################################################################
# GitHub Actions OIDC + gha-deploy-role
#
# Lets the CI workflow in .github/workflows/deploy.yml assume a role in this
# AWS account using a short-lived OIDC token instead of long-lived access
# keys. The role's permissions are scoped to exactly what the deploy job
# does: push to ECR and roll a new ECS task definition for this project.
###############################################################################

data "aws_caller_identity" "current" {}

locals {
  account_id = data.aws_caller_identity.current.account_id

  # Resource names the main stack creates. Kept in sync with:
  #   terraform/main.tf                  (ECR repo = "${prefix}-app")
  #   terraform/modules/ecs/main.tf      (exec role = "${prefix}-ecs-execution")
  #   terraform/main.tf                  (task role = "${prefix}-order-service-role")
  ecr_repo_arns = [
    for env in var.environments :
    "arn:aws:ecr:${var.aws_region}:${local.account_id}:repository/${var.project_name}-${env}-app"
  ]

  passrole_target_arns = flatten([
    for env in var.environments : [
      "arn:aws:iam::${local.account_id}:role/${var.project_name}-${env}-order-service-role",
      "arn:aws:iam::${local.account_id}:role/${var.project_name}-${env}-ecs-execution",
    ]
  ])

  # Sub claims the GitHub OIDC token can present. We allow:
  #   - pushes to main                   (push trigger)
  #   - workflow_dispatch against any of
  #     the configured GitHub Environments (dev/staging/prod)
  # Anything else is rejected by the trust policy.
  allowed_subs = concat(
    ["repo:${var.github_org}/${var.github_repo}:ref:refs/heads/main"],
    [for env in var.environments : "repo:${var.github_org}/${var.github_repo}:environment:${env}"],
  )

  oidc_provider_arn = var.create_oidc_provider ? aws_iam_openid_connect_provider.github[0].arn : var.existing_oidc_provider_arn
}

# ─── 1. OIDC provider (singleton per AWS account) ────────────────────────────
#
# The thumbprint field is required by the AWS API but is effectively ignored —
# AWS now validates GitHub's JWTs against the live JWKS. The value below is
# the long-standing GitHub root-CA thumbprint that most references use.
resource "aws_iam_openid_connect_provider" "github" {
  count = var.create_oidc_provider ? 1 : 0

  url             = "https://token.actions.githubusercontent.com"
  client_id_list  = ["sts.amazonaws.com"]
  thumbprint_list = ["6938fd4d98bab03faadb97b34396831e3780aea1"]

  tags = {
    Name = "github-actions-oidc"
  }
}

# ─── 2. Trust policy — only this repo, only main + configured environments ───
data "aws_iam_policy_document" "gha_trust" {
  statement {
    sid     = "GitHubActionsAssumeRole"
    effect  = "Allow"
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [local.oidc_provider_arn]
    }

    # The audience claim is fixed to sts.amazonaws.com by the configure-aws-
    # credentials action. Pinning this prevents tokens minted for other AWS
    # integrations from being accepted.
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }

    # The sub claim is the real security gate — it encodes the repo and the
    # ref/environment the workflow is running against. Without this, ANY
    # repo on GitHub could assume the role.
    condition {
      test     = "StringLike"
      variable = "token.actions.githubusercontent.com:sub"
      values   = local.allowed_subs
    }
  }
}

resource "aws_iam_role" "gha_deploy" {
  name                 = var.role_name
  description          = "Assumed by GitHub Actions via OIDC to deploy ${var.project_name}"
  assume_role_policy   = data.aws_iam_policy_document.gha_trust.json
  max_session_duration = 3600

  tags = {
    Name = var.role_name
  }
}

# ─── 3. Permission policy — ECR push + ECS deploy + scoped PassRole ──────────
data "aws_iam_policy_document" "gha_deploy" {
  # ECR login. GetAuthorizationToken is an account-wide action so it cannot
  # be scoped to a specific repository — this matches AWS documentation.
  statement {
    sid       = "EcrAuth"
    effect    = "Allow"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  # ECR push. Scoped to this project's repos only (one per environment).
  statement {
    sid    = "EcrPush"
    effect = "Allow"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:CompleteLayerUpload",
      "ecr:DescribeImages",
      "ecr:DescribeRepositories",
      "ecr:GetDownloadUrlForLayer",
      "ecr:InitiateLayerUpload",
      "ecr:PutImage",
      "ecr:UploadLayerPart",
    ]
    resources = local.ecr_repo_arns
  }

  # ECS deploy. RegisterTaskDefinition does not support resource-level
  # permissions (see AWS docs), so it has to be "*".  UpdateService and
  # DescribeServices could in theory be narrowed to the service ARN, but
  # the deploy-task-definition action also polls DescribeTasks while it
  # waits for stability and listing tasks needs broader scope — so we keep
  # this statement focused by action rather than resource.
  statement {
    sid    = "EcsDeploy"
    effect = "Allow"
    actions = [
      "ecs:DescribeTaskDefinition",
      "ecs:RegisterTaskDefinition",
      "ecs:DescribeServices",
      "ecs:UpdateService",
      "ecs:DescribeTasks",
      "ecs:ListTasks",
    ]
    resources = ["*"]
  }

  # iam:PassRole. Registering a new task definition attaches the task role
  # and execution role — the caller (this role) needs PassRole for both.
  # Scope it tightly to those two role ARNs and require PassedToService =
  # ecs-tasks.amazonaws.com, so this role can never be used to hand these
  # roles to, say, a rogue EC2 instance.
  statement {
    sid       = "PassEcsRoles"
    effect    = "Allow"
    actions   = ["iam:PassRole"]
    resources = local.passrole_target_arns

    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_policy" "gha_deploy" {
  name        = "${var.role_name}-policy"
  description = "ECR push + ECS deploy + scoped PassRole for the gha-deploy-role"
  policy      = data.aws_iam_policy_document.gha_deploy.json
}

resource "aws_iam_role_policy_attachment" "gha_deploy" {
  role       = aws_iam_role.gha_deploy.name
  policy_arn = aws_iam_policy.gha_deploy.arn
}
