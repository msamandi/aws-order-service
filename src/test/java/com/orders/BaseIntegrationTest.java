package com.orders;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.CreateTopicRequest;
import software.amazon.awssdk.services.sns.model.SubscribeRequest;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.net.URI;
import java.util.Map;

/**
 * Base class for all integration and E2E tests.
 *
 * Responsibilities:
 *  1. Starts a LocalStack container per test class via @Testcontainers/@Container.
 *  2. Creates DynamoDB table, SQS queues and SNS topic BEFORE the Spring
 *     context starts, so the @SqsListener can resolve the queue at startup.
 *  3. Registers Spring properties via @DynamicPropertySource to point every
 *     AWS client at the LocalStack endpoint.
 *
 * WHY @DirtiesContext?
 * Spring caches application contexts by configuration key. The cache key does NOT
 * include @DynamicPropertySource VALUES (only the method reference). This means two
 * test classes with identical @SpringBootTest config share ONE cached context — even
 * after Testcontainers has stopped and restarted the container on a DIFFERENT port.
 * The cached context still holds the old port → Connection refused.
 *
 * @DirtiesContext(AFTER_CLASS) forces Spring to discard the context after each class.
 * The next class always creates a fresh context, @DynamicPropertySource always runs,
 * and the new context always gets the live container port.
 *
 * Test naming convention:
 *   *IntegrationTest  → runs via maven-failsafe (requires Docker)
 *   *E2ETest          → runs via maven-failsafe (requires Docker)
 *   *Test             → unit tests, run via maven-surefire (no Docker)
 */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class BaseIntegrationTest {

    // ── Shared table / queue names for all tests ──────────────────────────────
    protected static final String TABLE_NAME        = "orders-test";
    protected static final String OUTBOX_TABLE_NAME = "outbox-events-test";
    protected static final String QUEUE_NAME        = "orders-queue-test";
    protected static final String DLQ_NAME          = "orders-dlq-test";
    protected static final String TOPIC_NAME        = "orders-topic-test";

    // Captured after resource creation — used by @DynamicPropertySource
    private static String topicArn;
    private static String queueUrl;
    private static String dlqUrl;   // SQS queue URL  (https://…)
    private static String dlqArn;   // SQS queue ARN  (arn:aws:sqs:…) – used for redrive policy

    // ── One LocalStack container per test class ────────────────────────────────
    @Container
    static final LocalStackContainer LOCAL_STACK =
            new LocalStackContainer(DockerImageName.parse("localstack/localstack:3.3"))
                    .withServices(
                            LocalStackContainer.Service.DYNAMODB,
                            LocalStackContainer.Service.SQS,
                            LocalStackContainer.Service.SNS
                    );

    // ── Runs BEFORE the Spring context is created ─────────────────────────────
    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        String endpoint = LOCAL_STACK.getEndpoint().toString();
        String region   = LOCAL_STACK.getRegion();

        // Create all AWS resources first so @SqsListener can resolve queue at startup.
        // The outbox table must exist before the Spring context starts because
        // DynamoDbTableConfig.outboxEventsTable() resolves it at startup.
        InfraResult infra = provisionInfrastructure(endpoint, region);
        topicArn = infra.topicArn;
        queueUrl = infra.queueUrl;
        dlqUrl   = infra.dlqUrl;   // URL – used for SQS API calls in tests
        dlqArn   = infra.dlqArn;   // ARN – stored for completeness (not wired to Spring props)

        // ── Spring + Spring Cloud AWS properties ──────────────────────────────
        registry.add("aws.region",    () -> region);
        registry.add("aws.endpoint",  () -> endpoint);

        registry.add("spring.cloud.aws.region.static",      () -> region);
        registry.add("spring.cloud.aws.endpoint",            () -> endpoint);
        registry.add("spring.cloud.aws.credentials.access-key", LOCAL_STACK::getAccessKey);
        registry.add("spring.cloud.aws.credentials.secret-key", LOCAL_STACK::getSecretKey);

        // ── Application resource names / ARNs ─────────────────────────────────
        registry.add("aws.dynamodb.orders-table-name",        () -> TABLE_NAME);
        registry.add("aws.dynamodb.outbox-events-table-name", () -> OUTBOX_TABLE_NAME);
        registry.add("aws.sqs.orders-queue-name",      () -> QUEUE_NAME);
        registry.add("aws.sqs.orders-dlq-name",        () -> DLQ_NAME);
        registry.add("aws.sns.orders-topic-arn",       () -> topicArn);
    }

    // ── Exposed helpers for subclasses ────────────────────────────────────────

    protected static String getTopicArn()  { return topicArn; }
    protected static String getQueueUrl()  { return queueUrl; }
    /** Returns the DLQ queue URL (e.g. http://localhost:4566/000000000000/orders-dlq-test). */
    protected static String getDlqUrl()    { return dlqUrl; }
    protected static String getDlqArn()    { return dlqArn; }
    protected static String getEndpoint()  { return LOCAL_STACK.getEndpoint().toString(); }
    protected static String getRegion()    { return LOCAL_STACK.getRegion(); }

    // ── Infrastructure provisioning ───────────────────────────────────────────

    private static InfraResult provisionInfrastructure(String endpoint, String region) {
        var credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create("test", "test"));
        URI uri = URI.create(endpoint);
        Region awsRegion = Region.of(region);

        createDynamoDbTable(uri, awsRegion, credentials);
        createOutboxTable(uri, awsRegion, credentials);

        DlqInfo dlqInfo = createDlqQueue(uri, awsRegion, credentials);
        String queue    = createMainQueue(uri, awsRegion, credentials, dlqInfo.arn);
        String topic    = createSnsTopicAndSubscribe(uri, awsRegion, credentials, queue);

        return new InfraResult(topic, queue, dlqInfo.url, dlqInfo.arn);
    }

    private static void createDynamoDbTable(
            URI uri, Region region,
            software.amazon.awssdk.auth.credentials.AwsCredentialsProvider creds) {

        try (var dynamo = DynamoDbClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build()) {

            try {
                dynamo.createTable(CreateTableRequest.builder()
                        .tableName(TABLE_NAME)
                        .attributeDefinitions(
                                attr("PK", ScalarAttributeType.S),
                                attr("SK", ScalarAttributeType.S),
                                attr("customerId", ScalarAttributeType.S),
                                attr("createdAt",  ScalarAttributeType.S)
                        )
                        .keySchema(
                                key("PK", KeyType.HASH),
                                key("SK", KeyType.RANGE)
                        )
                        .globalSecondaryIndexes(GlobalSecondaryIndex.builder()
                                .indexName("customer-index")
                                .keySchema(
                                        key("customerId", KeyType.HASH),
                                        key("createdAt",  KeyType.RANGE)
                                )
                                .projection(Projection.builder()
                                        .projectionType(ProjectionType.ALL).build())
                                .build())
                        .billingMode(BillingMode.PAY_PER_REQUEST)
                        .build());
            } catch (ResourceInUseException ignored) {
                // Table already exists — fine for re-runs
            }
        }
    }

    /**
     * Creates the outbox-events DynamoDB table.
     *
     * Schema:
     *   PK = eventId (String)   — no sort key, no GSI needed
     *   TTL attribute = "ttl"   — mirrors production table
     *
     * DynamoDB Streams is not enabled in LocalStack for tests because the
     * Lambda consumer is not deployed locally. The OutboxEventRepository
     * integration test verifies the TransactWriteItems call directly.
     */
    private static void createOutboxTable(
            URI uri, Region region,
            software.amazon.awssdk.auth.credentials.AwsCredentialsProvider creds) {

        try (var dynamo = DynamoDbClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build()) {

            try {
                dynamo.createTable(CreateTableRequest.builder()
                        .tableName(OUTBOX_TABLE_NAME)
                        .attributeDefinitions(
                                attr("eventId", ScalarAttributeType.S)
                        )
                        .keySchema(
                                key("eventId", KeyType.HASH)
                        )
                        .billingMode(BillingMode.PAY_PER_REQUEST)
                        .build());
            } catch (ResourceInUseException ignored) {
                // Table already exists — fine for re-runs
            }
        }
    }

    private static DlqInfo createDlqQueue(
            URI uri, Region region,
            software.amazon.awssdk.auth.credentials.AwsCredentialsProvider creds) {

        try (var sqs = SqsClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build()) {

            String url = sqs.createQueue(CreateQueueRequest.builder()
                    .queueName(DLQ_NAME).build()).queueUrl();

            String arn = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                    .queueUrl(url)
                    .attributeNames(QueueAttributeName.QUEUE_ARN)
                    .build()).attributes().get(QueueAttributeName.QUEUE_ARN);

            return new DlqInfo(url, arn);
        }
    }

    private static String createMainQueue(
            URI uri, Region region,
            software.amazon.awssdk.auth.credentials.AwsCredentialsProvider creds,
            String dlqArn) {

        try (var sqs = SqsClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build()) {

            String redrivePolicy = String.format(
                    "{\"deadLetterTargetArn\":\"%s\",\"maxReceiveCount\":\"3\"}", dlqArn);

            return sqs.createQueue(CreateQueueRequest.builder()
                    .queueName(QUEUE_NAME)
                    .attributes(Map.of(
                            QueueAttributeName.VISIBILITY_TIMEOUT,  "60",
                            QueueAttributeName.REDRIVE_POLICY, redrivePolicy
                    ))
                    .build()).queueUrl();
        }
    }

    private static String createSnsTopicAndSubscribe(
            URI uri, Region region,
            software.amazon.awssdk.auth.credentials.AwsCredentialsProvider creds,
            String queueUrl) {

        try (var sns = SnsClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build();
             var sqs = SqsClient.builder()
                .endpointOverride(uri).region(region)
                .credentialsProvider(creds).build()) {

            String topicArn = sns.createTopic(CreateTopicRequest.builder()
                    .name(TOPIC_NAME).build()).topicArn();

            String queueArn = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                    .queueUrl(queueUrl)
                    .attributeNames(QueueAttributeName.QUEUE_ARN)
                    .build()).attributes().get(QueueAttributeName.QUEUE_ARN);

            // RawMessageDelivery=true: the listener now expects plain JSON (no SNS envelope)
            // and reads trace headers from MessageHeaders rather than from a JSON wrapper.
            sns.subscribe(SubscribeRequest.builder()
                    .topicArn(topicArn)
                    .protocol("sqs")
                    .endpoint(queueArn)
                    .attributes(Map.of("RawMessageDelivery", "true"))
                    .build());

            return topicArn;
        }
    }

    // ── Small helpers for DynamoDB builder verbosity ──────────────────────────

    private static AttributeDefinition attr(String name, ScalarAttributeType type) {
        return AttributeDefinition.builder()
                .attributeName(name).attributeType(type).build();
    }

    private static KeySchemaElement key(String name, KeyType type) {
        return KeySchemaElement.builder()
                .attributeName(name).keyType(type).build();
    }

    // ── Simple value holders ──────────────────────────────────────────────────

    private record DlqInfo(String url, String arn) {}

    private record InfraResult(String topicArn, String queueUrl, String dlqUrl, String dlqArn) {}
}
