package com.orders.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orders.listener.OrderQueueListener;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapSetter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that {@link OrderQueueListener} correctly extracts the W3C traceparent
 * from Spring {@link org.springframework.messaging.MessageHeaders} and links the
 * consumer span to the producer's trace.
 *
 * <p>Reflects the RawMessageDelivery=true setup where:
 * <ul>
 *   <li>The message body is the raw OrderEvent JSON (no SNS envelope wrapper).</li>
 *   <li>Trace headers (traceparent) and X-Correlation-Id arrive as plain
 *       {@link org.springframework.messaging.MessageHeaders} entries — just as Spring
 *       Cloud AWS surfaces SQS message attributes.</li>
 * </ul>
 */
public class TracingIntegrationTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider sdkTracerProvider;
    private OpenTelemetrySdk openTelemetrySdk;
    private Tracer tracer;
    private ObjectMapper objectMapper;

    /** Writes W3C trace headers into a plain String→String map. */
    private static final TextMapSetter<Map<String, String>> MAP_SETTER =
            (carrier, key, value) -> { if (carrier != null) carrier.put(key, value); };

    @BeforeEach
    void setup() {
        exporter = InMemorySpanExporter.create();
        sdkTracerProvider = SdkTracerProvider.builder()
                .setSampler(Sampler.alwaysOn())
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();

        // Use build() instead of buildAndRegisterGlobal() — this test does not need
        // the JVM-wide OTel singleton, and registering it causes an IllegalStateException
        // when another @SpringBootTest running earlier in the same JVM process has
        // already called buildAndRegisterGlobal() via a TracingConfig Spring bean.
        // @DirtiesContext shuts down the Spring context but cannot reset the OTel global.
        openTelemetrySdk = OpenTelemetrySdk.builder()
                .setTracerProvider(sdkTracerProvider)
                .build();

        tracer = openTelemetrySdk.getTracer("test");
        objectMapper = new ObjectMapper();
    }

    @AfterEach
    void tearDown() {
        sdkTracerProvider.close();
        exporter.shutdown();
    }

    // ─── Happy-path: trace context propagates across the message boundary ─────

    @Test
    void listener_should_link_consumer_span_to_producer_trace_via_traceparent() throws Exception {
        // Simulate an upstream PRODUCER span (the OrderEventPublisher running on the
        // HTTP thread).  We capture its trace ID so we can assert the consumer span
        // lands on the same trace.
        Span producerSpan = tracer.spanBuilder("SNS Publish: ORDER_CREATED").startSpan();
        String expectedTraceId;
        String orderId = "test-order-1";

        try (var ignored = producerSpan.makeCurrent()) {
            expectedTraceId = producerSpan.getSpanContext().getTraceId();

            // ── Build raw OrderEvent JSON (no SNS envelope — RawMessageDelivery=true) ──
            ObjectNode payload = objectMapper.createObjectNode();
            payload.put("eventType", "ORDER_CREATED");
            payload.put("orderId", orderId);
            payload.put("customerId", "cust-1");
            payload.put("status", "PENDING");
            String rawJson = objectMapper.writeValueAsString(payload);

            // ── Inject W3C traceparent into a carrier map ──────────────────────────────
            Map<String, String> traceHeaders = new HashMap<>();
            openTelemetrySdk.getPropagators()
                    .getTextMapPropagator()
                    .inject(Context.current(), traceHeaders, MAP_SETTER);

            // ── Build Spring Message<String> mirroring how Spring Cloud AWS delivers
            //    an SQS message: body = raw JSON, headers = SQS message attributes.
            //    traceparent and X-Correlation-Id arrive as plain string headers.     ──
            MessageBuilder<String> builder = MessageBuilder.withPayload(rawJson);
            traceHeaders.forEach(builder::setHeader);                 // traceparent, …
            builder.setHeader("X-Correlation-Id", orderId);           // business id
            builder.setHeader("eventType", "ORDER_CREATED");
            Message<String> sqsMessage = builder.build();

            // ── Exercise the listener ────────────────────────────────────────────────
            OrderQueueListener listener = new OrderQueueListener(objectMapper, tracer);
            listener.onOrderEvent(sqsMessage);

        } finally {
            producerSpan.end();
        }

        // ── Assertions ────────────────────────────────────────────────────────────
        List<SpanData> spans = exporter.getFinishedSpanItems();

        SpanData consumerSpan = spans.stream()
                .filter(s -> s.getName().equals("SQS Consume: OrderEvent"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Consumer span not found. Spans: " + spans));

        // Consumer span must belong to the same trace as the producer span.
        assertThat(consumerSpan.getTraceId())
                .as("consumer span should continue the producer's trace")
                .isEqualTo(expectedTraceId);

        // The X-Correlation-Id attribute must be set on the consumer span.
        assertThat(consumerSpan.getAttributes().get(
                io.opentelemetry.api.common.AttributeKey.stringKey("X-Correlation-Id")))
                .as("X-Correlation-Id attribute should carry the orderId")
                .isEqualTo(orderId);
    }

    // ─── Resilience: missing traceparent must not crash the listener ──────────

    @Test
    void listener_should_process_message_without_traceparent_header() throws Exception {
        // Build a valid OrderEvent payload with NO trace headers at all.
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("eventType", "ORDER_CREATED");
        payload.put("orderId", "test-order-no-trace");
        payload.put("customerId", "cust-2");
        payload.put("status", "PENDING");

        Message<String> sqsMessage = MessageBuilder
                .withPayload(objectMapper.writeValueAsString(payload))
                .build();

        OrderQueueListener listener = new OrderQueueListener(objectMapper, tracer);

        // Should not throw — listener must degrade gracefully to a new root trace.
        listener.onOrderEvent(sqsMessage);

        List<SpanData> spans = exporter.getFinishedSpanItems();
        assertThat(spans)
                .extracting(SpanData::getName)
                .contains("SQS Consume: OrderEvent");
    }

    // ─── Resilience: malformed JSON body must throw so SQS retries ───────────

    @Test
    void listener_should_throw_on_malformed_json_so_sqs_triggers_retry() {
        Message<String> badMessage = MessageBuilder
                .withPayload("this is not json")
                .build();

        OrderQueueListener listener = new OrderQueueListener(objectMapper, tracer);

        // Listener must re-throw so the SQS SDK does NOT ack the message.
        org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeException.class,
                () -> listener.onOrderEvent(badMessage),
                "Expected RuntimeException for malformed JSON so SQS will retry"
        );
    }
}
