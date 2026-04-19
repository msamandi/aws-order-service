package com.orders.config;

import com.orders.model.Order;
import com.orders.model.OutboxEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

/**
 * Declares DynamoDB Enhanced Client table references as Spring beans.
 *
 * Two tables are registered:
 *   - ordersTable       → stores Order aggregates
 *   - outboxEventsTable → stores OutboxEvent records for the Transactional
 *                         Outbox pattern; a Lambda reads its stream and
 *                         publishes to SNS
 */
@Configuration
@RequiredArgsConstructor
public class DynamoDbTableConfig {

    private final AwsProperties awsProperties;
    private final DynamoDbEnhancedClient enhancedClient;

    @Bean
    public DynamoDbTable<Order> ordersTable() {
        return enhancedClient.table(
                awsProperties.getDynamodb().getOrdersTableName(),
                TableSchema.fromBean(Order.class));
    }

    /**
     * Table reference for the outbox. Used by {@link com.orders.repository.OutboxEventRepository}
     * to perform the atomic TransactWriteItems together with the orders table.
     */
    @Bean
    public DynamoDbTable<OutboxEvent> outboxEventsTable() {
        return enhancedClient.table(
                awsProperties.getDynamodb().getOutboxEventsTableName(),
                TableSchema.fromBean(OutboxEvent.class));
    }
}
