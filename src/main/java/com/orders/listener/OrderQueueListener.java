package com.orders.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orders.dto.OrderEvent;
import io.awspring.cloud.sqs.annotation.SqsListener;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.stereotype.Component;

/**
 * Consumes {@link OrderEvent} messages from the SQS queue.
 *
 * <p>Requires {@code RawMessageDelivery=true} on the SNS→SQS subscription so that:
 * <ul>
 *   <li>The message body is the raw JSON payload (no SNS envelope wrapper).</li>
 *   <li>SNS message attributes (traceparent, X-Correlation-Id, …) arrive as
 *       SQS message attributes and are exposed by Spring Cloud AWS as
 *       {@link MessageHeaders} on the {@link Message}.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderQueueListener {

    private final ObjectMapper objectMapper;
    private final Tracer tracer;

    /**
     * Extracts W3C trace headers (traceparent / tracestate) from Spring
     * {@link MessageHeaders}.  Spring Cloud AWS 3.x maps every SQS message
     * attribute to a header entry whose value is the plain string value.
     */
    private static final TextMapGetter<MessageHeaders> HEADERS_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(MessageHeaders carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(MessageHeaders carrier, String key) {
            if (carrier == null) return null;
            Object value = carrier.get(key);
            return value != null ? value.toString() : null;
        }
    };

    @PostConstruct
    public void init() {
        log.info("OrderQueueListener initialized");
    }

    /**
     * The queue name is resolved from the application property
     * {@code aws.sqs.orders-queue-name} via Spring EL.
     *
     * <p>Uses {@code Message<String>} so that SNS message attributes (delivered
     * as SQS message attributes with RawMessageDelivery=true) are accessible
     * via {@link Message#getHeaders()}.
     */
    @SqsListener(value = "${aws.sqs.orders-queue-name}",
            acknowledgementMode = "ON_SUCCESS")
    public void onOrderEvent(Message<String> message) {
        try {
            MessageHeaders headers = message.getHeaders();

            // Extract W3C traceparent/tracestate from message headers so the
            // consumer span is linked to the producer trace created in OrderEventPublisher.
            Context parentContext = GlobalOpenTelemetry.getPropagators()
                    .getTextMapPropagator()
                    .extract(Context.current(), headers, HEADERS_GETTER);

            // X-Correlation-Id carries the orderId set by the publisher.
            String correlationId = (String) headers.get("X-Correlation-Id");

            // Start a CONSUMER span parented to the extracted trace context.
            Span span = tracer.spanBuilder("SQS Consume: OrderEvent")
                    .setSpanKind(SpanKind.CONSUMER)
                    .setParent(parentContext)
                    .startSpan();

            try (var scope = span.makeCurrent()) {
                if (correlationId != null) {
                    MDC.put("correlationId", correlationId);
                    span.setAttribute("X-Correlation-Id", correlationId);
                }

                String traceId = span.getSpanContext().getTraceId();
                log.info("SQS listener processing message, traceId={}, correlationId={}",
                        traceId, correlationId);

                // With RawMessageDelivery=true the payload is the plain JSON body.
                OrderEvent event = objectMapper.readValue(message.getPayload(), OrderEvent.class);
                processEvent(event);

            } finally {
                span.end();
                MDC.remove("correlationId");
            }

        } catch (Exception ex) {
            log.error("Failed to process SQS message – will be retried or sent to DLQ: {}",
                    ex.getMessage(), ex);
            // Re-throw so SQS knows the message was NOT processed successfully.
            throw new RuntimeException("Order event processing failed", ex);
        }
    }

    private void processEvent(OrderEvent event) {
        log.info("Processing event: type={} orderId={} status={}",
                event.getEventType(), event.getOrderId(), event.getStatus());

        switch (event.getEventType()) {
            case "ORDER_CREATED" -> handleOrderCreated(event);
            case "ORDER_UPDATED" -> handleOrderUpdated(event);
            default              -> log.warn("Unknown event type: {}", event.getEventType());
        }
    }

    private void handleOrderCreated(OrderEvent event) {
        // TODO: integrate with fulfilment, inventory, notification services
        log.info("Order {} created for customer {} – triggering fulfilment pipeline",
                event.getOrderId(), event.getCustomerId());
    }

    private void handleOrderUpdated(OrderEvent event) {
        log.info("Order {} updated – new status: {}",
                event.getOrderId(), event.getStatus());
    }
}
