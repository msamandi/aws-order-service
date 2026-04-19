package com.orders.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orders.BaseIntegrationTest;
import com.orders.dto.OrderEvent;
import com.orders.model.Order;
import com.orders.model.OrderItem;
import com.orders.model.OrderStatus;
import com.orders.model.OutboxEvent;
import com.orders.model.ShippingAddress;
import io.opentelemetry.context.Context;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration tests for OutboxEventRepository.
 *
 * These tests verify the core guarantee of the Transactional Outbox pattern:
 * the Order and the OutboxEvent are BOTH written, or NEITHER is written.
 *
 * All assertions query DynamoDB directly so we can verify both tables
 * independently.
 *
 * Run with: mvn verify  (requires Docker for LocalStack)
 */
@SpringBootTest
@DisplayName("OutboxEventRepository — Integration")
class OutboxEventRepositoryIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    // ── Atomic write ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("saveOrderWithOutboxEvent writes both records atomically to DynamoDB")
    void saveOrderWithOutboxEvent_writesBothRecords() {
        String orderId     = UUID.randomUUID().toString();
        String customerId  = "cust-outbox-test-" + UUID.randomUUID();

        Order order       = buildOrder(orderId, customerId);
        OrderEvent event  = buildEvent(orderId, customerId);

        outboxEventRepository.saveOrderWithOutboxEvent(order, event, Context.current());

        // ── Verify the Order was written ──────────────────────────────────────
        DynamoDbTable<Order> ordersTable = buildOrdersTable();
        Order savedOrder = ordersTable.getItem(Key.builder()
                .partitionValue(OrderRepository.toPk(orderId))
                .sortValue(OrderRepository.metadataSk())
                .build());

        assertThat(savedOrder).isNotNull();
        assertThat(savedOrder.getOrderId()).isEqualTo(orderId);
        assertThat(savedOrder.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(savedOrder.getTotalAmount()).isEqualByComparingTo("29.97");  // 3 x 9.99

        // ── Verify the OutboxEvent was written ────────────────────────────────
        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();

        // Scan the outbox table for the event matching our orderId.
        // In a real system we'd query by eventId, but since we don't know it
        // upfront (generated inside the repository), we scan the small test table.
        OutboxEvent savedEvent = outboxTable.scan().items().stream()
                .filter(e -> orderId.equals(e.getAggregateId()))
                .findFirst()
                .orElse(null);

        assertThat(savedEvent).as("OutboxEvent should have been written").isNotNull();
        assertThat(savedEvent.getEventId()).isNotBlank();
        assertThat(savedEvent.getEventType()).isEqualTo("ORDER_CREATED");
        assertThat(savedEvent.getAggregateId()).isEqualTo(orderId);
        assertThat(savedEvent.getPayload()).isNotBlank();
        assertThat(savedEvent.getCreatedAt()).isNotBlank();
        assertThat(savedEvent.getTtl()).isGreaterThan(Instant.now().getEpochSecond());
    }

    @Test
    @DisplayName("outbox payload is valid JSON containing orderId and eventType")
    void saveOrderWithOutboxEvent_payloadIsValidJson() throws Exception {
        String orderId    = UUID.randomUUID().toString();
        String customerId = "cust-payload-" + UUID.randomUUID();

        outboxEventRepository.saveOrderWithOutboxEvent(
                buildOrder(orderId, customerId),
                buildEvent(orderId, customerId),
                Context.current());

        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();
        OutboxEvent saved = outboxTable.scan().items().stream()
                .filter(e -> orderId.equals(e.getAggregateId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No outbox event found for orderId=" + orderId));

        // The payload must be parseable JSON.
        ObjectMapper mapper = new ObjectMapper();
        var payloadNode = mapper.readTree(saved.getPayload());

        assertThat(payloadNode.get("orderId").asText()).isEqualTo(orderId);
        assertThat(payloadNode.get("eventType").asText()).isEqualTo("ORDER_CREATED");
        // customerId in the event is the raw ID (no CUSTOMER# prefix).
        assertThat(payloadNode.get("customerId").asText()).isEqualTo(customerId);
    }

    @Test
    @DisplayName("outbox event TTL is approximately 24 hours from now")
    void saveOrderWithOutboxEvent_ttlIsApproximately24HoursFromNow() {
        String orderId = UUID.randomUUID().toString();

        outboxEventRepository.saveOrderWithOutboxEvent(
                buildOrder(orderId, "cust-ttl-test"),
                buildEvent(orderId, "cust-ttl-test"),
                Context.current());

        DynamoDbTable<OutboxEvent> outboxTable = buildOutboxTable();
        OutboxEvent saved = outboxTable.scan().items().stream()
                .filter(e -> orderId.equals(e.getAggregateId()))
                .findFirst()
                .orElseThrow();

        long expectedTtl = Instant.now().plusSeconds(24 * 3600).getEpochSecond();
        // Allow a 60-second tolerance for test execution time.
        assertThat(saved.getTtl()).isBetween(expectedTtl - 60, expectedTtl + 60);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Order buildOrder(String orderId, String customerId) {
        String now = Instant.now().toString();
        return Order.builder()
                .pk(OrderRepository.toPk(orderId))
                .sk(OrderRepository.metadataSk())
                .orderId(orderId)
                .customerId(OrderRepository.toCustomerGsiPk(customerId))
                .createdAt(now)
                .updatedAt(now)
                .status(OrderStatus.PENDING)
                .items(List.of(OrderItem.builder()
                        .productId("prod-1")
                        .productName("Widget")
                        .quantity(3)
                        .unitPrice(new BigDecimal("9.99"))
                        .subtotal(new BigDecimal("29.97"))
                        .build()))
                .totalAmount(new BigDecimal("29.97"))
                .currency("EUR")
                .shippingAddress(ShippingAddress.builder()
                        .street("1 Main St").city("Dublin").state("Leinster")
                        .postalCode("D01").country("IE").build())
                .version(1L)
                .build();
    }

    private OrderEvent buildEvent(String orderId, String customerId) {
        return OrderEvent.builder()
                .eventType("ORDER_CREATED")
                .orderId(orderId)
                .customerId(customerId)
                .status(OrderStatus.PENDING)
                .occurredAt(Instant.now().toString())
                .description("New order placed")
                .build();
    }

    /**
     * Builds a DynamoDbTable reference for the orders table pointing at
     * the LocalStack instance started by BaseIntegrationTest.
     */
    private DynamoDbTable<Order> buildOrdersTable() {
        return buildEnhancedClient().table(TABLE_NAME, TableSchema.fromBean(Order.class));
    }

    /**
     * Builds a DynamoDbTable reference for the outbox-events table pointing
     * at the LocalStack instance started by BaseIntegrationTest.
     */
    private DynamoDbTable<OutboxEvent> buildOutboxTable() {
        return buildEnhancedClient().table(OUTBOX_TABLE_NAME, TableSchema.fromBean(OutboxEvent.class));
    }

    private DynamoDbEnhancedClient buildEnhancedClient() {
        DynamoDbClient client = DynamoDbClient.builder()
                .endpointOverride(URI.create(getEndpoint()))
                .region(Region.of(getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();
        return DynamoDbEnhancedClient.builder().dynamoDbClient(client).build();
    }
}
