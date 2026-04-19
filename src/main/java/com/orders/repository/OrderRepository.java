package com.orders.repository;

import com.orders.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.model.PageIterable;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import io.opentelemetry.api.trace.Span;

/**
 * Repository for Order persistence in DynamoDB.
 *
 * Key scheme:
 *   PK = "ORDER#<orderId>"   SK = "METADATA"
 *
 * GSI "customer-index":
 *   PK = "CUSTOMER#<customerId>"   SK = <createdAt ISO-8601>
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class OrderRepository {

    private static final String ORDER_PK_PREFIX    = "ORDER#";
    private static final String CUSTOMER_PK_PREFIX = "CUSTOMER#";
    private static final String METADATA_SK        = "METADATA";
    private static final String CUSTOMER_GSI       = "customer-index";

    private final DynamoDbTable<Order> ordersTable;

    // -------------------------------------------------------
    // Write operations
    // -------------------------------------------------------

    public Order save(Order order) {
        log.debug("Saving order {}", order.getOrderId());
        // Annotate the current active span (the HTTP request span) with domain identifiers
        // so they are visible in X-Ray without creating an intermediate span that would
        // shadow the DynamoDB segment produced by AwsSdkTelemetry.
        Span current = Span.current();
        current.setAttribute("order.id", order.getOrderId());
        if (order.getCustomerId() != null) current.setAttribute("customer.id", order.getCustomerId());
        ordersTable.putItem(order);
        return order;
    }

    public Order update(Order order) {
        log.debug("Updating order {}", order.getOrderId());
        Span.current().setAttribute("order.id", order.getOrderId());
        return ordersTable.updateItem(order);
    }

    // -------------------------------------------------------
    // Read operations
    // -------------------------------------------------------

    public Optional<Order> findById(String orderId) {
        Key key = Key.builder()
                .partitionValue(ORDER_PK_PREFIX + orderId)
                .sortValue(METADATA_SK)
                .build();
        return Optional.ofNullable(ordersTable.getItem(key));
    }

    /**
     * List all orders for a given customer, sorted by creation time (most recent first).
     * Uses the GSI "customer-index".
     */
    public List<Order> findByCustomerId(String customerId) {
        DynamoDbIndex<Order> index = ordersTable.index(CUSTOMER_GSI);

        QueryConditional condition = QueryConditional.keyEqualTo(
                Key.builder()
                        .partitionValue(CUSTOMER_PK_PREFIX + customerId)
                        .build());

        QueryEnhancedRequest request = QueryEnhancedRequest.builder()
                .queryConditional(condition)
                .scanIndexForward(false) // descending by sort key (createdAt)
                .build();

        PageIterable<Order> pages = PageIterable.create(index.query(request));
        return pages.items().stream().collect(Collectors.toList());
    }

    // -------------------------------------------------------
    // Key helpers (used by service layer)
    // -------------------------------------------------------

    public static String toPk(String orderId) {
        return ORDER_PK_PREFIX + orderId;
    }

    public static String toCustomerGsiPk(String customerId) {
        return CUSTOMER_PK_PREFIX + customerId;
    }

    public static String metadataSk() {
        return METADATA_SK;
    }
}
