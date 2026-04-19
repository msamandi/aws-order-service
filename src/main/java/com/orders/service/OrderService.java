package com.orders.service;

import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderEvent;
import com.orders.dto.OrderResponse;
import com.orders.exception.OrderNotFoundException;
import com.orders.model.Order;
import com.orders.model.OrderItem;
import com.orders.model.OrderStatus;
import com.orders.model.ShippingAddress;
import com.orders.repository.OrderRepository;
import com.orders.repository.OutboxEventRepository;
import io.opentelemetry.context.Context;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Business logic for Order management.
 *
 * <h2>Outbox pattern — how order creation works now</h2>
 *
 * OLD (race condition):
 * <pre>
 *   orderRepository.save(order)    → DynamoDB write
 *   eventPublisher.publish(event)  → SNS call (could fail AFTER the DynamoDB write)
 * </pre>
 *
 * NEW (atomic guarantee):
 * <pre>
 *   outboxEventRepository.saveOrderWithOutboxEvent(order, event, ctx)
 *     └─ DynamoDB TransactWriteItems:
 *           a. PUT order  into orders table   ─┐
 *           b. PUT event  into outbox table   ─┘ both commit or neither does
 *   ↓
 *   DynamoDB Streams fires on the outbox INSERT
 *   ↓
 *   Lambda reads the stream record and publishes to SNS   (guaranteed delivery)
 * </pre>
 *
 * <h2>Trace context</h2>
 * {@code Context.current()} is captured synchronously on the HTTP thread and
 * stored inside the OutboxEvent record.  The Lambda re-injects it into the SNS
 * message attributes, giving a single unbroken trace from HTTP request through
 * to the SQS consumer.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OutboxEventRepository outboxEventRepository;

    // ──────────────────────────────────────────────────────────────────────────
    // Commands
    // ──────────────────────────────────────────────────────────────────────────

    public OrderResponse createOrder(CreateOrderRequest request) {
        String orderId = UUID.randomUUID().toString();
        String now     = Instant.now().toString();

        List<OrderItem> items = request.getItems().stream()
                .map(i -> OrderItem.builder()
                        .productId(i.getProductId())
                        .productName(i.getProductName())
                        .quantity(i.getQuantity())
                        .unitPrice(i.getUnitPrice())
                        .subtotal(i.getUnitPrice().multiply(BigDecimal.valueOf(i.getQuantity())))
                        .build())
                .collect(Collectors.toList());

        BigDecimal total = items.stream()
                .map(OrderItem::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        var addr = request.getShippingAddress();
        ShippingAddress shippingAddress = ShippingAddress.builder()
                .street(addr.getStreet())
                .city(addr.getCity())
                .state(addr.getState())
                .postalCode(addr.getPostalCode())
                .country(addr.getCountry())
                .build();

        Order order = Order.builder()
                .pk(OrderRepository.toPk(orderId))
                .sk(OrderRepository.metadataSk())
                .orderId(orderId)
                .customerId(OrderRepository.toCustomerGsiPk(request.getCustomerId()))
                .createdAt(now)
                .updatedAt(now)
                .status(OrderStatus.PENDING)
                .items(items)
                .totalAmount(total)
                .currency(request.getCurrency())
                .shippingAddress(shippingAddress)
                .version(1L)
                .build();

        OrderEvent event = OrderEvent.builder()
                .eventType("ORDER_CREATED")
                .orderId(orderId)
                .customerId(request.getCustomerId())  // raw ID (no prefix) in events
                .status(OrderStatus.PENDING)
                .occurredAt(now)
                .description("New order placed")
                .build();

        // Capture the OTel context on the HTTP thread so it can be stored in the
        // OutboxEvent record and later forwarded by the Lambda to SNS.
        // Unlike the old @Async pattern, there is no thread boundary here — the
        // context is stored for the Lambda (a separate process) to use later.
        outboxEventRepository.saveOrderWithOutboxEvent(order, event, Context.current());

        log.info("Order created and outbox event written atomically: orderId={}", orderId);
        return toResponse(order);
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Queries
    // ──────────────────────────────────────────────────────────────────────────

    public OrderResponse getOrder(String orderId) {
        return orderRepository.findById(orderId)
                .map(this::toResponse)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    public List<OrderResponse> getOrdersByCustomer(String customerId) {
        return orderRepository.findByCustomerId(customerId)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Mapping helper
    // ──────────────────────────────────────────────────────────────────────────

    private OrderResponse toResponse(Order o) {
        List<OrderResponse.OrderItemResponse> itemResponses = o.getItems().stream()
                .map(i -> OrderResponse.OrderItemResponse.builder()
                        .productId(i.getProductId())
                        .productName(i.getProductName())
                        .quantity(i.getQuantity())
                        .unitPrice(i.getUnitPrice())
                        .subtotal(i.getSubtotal())
                        .build())
                .collect(Collectors.toList());

        var addr = o.getShippingAddress();
        var addrResponse = OrderResponse.ShippingAddressResponse.builder()
                .street(addr.getStreet())
                .city(addr.getCity())
                .state(addr.getState())
                .postalCode(addr.getPostalCode())
                .country(addr.getCountry())
                .build();

        return OrderResponse.builder()
                .orderId(o.getOrderId())
                .customerId(o.getCustomerId().replaceFirst("^CUSTOMER#", ""))
                .status(o.getStatus())
                .items(itemResponses)
                .totalAmount(o.getTotalAmount())
                .currency(o.getCurrency())
                .shippingAddress(addrResponse)
                .createdAt(o.getCreatedAt())
                .updatedAt(o.getUpdatedAt())
                .build();
    }
}
