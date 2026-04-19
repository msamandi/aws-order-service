package com.orders.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "aws")
public class AwsProperties {

    private String region = "eu-west-2";
    private String endpoint;          // optional: for LocalStack

    private Dynamodb dynamodb = new Dynamodb();
    private Sqs sqs = new Sqs();
    private Sns sns = new Sns();

    @Data
    public static class Dynamodb {
        private String ordersTableName      = "orders";
        /** Dedicated table for the Transactional Outbox pattern. */
        private String outboxEventsTableName = "outbox-events";
    }

    @Data
    public static class Sqs {
        private String ordersQueueName = "orders-queue";
        private String ordersDlqName   = "orders-dlq";
    }

    @Data
    public static class Sns {
        private String ordersTopicArn;
    }
}
