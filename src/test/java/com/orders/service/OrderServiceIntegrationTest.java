package com.orders.service;

import com.orders.BaseIntegrationTest;
import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderResponse;
import com.orders.exception.OrderNotFoundException;
import com.orders.model.OrderStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration tests for OrderService.
 *
 * Tests the full service layer with:
 *  - Real DynamoDB (LocalStack) for persistence
 *  - Real SNS (LocalStack) for event publishing
 *
 * The @SqsListener is disabled to keep tests focused on the service layer
 * and to prevent message consumption from interfering with SQS assertions
 * in the E2E tests.
 *
 * Run with: mvn verify
 */
@SpringBootTest(properties = "spring.cloud.aws.sqs.listener.auto-startup=false")
@DisplayName("OrderService — Integration")
class OrderServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private OrderService orderService;

    // ── createOrder ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("createOrder() returns a response with a generated orderId")
    void createOrder_returnsResponseWithOrderId() {
        OrderResponse response = orderService.createOrder(buildRequest("cust-" + UUID.randomUUID()));

        assertThat(response.getOrderId()).isNotBlank();
        assertThat(response.getOrderId()).hasSize(36); // UUID format
    }

    @Test
    @DisplayName("createOrder() sets status to PENDING")
    void createOrder_setsStatusToPending() {
        OrderResponse response = orderService.createOrder(buildRequest("cust-" + UUID.randomUUID()));

        assertThat(response.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    @DisplayName("createOrder() calculates totalAmount correctly")
    void createOrder_calculatesTotalCorrectly() {
        // 2 x 9.99 + 3 x 4.99 = 19.98 + 14.97 = 34.95
        CreateOrderRequest request = buildRequest("cust-" + UUID.randomUUID());
        var item2 = new CreateOrderRequest.OrderItemRequest();
        item2.setProductId("p2");
        item2.setProductName("Cable");
        item2.setQuantity(3);
        item2.setUnitPrice(new BigDecimal("4.99"));
        request.setItems(List.of(request.getItems().get(0), item2));

        OrderResponse response = orderService.createOrder(request);

        assertThat(response.getTotalAmount()).isEqualByComparingTo("34.95");
    }

    @Test
    @DisplayName("createOrder() persists to DynamoDB (verified by getOrder)")
    void createOrder_persistsOrder() {
        String customerId = "cust-persist-" + UUID.randomUUID();
        OrderResponse created = orderService.createOrder(buildRequest(customerId));

        // If this doesn't throw, the order was persisted
        OrderResponse fetched = orderService.getOrder(created.getOrderId());

        assertThat(fetched.getOrderId()).isEqualTo(created.getOrderId());
        assertThat(fetched.getCustomerId()).isEqualTo(customerId);
        assertThat(fetched.getTotalAmount()).isEqualByComparingTo(created.getTotalAmount());
    }

    @Test
    @DisplayName("createOrder() sets createdAt and updatedAt timestamps")
    void createOrder_setsTimestamps() {
        OrderResponse response = orderService.createOrder(buildRequest("cust-" + UUID.randomUUID()));

        assertThat(response.getCreatedAt()).isNotBlank();
        assertThat(response.getUpdatedAt()).isNotBlank();
        assertThat(response.getCreatedAt()).isEqualTo(response.getUpdatedAt());
    }

    // ── getOrder ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("getOrder() returns the correct order after creation")
    void getOrder_returnsCorrectData() {
        String customerId = "cust-get-" + UUID.randomUUID();
        OrderResponse created = orderService.createOrder(buildRequest(customerId));

        OrderResponse found = orderService.getOrder(created.getOrderId());

        assertThat(found.getOrderId()).isEqualTo(created.getOrderId());
        assertThat(found.getCustomerId()).isEqualTo(customerId);
        assertThat(found.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(found.getCurrency()).isEqualTo("EUR");
        assertThat(found.getItems()).hasSize(1);
    }

    @Test
    @DisplayName("getOrder() throws OrderNotFoundException for unknown orderId")
    void getOrder_unknownId_throwsNotFoundException() {
        assertThatThrownBy(() -> orderService.getOrder("non-existent-" + UUID.randomUUID()))
                .isInstanceOf(OrderNotFoundException.class)
                .hasMessageContaining("Order not found");
    }

    // ── getOrdersByCustomer ───────────────────────────────────────────────────

    @Test
    @DisplayName("getOrdersByCustomer() returns all orders for the customer")
    void getOrdersByCustomer_returnsAllOrders() {
        String customerId = "cust-list-" + UUID.randomUUID();

        orderService.createOrder(buildRequest(customerId));
        orderService.createOrder(buildRequest(customerId));
        orderService.createOrder(buildRequest(customerId));

        List<OrderResponse> orders = orderService.getOrdersByCustomer(customerId);

        assertThat(orders).hasSize(3);
        assertThat(orders).allMatch(o -> o.getCustomerId().equals(customerId));
    }

    @Test
    @DisplayName("getOrdersByCustomer() returns empty list for customer with no orders")
    void getOrdersByCustomer_noOrders_returnsEmptyList() {
        List<OrderResponse> orders = orderService.getOrdersByCustomer("unknown-" + UUID.randomUUID());
        assertThat(orders).isEmpty();
    }

    @Test
    @DisplayName("getOrdersByCustomer() does not return orders from other customers")
    void getOrdersByCustomer_isolatesCustomers() {
        String customerId    = "cust-iso-" + UUID.randomUUID();
        String otherCustomer = "other-iso-" + UUID.randomUUID();

        orderService.createOrder(buildRequest(customerId));
        orderService.createOrder(buildRequest(otherCustomer));

        List<OrderResponse> myOrders = orderService.getOrdersByCustomer(customerId);

        assertThat(myOrders).hasSize(1);
        assertThat(myOrders.get(0).getCustomerId()).isEqualTo(customerId);
    }

    // ── Test data builder ─────────────────────────────────────────────────────

    private CreateOrderRequest buildRequest(String customerId) {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setCustomerId(customerId);
        req.setCurrency("EUR");

        var item = new CreateOrderRequest.OrderItemRequest();
        item.setProductId("prod-1");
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
