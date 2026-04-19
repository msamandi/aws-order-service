package com.orders.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;

/**
 * DynamoDB entity for the Transactional Outbox pattern.
 *
 * Table design (dedicated outbox table):
 *   PK = eventId  (UUID — one record per domain event)
 *
 * Lifecycle:
 *   1. Written atomically alongside an Order via DynamoDB TransactWriteItems.
 *   2. A Lambda function triggered by DynamoDB Streams reads each INSERT and
 *      publishes the payload to SNS with the embedded trace context.
 *   3. The TTL attribute causes DynamoDB to auto-delete the record after 24 hours,
 *      so no manual cleanup is required.
 *
 * Why a dedicated table (not the orders table)?
 *   The stream on this table only fires for outbox events. Using the orders table
 *   stream would require the Lambda to filter out non-outbox records, adding
 *   complexity and unnecessary processing.
 */
@DynamoDbBean
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEvent {

    /**
     * Partition key — UUID generated at write time.
     * Also used as the idempotency key: if the Lambda retries the same
     * stream record, publishing the same eventId twice is safe (SNS is
     * idempotent at the message level when using the same deduplication ID).
     */
    private String eventId;

    /** The orderId this event belongs to — used as the SNS correlation ID. */
    private String aggregateId;

    /** Logical event type, e.g. ORDER_CREATED. Mirrors OrderEvent.eventType. */
    private String eventType;

    /**
     * Full JSON-serialised OrderEvent payload.
     * Stored as a raw string so the Lambda can forward it to SNS without
     * deserialising and re-serialising (avoiding any Java ↔ Node.js schema
     * mismatch issues).
     */
    private String payload;

    /**
     * W3C traceparent header captured on the HTTP thread at write time.
     * The Lambda injects this into the SNS message attributes so the
     * SQS consumer can continue the same distributed trace.
     */
    private String traceparent;

    /**
     * W3C tracestate header (may be null if no vendor-specific state is set).
     * Propagated alongside traceparent for full W3C compliance.
     */
    private String tracestate;

    /** ISO-8601 timestamp of when this outbox record was created. */
    private String createdAt;

    /**
     * Unix epoch seconds.
     * DynamoDB TTL removes this record automatically 24 hours after creation.
     * This keeps the outbox table small without requiring any cleanup job.
     */
    private Long ttl;

    @DynamoDbPartitionKey
    @DynamoDbAttribute("eventId")
    public String getEventId() { return eventId; }
}
