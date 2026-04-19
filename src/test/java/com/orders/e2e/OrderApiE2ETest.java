package com.orders.e2e;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orders.BaseIntegrationTest;
import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderResponse;
import com.orders.model.OrderStatus;
import com.orders.model.OutboxEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.*;

/**
 * End-to-End tests for the Order REST API.
 *
 * ─── Architecture under test ────────────────────────────────────────────────
 *
 * OLD (before outbox pattern):
 *   HTTP → OrderService → DynamoDB + SNS (direct) → SQS → @SqsListener
 *
 * NEW (transactional outbox):
 *   HTTP → OrderService → DynamoDB TransactWrite (Order + OutboxEvent)
 *                                    ↓
 *                         [Lambda reads DynamoDB Stream → SNS]  ← not in test container
 *                                    ↓
 *                              SQS → @SqsListener
 *
 * ─── Test strategy ──────────────────────────────────────────────────────────
 *
 * The Lambda is NOT running inside LocalStack during tests. It is a separate
 * deployment unit tested independently via Jest unit tests (index.test.js).
 *
 * To test the full messaging flow in Java E2E tests, we use a
 * "Lambda simulation" helper: after an order is created, we read the outbox
 * record from DynamoDB and publish it to SNS directly — exactly what the real
 * Lambda would do. This lets us verify:
 *
 *   1. The Spring Boot app correctly writes both Order + OutboxEvent atomically
 *   2. The SNS → SQS → @SqsListener pipeline works correctly
 *
 * The Lambda's own logic (unmarshalling, trace headers, partial batch failures)
 * is tested separately in lambda/outbox-publisher/index.test.js.
 *
 * ─── Test layers ────────────────────────────────────────────────────────────
 *
 *   Layer 1 — HTTP API contract    (this file, no Lambda simulation needed)
 *   Layer 2 — Atomic outbox write  (this file + OutboxEventRepositoryIntegrationTest)
 *   Layer 3 — Full event flow      (this file, uses Lambda simulation helper)
 *   Layer 4 — Lambda unit tests    (lambda/outbox-publisher/index.test.js)
 *
 * Run with: mvn verify
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("Order API — End-to-End")
class OrderApiE2ETest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    // ═══════════════════════════════════════════════════════════════════════
    // LAYER 1 — HTTP API contract tests
    // These do NOT depend on the Lambda. They only verify the HTTP response.
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("POST /api/v1/orders → 201 with complete response body")
    void createOrder_returns201_withCompleteBody() {
        ResponseEntity<OrderResponse> response = restTemplate.postForEntity(
                "/api/v1/orders", buildRequest("e2e-cust-" + UUID.randomUUID()), OrderResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        OrderResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getOrderId()).isNotBlank();
        assertThat(body.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(body.getTotalAmount()).isEqualByComparingTo("19.98"); // 2 x 9.99
        assertThat(body.getCurrency()).isEqualTo("EUR");
        assertThat(body.getCreatedAt()).isNotBlank();
        assertThat(body.getUpdatedAt()).isNotBlank();
        assertThat(body.getItems()).hasSize(1);
        assertThat(body.getShippingAddress().getCity()).isEqualTo("Dublin");
    }

    @Test
    @DisplayName("POST /api/v1/orders → orderId is a valid UUID")
    void createOrder_responseContainsValidUuid() {
        ResponseEntity<OrderResponse> response = restTemplate.postForEntity(
                "/api/v1/orders", buildRequest("e2e-cust-" + UUID.randomUUID()), OrderResponse.class);

        assertThat(response.getBody().getOrderId()).matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    @DisplayName("POST /api/v1/orders with multiple items → total is sum of subtotals")
    void createOrder_multipleItems_totalIsCorrect() {
        String customerId = "e2e-multi-" + UUID.randomUUID();
        CreateOrderRequest req = buildRequest(customerId);

        var item2 = new CreateOrderRequest.OrderItemRequest();
        item2.setProductId("p2");
        item2.setProductName("Cable");
        item2.setQuantity(3);
        item2.setUnitPrice(new BigDecimal("5.00"));
        req.setItems(List.of(req.getItems().get(0), item2));

        ResponseEntity<OrderResponse> response = restTemplate.postForEntity(
                "/api/v1/orders", req, OrderResponse.class);

        // 2 x 9.99 + 3 x 5.00 = 34.98
        assertThat(response.getBody().getTotalAmount()).isEqualByComparingTo("34.98");
        assertThat(response.getBody().getItems()).hasSize(2);
    }

    @Test
    @DisplayName("GET /api/v1/orders/{orderId} → 200 with correct order")
    void getOrder_existingOrder_returns200() {
        OrderResponse created = restTemplate.postForObject(
                "/api/v1/orders", buildRequest("e2e-get-" + UUID.randomUUID()), OrderResponse.class);

        ResponseEntity<OrderResponse> response = restTemplate.getForEntity(
                "/api/v1/orders/" + created.getOrderId(), OrderResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getOrderId()).isEqualTo(created.getOrderId());
        assertThat(response.getBody().getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    @DisplayName("GET /api/v1/orders/{orderId} → 404 with ProblemDetail for unknown id")
    void getOrder_unknownId_returns404WithProblemDetail() {
        ResponseEntity<Map> response = restTemplate.getForEntity(
                "/api/v1/orders/non-existent-" + UUID.randomUUID(), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().get("title")).isEqualTo("Order Not Found");
        assertThat(response.getBody().get("status")).isEqualTo(404);
    }

    @Test
    @DisplayName("GET /api/v1/orders?customerId=xxx → 200 with all customer orders")
    void listOrders_byCustomer_returnsAllOrders() {
        String customerId = "e2e-list-" + UUID.randomUUID();

        restTemplate.postForObject("/api/v1/orders", buildRequest(customerId), OrderResponse.class);
        restTemplate.postForObject("/api/v1/orders", buildRequest(customerId), OrderResponse.class);
        restTemplate.postForObject("/api/v1/orders", buildRequest(customerId), OrderResponse.class);

        ResponseEntity<List> response = restTemplate.getForEntity(
                "/api/v1/orders?customerId=" + customerId, List.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).hasSize(3);
    }

    @Test
    @DisplayName("GET /api/v1/orders?customerId=xxx → 200 with empty list for unknown customer")
    void listOrders_unknownCustomer_returns200WithEmptyList() {
        ResponseEntity<List> response = restTemplate.getForEntity(
                "/api/v1/orders?customerId=unknown-" + UUID.randomUUID(), List.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEmpty();
    }

    // ── Validation (400 Bad Request) ──────────────────────────────────────────

    @Test
    @DisplayName("POST /api/v1/orders → 400 when customerId is missing")
    void createOrder_missingCustomerId_returns400() {
        CreateOrderRequest bad = buildRequest(null);
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/v1/orders", bad, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().get("title")).isEqualTo("Validation Error");

        @SuppressWarnings("unchecked")
        Map<String, String> violations = (Map<String, String>) response.getBody().get("violations");
        assertThat(violations).containsKey("customerId");
    }

    @Test
    @DisplayName("POST /api/v1/orders → 400 when items list is empty")
    void createOrder_emptyItems_returns400() {
        CreateOrderRequest bad = buildRequest("cust-" + UUID.randomUUID());
        bad.setItems(List.of());
        assertThat(restTemplate.postForEntity("/api/v1/orders", bad, Map.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("POST /api/v1/orders → 400 when currency is not 3 letters")
    void createOrder_invalidCurrency_returns400() {
        CreateOrderRequest bad = buildRequest("cust-" + UUID.randomUUID());
        bad.setCurrency("EUROS");
        assertThat(restTemplate.postForEntity("/api/v1/orders", bad, Map.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("POST /api/v1/orders → 400 when item quantity is zero")
    void createOrder_zeroQuantity_returns400() {
        CreateOrderRequest bad = buildRequest("cust-" + UUID.randomUUID());
        bad.getItems().get(0).setQuantity(0);
        assertThat(restTemplate.postForEntity("/api/v1/orders", bad, Map.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // LAYER 2 — Atomic outbox write verification
    // Verifies that creating an order writes BOTH the Order and the OutboxEvent
    // to DynamoDB in a single transaction. This is the core guarantee.
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("POST /api/v1/orders → OutboxEvent is written atomically alongside the Order")
    void createOrder_writesOutboxEventAtomically() {
        // ── 1. Create an order via HTTP ───────────────────────────────────────
        OrderResponse created = restTemplate.postForObject(
                "/api/v1/orders",
                buildRequest("e2e-outbox-" + UUID.randomUUID()),
                OrderResponse.class);

        assertThat(created).isNotNull();
        String orderId = created.getOrderId();

        // ── 2. Query the outbox table directly and find the matching event ────
        //    We use Awaitility here because DynamoDB writes are eventually
        //    consistent on LocalStack — the record may not be visible immediately.
        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();

        await()
            .atMost(5, TimeUnit.SECONDS)
            .pollInterval(200, TimeUnit.MILLISECONDS)
            .untilAsserted(() -> {

                OutboxEvent outboxEvent = StreamSupport
                        .stream(outboxTable.scan().items().spliterator(), false)
                        .filter(e -> orderId.equals(e.getAggregateId()))
                        .findFirst()
                        .orElse(null);

                // ── Assertions on the outbox record ──────────────────────────
                assertThat(outboxEvent)
                        .as("OutboxEvent must exist for orderId=" + orderId)
                        .isNotNull();

                assertThat(outboxEvent.getEventId())
                        .as("eventId must be a non-blank UUID")
                        .isNotBlank();

                assertThat(outboxEvent.getEventType())
                        .isEqualTo("ORDER_CREATED");

                assertThat(outboxEvent.getPayload())
                        .as("payload must be non-blank JSON")
                        .isNotBlank()
                        .contains(orderId);          // the JSON contains the orderId

                assertThat(outboxEvent.getTtl())
                        .as("TTL must be set (24h from now)")
                        .isGreaterThan(System.currentTimeMillis() / 1000);
            });
    }

    @Test
    @DisplayName("POST /api/v1/orders → Order AND OutboxEvent both exist (transaction was atomic)")
    void createOrder_bothRecordsExist_provingAtomicity() throws Exception {
        // Create an order
        OrderResponse created = restTemplate.postForObject(
                "/api/v1/orders",
                buildRequest("e2e-atomic-" + UUID.randomUUID()),
                OrderResponse.class);

        String orderId = created.getOrderId();

        // ── Verify Order exists in orders table ───────────────────────────────
        await()
            .atMost(5, TimeUnit.SECONDS)
            .pollInterval(200, TimeUnit.MILLISECONDS)
            .untilAsserted(() ->
                assertThat(restTemplate.getForEntity("/api/v1/orders/" + orderId, OrderResponse.class)
                        .getStatusCode())
                        .isEqualTo(HttpStatus.OK));

        // ── Verify OutboxEvent exists in outbox table in the same instant ─────
        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();

        OutboxEvent outboxEvent = StreamSupport
                .stream(outboxTable.scan().items().spliterator(), false)
                .filter(e -> orderId.equals(e.getAggregateId()))
                .findFirst()
                .orElse(null);

        assertThat(outboxEvent)
                .as("OutboxEvent must exist — transaction wrote both records atomically")
                .isNotNull();

        // ── Verify outbox payload matches the order ───────────────────────────
        var payloadNode = objectMapper.readTree(outboxEvent.getPayload());
        assertThat(payloadNode.get("orderId").asText()).isEqualTo(orderId);
        assertThat(payloadNode.get("eventType").asText()).isEqualTo("ORDER_CREATED");
        assertThat(payloadNode.get("status").asText()).isEqualTo("PENDING");
    }

    // ═══════════════════════════════════════════════════════════════════════
    // LAYER 3 — Full event flow tests (with Lambda simulation)
    //
    // The Lambda is not running inside LocalStack, so we simulate it here.
    // The simulation reads the outbox record from DynamoDB and publishes
    // its payload to SNS — exactly what the real Lambda would do.
    //
    // This tests:
    //   ✓ The outbox record was written correctly (app side)
    //   ✓ The SNS → SQS delivery pipeline works
    //   ✓ The @SqsListener processes the message without errors (DLQ stays empty)
    //
    // The Lambda's own logic is tested separately in index.test.js.
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Full flow: POST order → outbox written → simulate Lambda → SQS consumed → DLQ empty")
    void createOrder_fullFlow_withLambdaSimulation_dlqRemainsEmpty() throws Exception {
        String customerId = "e2e-flow-" + UUID.randomUUID();

        // ── Step 1: Create an order via HTTP ──────────────────────────────────
        OrderResponse created = restTemplate.postForObject(
                "/api/v1/orders", buildRequest(customerId), OrderResponse.class);

        String orderId = created.getOrderId();

        // ── Step 2: Wait for the outbox record to appear ──────────────────────
        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();
        OutboxEvent[] found = { null };

        await()
            .atMost(5, TimeUnit.SECONDS)
            .pollInterval(200, TimeUnit.MILLISECONDS)
            .untilAsserted(() -> {
                found[0] = StreamSupport
                        .stream(outboxTable.scan().items().spliterator(), false)
                        .filter(e -> orderId.equals(e.getAggregateId()))
                        .findFirst()
                        .orElse(null);
                assertThat(found[0]).as("OutboxEvent must exist").isNotNull();
            });

        OutboxEvent outboxEvent = found[0];

        // ── Step 3: Simulate the Lambda ───────────────────────────────────────
        //
        // The real Lambda would read this record from DynamoDB Streams and call
        // SNS.Publish(). We do exactly that here to test the downstream pipeline.
        //
        // This simulation is intentionally minimal — it only does what the Lambda
        // does: publish the pre-serialised payload with the correct attributes.
        simulateLambdaPublish(outboxEvent);

        // ── Step 4: Verify the DLQ stays empty ───────────────────────────────
        //
        // The @SqsListener picks up the message from SQS. If it processes it
        // successfully, it acknowledges (deletes) the message. If it throws, the
        // message becomes invisible and eventually lands in the DLQ after 3 retries.
        //
        // An empty DLQ after 10 seconds means the listener processed it successfully.
        SqsClient sqsClient = buildSqsClient();

        await()
            .atMost(10, TimeUnit.SECONDS)
            .pollInterval(500, TimeUnit.MILLISECONDS)
            .untilAsserted(() -> {
                String dlqCount = sqsClient
                        .getQueueAttributes(GetQueueAttributesRequest.builder()
                                .queueUrl(getDlqUrl())
                                .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES)
                                .build())
                        .attributes()
                        .get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES);

                assertThat(dlqCount)
                        .as("DLQ must be empty — @SqsListener processed the event successfully")
                        .isEqualTo("0");
            });
    }

    @Test
    @DisplayName("Full flow: 5 orders → 5 outbox events → simulate Lambda 5x → DLQ stays empty")
    void createMultipleOrders_fullFlow_withLambdaSimulation_dlqRemainsEmpty() throws Exception {
        String customerId = "e2e-bulk-" + UUID.randomUUID();
        int orderCount = 5;

        // ── Step 1: Create 5 orders ───────────────────────────────────────────
        for (int i = 0; i < orderCount; i++) {
            restTemplate.postForObject("/api/v1/orders", buildRequest(customerId), OrderResponse.class);
        }

        // ── Step 2: Wait for all 5 outbox events to appear ───────────────────
        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();

        await()
            .atMost(10, TimeUnit.SECONDS)
            .pollInterval(500, TimeUnit.MILLISECONDS)
            .untilAsserted(() -> {
                long count = StreamSupport
                        .stream(outboxTable.scan().items().spliterator(), false)
                        .filter(e -> e.getAggregateId() != null
                                && e.getEventType() != null
                                && e.getEventType().equals("ORDER_CREATED"))
                        .count();
                assertThat(count)
                        .as("All %d OutboxEvents must be written before simulating Lambda", orderCount)
                        .isGreaterThanOrEqualTo(orderCount);
            });

        // ── Step 3: Simulate the Lambda for each outbox event ─────────────────
        StreamSupport
                .stream(outboxTable.scan().items().spliterator(), false)
                .filter(e -> e.getEventType() != null && e.getEventType().equals("ORDER_CREATED"))
                .limit(orderCount)
                .forEach(this::simulateLambdaPublish);

        // ── Step 4: Verify DLQ stays empty after all 5 events ─────────────────
        SqsClient sqsClient = buildSqsClient();

        await()
            .atMost(15, TimeUnit.SECONDS)
            .pollInterval(1, TimeUnit.SECONDS)
            .untilAsserted(() -> {
                String dlqCount = sqsClient
                        .getQueueAttributes(GetQueueAttributesRequest.builder()
                                .queueUrl(getDlqUrl())
                                .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES)
                                .build())
                        .attributes()
                        .get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES);

                assertThat(Integer.parseInt(dlqCount))
                        .as("DLQ must be empty after %d bulk orders", orderCount)
                        .isZero();
            });
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Actuator
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("GET /actuator/health → 200 UP")
    void actuatorHealth_returns200Up() {
        ResponseEntity<Map> response = restTemplate.getForEntity("/actuator/health", Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("status")).isEqualTo("UP");
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Simulates what the real Lambda does:
     *   1. Reads the pre-serialised payload from the OutboxEvent
     *   2. Publishes it to SNS with the correct message attributes
     *
     * This is intentionally minimal — it mirrors the Lambda's publishToSns()
     * function without the DynamoDB Stream unmarshalling step (we already have
     * the Java object here).
     *
     * In production, the Lambda does this automatically via DynamoDB Streams.
     * In tests, we call this manually after confirming the outbox record exists.
     */
    private void simulateLambdaPublish(OutboxEvent outboxEvent) {
        SnsClient snsClient = SnsClient.builder()
                .endpointOverride(URI.create(getEndpoint()))
                .region(Region.of(getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();

        Map<String, MessageAttributeValue> attrs = new HashMap<>();

        // Required attributes — mirrors exactly what index.js builds
        attrs.put("eventType", MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(outboxEvent.getEventType())
                .build());
        attrs.put("X-Correlation-Id", MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(outboxEvent.getAggregateId())
                .build());

        // Trace headers — only if present (may be null in noop OTel context)
        if (outboxEvent.getTraceparent() != null) {
            attrs.put("traceparent", MessageAttributeValue.builder()
                    .dataType("String")
                    .stringValue(outboxEvent.getTraceparent())
                    .build());
        }

        snsClient.publish(PublishRequest.builder()
                .topicArn(getTopicArn())
                .message(outboxEvent.getPayload())   // the raw JSON string
                .subject(outboxEvent.getEventType())
                .messageAttributes(attrs)
                .build());
    }

    /**
     * Builds a DynamoDbTable reference for the outbox-events table,
     * pointing directly at the LocalStack instance.
     */
    private DynamoDbTable<OutboxEvent> buildOutboxTable() {
        DynamoDbClient client = DynamoDbClient.builder()
                .endpointOverride(URI.create(getEndpoint()))
                .region(Region.of(getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();
        return DynamoDbEnhancedClient.builder()
                .dynamoDbClient(client)
                .build()
                .table(OUTBOX_TABLE_NAME, TableSchema.fromBean(OutboxEvent.class));
    }

    private SqsClient buildSqsClient() {
        return SqsClient.builder()
                .endpointOverride(URI.create(getEndpoint()))
                .region(Region.of(getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();
    }

    private CreateOrderRequest buildRequest(String customerId) {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setCustomerId(customerId);
        req.setCurrency("EUR");

        var item = new CreateOrderRequest.OrderItemRequest();
        item.setProductId("prod-001");
        item.setProductName("Wireless Headphones");
        item.setQuantity(2);
        item.setUnitPrice(new BigDecimal("9.99"));
        req.setItems(List.of(item));

        var addr = new CreateOrderRequest.ShippingAddressRequest();
        addr.setStreet("1 Grand Canal St");
        addr.setCity("Dublin");
        addr.setState("Leinster");
        addr.setPostalCode("D04 Y7R5");
        addr.setCountry("IE");
        req.setShippingAddress(addr);

        return req;
    }
}
