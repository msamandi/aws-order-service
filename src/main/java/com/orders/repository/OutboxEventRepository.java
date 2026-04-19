package com.orders.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orders.dto.OrderEvent;
import com.orders.model.Order;
import com.orders.model.OutboxEvent;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapSetter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactPutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactWriteItemsEnhancedRequest;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Handles the atomic write at the heart of the Transactional Outbox pattern.
 *
 * <h2>Why this class exists</h2>
 * The race condition we are eliminating:
 * <pre>
 *   OLD (broken):
 *     1. orderRepository.save(order)   ← DynamoDB write succeeds
 *     2. eventPublisher.publish(event) ← SNS call FAILS  → event is lost forever
 * </pre>
 *
 * <pre>
 *   NEW (safe):
 *     1. outboxRepository.saveOrderWithOutboxEvent(order, event, ctx)
 *        └─ DynamoDB TransactWriteItems:
 *              a. PUT order  into orders table    ─┐ atomic:
 *              b. PUT event  into outbox table    ─┘ both succeed or neither does
 *     2. DynamoDB Streams fires on outbox INSERT
 *     3. Lambda reads stream, publishes to SNS   ← guaranteed at-least-once
 * </pre>
 *
 * <h2>Trace context propagation</h2>
 * The W3C {@code traceparent} header is captured from the HTTP thread and stored
 * inside the {@link OutboxEvent} record.  When the Lambda publishes to SNS it
 * re-injects these headers as SNS message attributes, allowing the SQS consumer
 * to continue the same distributed trace in X-Ray without any gap.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class OutboxEventRepository {

    /** How long (hours) an outbox record survives before DynamoDB TTL removes it. */
    private static final long TTL_HOURS = 24;

    private final DynamoDbEnhancedClient enhancedClient;
    private final DynamoDbTable<Order>       ordersTable;
    private final DynamoDbTable<OutboxEvent> outboxTable;
    private final ObjectMapper objectMapper;

    /**
     * W3C trace-context injector — writes propagated headers into a plain Map
     * so we can store them as OutboxEvent fields rather than in memory.
     */
    private static final TextMapSetter<Map<String, String>> MAP_SETTER =
            (carrier, key, value) -> { if (carrier != null) carrier.put(key, value); };

    // ──────────────────────────────────────────────────────────────────────────
    // Public API
    // ──────────────────────────────────────────────────────────────────────────

    /**
     * Atomically persists an Order and its corresponding OutboxEvent in a
     * single DynamoDB {@code TransactWriteItems} call.
     *
     * <p>Either BOTH records are written or NEITHER is — eliminating the
     * possibility of a saved order with no outgoing event.
     *
     * @param order        the Order aggregate to persist
     * @param event        the domain event payload to enqueue for SNS delivery
     * @param traceContext the OTel context captured on the HTTP thread; stored
     *                     in the outbox record so the Lambda can propagate it
     */
    public void saveOrderWithOutboxEvent(Order order, OrderEvent event, Context traceContext) {
        OutboxEvent outboxEvent = buildOutboxEvent(event, traceContext);

        // TransactWriteItems: DynamoDB guarantees atomicity across both tables.
        // If either PUT fails (e.g. condition check, throughput, network) the
        // entire transaction is rolled back — no partial state is ever committed.
        enhancedClient.transactWriteItems(
                TransactWriteItemsEnhancedRequest.builder()
                        .addPutItem(ordersTable,
                                TransactPutItemEnhancedRequest.builder(Order.class)
                                        .item(order)
                                        .build())
                        .addPutItem(outboxTable,
                                TransactPutItemEnhancedRequest.builder(OutboxEvent.class)
                                        .item(outboxEvent)
                                        .build())
                        .build());

        log.info("Atomically saved order={} with outbox eventId={} type={}",
                order.getOrderId(), outboxEvent.getEventId(), event.getEventType());
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Private helpers
    // ──────────────────────────────────────────────────────────────────────────

    private OutboxEvent buildOutboxEvent(OrderEvent event, Context traceContext) {
        String eventId = UUID.randomUUID().toString();
        String now     = Instant.now().toString();
        long   ttl     = Instant.now().plusSeconds(TTL_HOURS * 3600).getEpochSecond();

        // Serialise the full event to a JSON string.
        // Storing it as a raw string means the Lambda can forward it to SNS
        // without any Java ↔ Node schema translation.
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed to serialise OrderEvent for outbox (orderId=" + event.getOrderId() + ")", ex);
        }

        // Extract W3C trace headers from the captured HTTP context.
        // These are stored as first-class fields so they survive JSON serialisation
        // and can be forwarded verbatim as SNS message attributes by the Lambda.
        Map<String, String> traceHeaders = new HashMap<>();
        GlobalOpenTelemetry.getPropagators()
                .getTextMapPropagator()
                .inject(traceContext, traceHeaders, MAP_SETTER);

        return OutboxEvent.builder()
                .eventId(eventId)
                .aggregateId(event.getOrderId())
                .eventType(event.getEventType())
                .payload(payload)
                .traceparent(traceHeaders.get("traceparent"))   // may be null in noop context
                .tracestate(traceHeaders.get("tracestate"))     // may be null
                .createdAt(now)
                .ttl(ttl)
                .build();
    }
}
