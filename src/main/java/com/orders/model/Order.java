package com.orders.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

import java.math.BigDecimal;
import java.util.List;

/**
 * DynamoDB entity for an Order.
 *
 * Table design (single-table):
 *   PK = ORDER#<orderId>
 *   SK = METADATA
 *
 * GSI-1 (customer-index):
 *   PK = CUSTOMER#<customerId>
 *   SK = <createdAt> (ISO-8601)
 *
 * This lets us query both by orderId and by customerId efficiently.
 */
@DynamoDbBean
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Order {

    /** Partition key – format: ORDER#<uuid> */
    private String pk;

    /** Sort key – always "METADATA" for the primary record */
    private String sk;

    private String orderId;

    /** GSI-1 partition key – format: CUSTOMER#<customerId> */
    @Getter(lombok.AccessLevel.NONE)   // suppress Lombok getter; we provide it manually below
    private String customerId;

    /** GSI-1 sort key – ISO-8601 creation timestamp */
    @Getter(lombok.AccessLevel.NONE)   // suppress Lombok getter; we provide it manually below
    private String createdAt;

    private String updatedAt;

    private OrderStatus status;

    private List<OrderItem> items;

    private BigDecimal totalAmount;

    private String currency;

    private ShippingAddress shippingAddress;

    /** Optimistic-locking version counter */
    private Long version;

    @DynamoDbPartitionKey
    @DynamoDbAttribute("PK")
    public String getPk() { return pk; }

    @DynamoDbSortKey
    @DynamoDbAttribute("SK")
    public String getSk() { return sk; }

    /**
     * GSI-1 partition key.
     * Stored as CUSTOMER#<customerId> so the GSI can be queried by customer.
     */
    @DynamoDbSecondaryPartitionKey(indexNames = {"customer-index"})
    @DynamoDbAttribute("customerId")
    public String getCustomerId() { return customerId; }

    /**
     * GSI-1 sort key.
     * ISO-8601 string so records are sorted chronologically within a customer partition.
     */
    @DynamoDbSecondarySortKey(indexNames = {"customer-index"})
    @DynamoDbAttribute("createdAt")
    public String getCreatedAt() { return createdAt; }
}
