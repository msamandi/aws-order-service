package com.orders;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Order Service entry point.
 *
 * NOTE: @EnableAsync has been removed. The previous @Async SNS publisher
 * (OrderEventPublisher) has been replaced by the Transactional Outbox pattern:
 * order creation now writes atomically to DynamoDB, and a separate Lambda
 * function (triggered by DynamoDB Streams) handles the SNS publish asynchronously.
 * There is no longer any @Async code in this application.
 */
@SpringBootApplication
public class OrderApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }
}
