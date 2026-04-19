package com.orders.service;

import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderEvent;
import com.orders.dto.OrderResponse;
import com.orders.exception.OrderNotFoundException;
import com.orders.model.Order;
import com.orders.model.OrderStatus;
import com.orders.repository.OrderRepository;
import com.orders.repository.OutboxEventRepository;
import io.opentelemetry.context.Context;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for OrderService.
 *
 * Changes from the old version:
 *   - OrderEventPublisher mock replaced with OutboxEventRepository mock.
 *   - Verifies saveOrderWithOutboxEvent() is called (not publish()).
 *   - No @Async context capture to verify — the service now passes
 *     Context.current() directly to the outbox repository.
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock OrderRepository        orderRepository;
    @Mock OutboxEventRepository  outboxEventRepository;

    @InjectMocks OrderService orderService;

    private CreateOrderRequest request;

    @BeforeEach
    void setUp() {
        request = new CreateOrderRequest();
        request.setCustomerId("cust-1");
        request.setCurrency("EUR");

        var item = new CreateOrderRequest.OrderItemRequest();
        item.setProductId("prod-1");
        item.setProductName("Widget");
        item.setQuantity(3);
        item.setUnitPrice(new BigDecimal("10.00"));
        request.setItems(List.of(item));

        var addr = new CreateOrderRequest.ShippingAddressRequest();
        addr.setStreet("1 Main St"); addr.setCity("Dublin");
        addr.setState("Leinster"); addr.setPostalCode("D01"); addr.setCountry("IE");
        request.setShippingAddress(addr);
    }

    // ── createOrder ───────────────────────────────────────────────────────────

    @Test
    void createOrder_writesOutboxEventAtomically_notDirectPublish() {
        // OutboxEventRepository.saveOrderWithOutboxEvent() is now the single
        // write point — orderRepository.save() is NO LONGER called directly.
        // The transactional write happens inside OutboxEventRepository.
        doNothing().when(outboxEventRepository)
                .saveOrderWithOutboxEvent(any(Order.class), any(OrderEvent.class), any(Context.class));

        OrderResponse resp = orderService.createOrder(request);

        assertThat(resp.getOrderId()).isNotBlank();
        assertThat(resp.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(resp.getTotalAmount()).isEqualByComparingTo("30.00");  // 3 x 10.00
        assertThat(resp.getCurrency()).isEqualTo("EUR");

        // The transactional outbox write must be called exactly once.
        verify(outboxEventRepository, times(1))
                .saveOrderWithOutboxEvent(any(Order.class), any(OrderEvent.class), any(Context.class));

        // orderRepository.save() must NOT be called directly — it would bypass
        // the atomic transaction guarantee.
        verify(orderRepository, never()).save(any());
    }

    @Test
    void createOrder_outboxEventHasCorrectType_and_customerId() {
        doNothing().when(outboxEventRepository)
                .saveOrderWithOutboxEvent(any(Order.class), any(OrderEvent.class), any(Context.class));

        orderService.createOrder(request);

        // Capture the OrderEvent passed to the outbox repository.
        ArgumentCaptor<OrderEvent> eventCaptor = ArgumentCaptor.forClass(OrderEvent.class);
        verify(outboxEventRepository).saveOrderWithOutboxEvent(
                any(Order.class), eventCaptor.capture(), any(Context.class));

        OrderEvent captured = eventCaptor.getValue();
        assertThat(captured.getEventType()).isEqualTo("ORDER_CREATED");
        // customerId in the event should be the raw ID (no CUSTOMER# prefix).
        assertThat(captured.getCustomerId()).isEqualTo("cust-1");
        assertThat(captured.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(captured.getOrderId()).isNotBlank();
    }

    @Test
    void createOrder_orderPassedToOutbox_hasCorrectFields() {
        doNothing().when(outboxEventRepository)
                .saveOrderWithOutboxEvent(any(Order.class), any(OrderEvent.class), any(Context.class));

        orderService.createOrder(request);

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(outboxEventRepository).saveOrderWithOutboxEvent(
                orderCaptor.capture(), any(OrderEvent.class), any(Context.class));

        Order captured = orderCaptor.getValue();
        assertThat(captured.getOrderId()).isNotBlank();
        assertThat(captured.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(captured.getTotalAmount()).isEqualByComparingTo("30.00");
        // customerId stored with CUSTOMER# prefix for GSI key scheme.
        assertThat(captured.getCustomerId()).isEqualTo("CUSTOMER#cust-1");
        assertThat(captured.getVersion()).isEqualTo(1L);
    }

    // ── getOrder ──────────────────────────────────────────────────────────────

    @Test
    void getOrder_existingOrder_returnsResponse() {
        Order order = minimalOrder("order-123");
        when(orderRepository.findById("order-123")).thenReturn(Optional.of(order));

        OrderResponse resp = orderService.getOrder("order-123");

        assertThat(resp.getOrderId()).isEqualTo("order-123");
        assertThat(resp.getCustomerId()).isEqualTo("cust-1");  // prefix stripped in response
    }

    @Test
    void getOrder_missingOrder_throwsNotFoundException() {
        when(orderRepository.findById("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOrder("nope"))
                .isInstanceOf(OrderNotFoundException.class)
                .hasMessageContaining("nope");
    }

    // ── getOrdersByCustomer ───────────────────────────────────────────────────

    @Test
    void getOrdersByCustomer_delegatesToRepository() {
        when(orderRepository.findByCustomerId("cust-1"))
                .thenReturn(List.of(minimalOrder("o1"), minimalOrder("o2")));

        List<OrderResponse> results = orderService.getOrdersByCustomer("cust-1");

        assertThat(results).hasSize(2);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Order minimalOrder(String orderId) {
        var addr = com.orders.model.ShippingAddress.builder()
                .street("1 Main St").city("Dublin").state("Leinster")
                .postalCode("D01").country("IE").build();
        return Order.builder()
                .pk(OrderRepository.toPk(orderId))
                .sk(OrderRepository.metadataSk())
                .orderId(orderId)
                .customerId("CUSTOMER#cust-1")
                .status(OrderStatus.PENDING)
                .items(List.of())
                .totalAmount(BigDecimal.TEN)
                .currency("EUR")
                .shippingAddress(addr)
                .createdAt("2024-01-01T00:00:00Z")
                .updatedAt("2024-01-01T00:00:00Z")
                .version(1L)
                .build();
    }
}
