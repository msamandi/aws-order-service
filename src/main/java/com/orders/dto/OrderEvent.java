package com.orders.dto;

import com.orders.model.OrderStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Event payload published to SNS (and fanned out to SQS).
 * Keep this flat and serialisation-friendly.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderEvent {

    /** Logical event type, e.g. ORDER_CREATED, ORDER_UPDATED */
    private String eventType;

    private String orderId;
    private String customerId;
    private OrderStatus status;
    private String occurredAt;

    /** Short description useful for monitoring dashboards */
    private String description;
}
