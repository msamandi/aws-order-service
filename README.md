# AWS Order Service

A production-ready REST API for order management built with **Java 17**, **Spring Boot 3**, **DynamoDB**, **SQS** and **SNS**.

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                      REST Client                            │
└───────────────────────┬─────────────────────────────────────┘
                        │ POST /api/v1/orders
                        ▼
┌─────────────────────────────────────────────────────────────┐
│                  Order REST API (Spring Boot)               │
│                                                             │
│  OrderController → OrderService → OrderRepository          │
│                          │                                  │
│                          └─→ OrderEventPublisher            │
└──────────────┬───────────────────────┬──────────────────────┘
               │ DynamoDB PutItem      │ SNS Publish
               ▼                       ▼
┌──────────────────────┐  ┌────────────────────────────────────┐
│  DynamoDB            │  │  SNS Topic: orders-topic           │
│  Table: orders       │  └────────────────┬───────────────────┘
│  GSI: customer-index │                   │ fan-out
└──────────────────────┘                   ▼
                           ┌──────────────────────────────────┐
                           │  SQS Queue: orders-queue         │
                           │  DLQ:       orders-dlq           │
                           └────────────────┬─────────────────┘
                                            │ @SqsListener
                                            ▼
                           ┌──────────────────────────────────┐
                           │  OrderQueueListener              │
                           │  (in-process consumer)           │
                           └──────────────────────────────────┘
```

## API Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/api/v1/orders` | Create a new order |
| `GET` | `/api/v1/orders/{orderId}` | Get a single order |
| `GET` | `/api/v1/orders?customerId={id}` | List orders for a customer |
| `GET` | `/actuator/health` | Health check |

### Create Order – Example Request

```json
POST /api/v1/orders
Content-Type: application/json

{
  "customerId": "cust-123",
  "currency": "EUR",
  "items": [
    {
      "productId": "prod-001",
      "productName": "Wireless Headphones",
      "quantity": 2,
      "unitPrice": 49.99
    }
  ],
  "shippingAddress": {
    "street": "1 Grand Canal Street",
    "city": "Dublin",
    "state": "Leinster",
    "postalCode": "D04 Y7R5",
    "country": "IE"
  }
}
```

## Project Structure

```
aws-order-service/
├── src/main/java/com/orders/
│   ├── OrderApplication.java
│   ├── config/           # AWS SDK clients, DynamoDB table beans
│   ├── controller/       # OrderController
│   ├── service/          # OrderService, OrderEventPublisher
│   ├── repository/       # OrderRepository (DynamoDB Enhanced Client)
│   ├── model/            # Order, OrderItem, ShippingAddress, OrderStatus
│   ├── dto/              # CreateOrderRequest, OrderResponse, OrderEvent
│   ├── listener/         # OrderQueueListener (@SqsListener)
│   └── exception/        # OrderNotFoundException, GlobalExceptionHandler
├── src/main/resources/
│   └── application.yml   # Spring + AWS config (includes local profile)
├── src/test/             # Unit tests (Mockito + MockMvc)
├── terraform/
│   ├── main.tf           # Root module
│   ├── providers.tf      # AWS provider + backend config
│   ├── variables.tf      # Input variables
│   ├── outputs.tf        # Exported values
│   ├── modules/
│   │   ├── dynamodb/     # Table + GSI + encryption + PITR
│   │   ├── sqs/          # Main queue + DLQ + queue policy
│   │   ├── sns/          # Topic + subscription
│   │   └── iam/          # Role + least-privilege policies
│   └── environments/
│       └── dev/terraform.tfvars
├── docker/
│   ├── Dockerfile        # Multi-stage build
│   ├── docker-compose.yml # LocalStack + app
│   └── localstack-init/  # Bootstrap scripts
└── scripts/
    ├── local-setup.sh    # Start LocalStack for local dev
    ├── deploy.sh         # Build + Terraform apply
    └── destroy.sh        # Terraform destroy
```

## Quick Start (Local)

```bash
# 1. Start LocalStack (creates DynamoDB table, SQS queues, SNS topic)
./scripts/local-setup.sh

# 2. Run the application with the local profile
mvn spring-boot:run \
  -Dspring-boot.run.arguments="--spring.profiles.active=local"

# 3. Test the API
curl -s -X POST http://localhost:8080/api/v1/orders \
  -H "Content-Type: application/json" \
  -d '{
    "customerId": "cust-1",
    "currency": "EUR",
    "items": [{"productId":"p1","productName":"Widget","quantity":1,"unitPrice":9.99}],
    "shippingAddress": {"street":"1 Main St","city":"Dublin","state":"Leinster","postalCode":"D01","country":"IE"}
  }' | jq .
```

## Deploy to AWS

```bash
# Provision infrastructure and export env vars
./scripts/deploy.sh --env dev --region eu-west-2

# Run with real AWS (env vars set by deploy.sh)
java -jar target/aws-order-service-*.jar
```

## Configuration Reference

| Property | Env Variable | Default        |
|----------|-------------|----------------|
| `aws.region` | `AWS_REGION` | `eu-west-2`    |
| `aws.dynamodb.orders-table-name` | `ORDERS_TABLE_NAME` | `orders`       |
| `aws.sqs.orders-queue-name` | `ORDERS_QUEUE_NAME` | `orders-queue` |
| `aws.sns.orders-topic-arn` | `ORDERS_TOPIC_ARN` | *(required)*   |

## Running Tests

```bash
mvn test
```

## Infrastructure Best Practices Applied

- **Encryption at rest** – DynamoDB (AES-256), SQS and SNS all use AWS-managed KMS keys
- **Point-in-time recovery** – enabled on DynamoDB for data safety
- **Dead-letter queue** – failed SQS messages retry 3× then move to DLQ for inspection
- **Least-privilege IAM** – role grants only the exact actions each AWS service needs
- **Single-table design** – DynamoDB table supports both PK lookups and customer GSI queries
- **Idempotent listener** – SQS listener re-throws on failure so the message is requeued
- **SNS fan-out** – decoupled from the queue; add more subscribers without changing the API
