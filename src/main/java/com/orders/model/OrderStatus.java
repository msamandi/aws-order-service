package com.orders.model;

/**
 * Lifecycle states for an Order.
 *
 * PENDING  → order received, not yet processed
 * CONFIRMED → order acknowledged by downstream consumer
 * PROCESSING → being fulfilled
 * SHIPPED  → handed to logistics
 * DELIVERED → final happy-path state
 * CANCELLED → order was cancelled before fulfilment
 * FAILED   → processing error, requires investigation
 */
public enum OrderStatus {
    PENDING,
    CONFIRMED,
    PROCESSING,
    SHIPPED,
    DELIVERED,
    CANCELLED,
    FAILED
}
