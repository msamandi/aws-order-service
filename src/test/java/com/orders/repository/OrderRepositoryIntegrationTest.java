package com.orders.repository;

import com.orders.BaseIntegrationTest;
import com.orders.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration tests for OrderRepository against a real DynamoDB (via LocalStack).
 *
 * The SQS listener is disabled here because we only test the persistence layer —
 * no messaging is needed and it avoids a Spring Cloud AWS startup race condition.
 *
 * Run with: mvn verify  (uses maven-failsafe)
 */
@SpringBootTest(properties = "spring.cloud.aws.sqs.listener.auto-startup=false")
@DisplayName("OrderRepository — DynamoDB Integration")
class OrderRepositoryIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private OrderRepository orderRepository;

    private String uniqueOrderId;
    private String uniqueCustomerId;

    @BeforeEach
    void setUp() {
        // Each test uses a unique ID to avoid cross-test data interference
        uniqueOrderId    = "order-" + UUID.randomUUID();
        uniqueCustomerId = "customer-" + UUID.randomUUID();
    }

    // ── save + findById ───────────────────────────────────────────────────────

    @Test
    @DisplayName("save() persists an order and findById() retrieves it")
    void save_and_findById_roundTrip() {
        Order order = buildOrder(uniqueOrderId, uniqueCustomerId);

        orderRepository.save(order);

        Optional<Order> found = orderRepository.findById(uniqueOrderId);
        assertThat(found).isPresent();

        Order retrieved = found.get();
        assertThat(retrieved.getOrderId()).isEqualTo(uniqueOrderId);
        assertThat(retrieved.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(retrieved.getTotalAmount()).isEqualByComparingTo("99.98");
        assertThat(retrieved.getCurrency()).isEqualTo("EUR");
        assertThat(retrieved.getItems()).hasSize(1);
        assertThat(retrieved.getShippingAddress().getCity()).isEqualTo("Dublin");
    }

    @Test
    @DisplayName("findById() returns empty Optional for unknown orderId")
    void findById_unknownId_returnsEmpty() {
        Optional<Order> result = orderRepository.findById("non-existent-" + UUID.randomUUID());
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("save() stores all item fields correctly")
    void save_preservesItemDetails() {
        Order order = buildOrder(uniqueOrderId, uniqueCustomerId);
        orderRepository.save(order);

        Order found = orderRepository.findById(uniqueOrderId).orElseThrow();

        OrderItem item = found.getItems().get(0);
        assertThat(item.getProductId()).isEqualTo("prod-001");
        assertThat(item.getProductName()).isEqualTo("Wireless Headphones");
        assertThat(item.getQuantity()).isEqualTo(2);
        assertThat(item.getUnitPrice()).isEqualByComparingTo("49.99");
        assertThat(item.getSubtotal()).isEqualByComparingTo("99.98");
    }

    @Test
    @DisplayName("save() stores the shipping address correctly")
    void save_preservesShippingAddress() {
        orderRepository.save(buildOrder(uniqueOrderId, uniqueCustomerId));

        Order found = orderRepository.findById(uniqueOrderId).orElseThrow();

        ShippingAddress addr = found.getShippingAddress();
        assertThat(addr.getStreet()).isEqualTo("1 Grand Canal St");
        assertThat(addr.getCity()).isEqualTo("Dublin");
        assertThat(addr.getCountry()).isEqualTo("IE");
    }

    // ── findByCustomerId (GSI) ────────────────────────────────────────────────

    @Test
    @DisplayName("findByCustomerId() returns all orders for the customer via GSI")
    void findByCustomerId_returnsAllCustomerOrders() {
        String orderId2 = "order-" + UUID.randomUUID();

        orderRepository.save(buildOrder(uniqueOrderId, uniqueCustomerId));
        orderRepository.save(buildOrder(orderId2, uniqueCustomerId));

        List<Order> results = orderRepository.findByCustomerId(uniqueCustomerId);

        assertThat(results).hasSize(2);
        assertThat(results)
                .extracting(Order::getOrderId)
                .containsExactlyInAnyOrder(uniqueOrderId, orderId2);
    }

    @Test
    @DisplayName("findByCustomerId() does NOT return orders from other customers")
    void findByCustomerId_isolatesCustomerData() {
        String otherCustomerId = "other-" + UUID.randomUUID();

        orderRepository.save(buildOrder(uniqueOrderId, uniqueCustomerId));
        orderRepository.save(buildOrder("order-" + UUID.randomUUID(), otherCustomerId));

        List<Order> results = orderRepository.findByCustomerId(uniqueCustomerId);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getOrderId()).isEqualTo(uniqueOrderId);
    }

    @Test
    @DisplayName("findByCustomerId() returns empty list for customer with no orders")
    void findByCustomerId_noOrders_returnsEmptyList() {
        List<Order> results = orderRepository.findByCustomerId("unknown-customer-" + UUID.randomUUID());
        assertThat(results).isEmpty();
    }

    // ── update ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("update() changes the order status in DynamoDB")
    void update_changesStatus() {
        orderRepository.save(buildOrder(uniqueOrderId, uniqueCustomerId));

        Order saved = orderRepository.findById(uniqueOrderId).orElseThrow();
        saved.setStatus(OrderStatus.CONFIRMED);
        saved.setUpdatedAt(Instant.now().toString());
        orderRepository.update(saved);

        Order updated = orderRepository.findById(uniqueOrderId).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    }

    // ── Key helpers ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("toPk() produces the expected ORDER# prefix")
    void toPk_producesCorrectFormat() {
        assertThat(OrderRepository.toPk("abc")).isEqualTo("ORDER#abc");
    }

    @Test
    @DisplayName("toCustomerGsiPk() produces the expected CUSTOMER# prefix")
    void toCustomerGsiPk_producesCorrectFormat() {
        assertThat(OrderRepository.toCustomerGsiPk("xyz")).isEqualTo("CUSTOMER#xyz");
    }

    // ── Test data builder ─────────────────────────────────────────────────────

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
                        .productId("prod-001")
                        .productName("Wireless Headphones")
                        .quantity(2)
                        .unitPrice(new BigDecimal("49.99"))
                        .subtotal(new BigDecimal("99.98"))
                        .build()))
                .totalAmount(new BigDecimal("99.98"))
                .currency("EUR")
                .shippingAddress(ShippingAddress.builder()
                        .street("1 Grand Canal St")
                        .city("Dublin")
                        .state("Leinster")
                        .postalCode("D04 Y7R5")
                        .country("IE")
                        .build())
                .version(1L)
                .build();
    }
}
