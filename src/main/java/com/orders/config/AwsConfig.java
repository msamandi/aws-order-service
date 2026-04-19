package com.orders.config;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.awssdk.v2_2.AwsSdkTelemetry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

/**
 * Configures AWS SDK v2 clients.
 *
 * When {@code aws.endpoint} is set (LocalStack), ALL clients —
 * including the SqsAsyncClient used internally by @SqsListener —
 * are redirected to that endpoint with static fake credentials.
 *
 * When no endpoint is set (dev/prod), DefaultCredentialsProvider
 * picks up credentials from the environment, ~/.aws/credentials,
 * or the EC2/ECS instance metadata service automatically.
 *
 * Every client has the AwsSdkTelemetry ExecutionInterceptor attached via
 * overrideConfiguration(). This causes the AWS SDK to emit OpenTelemetry spans
 * for every DynamoDB, SQS, and SNS call, making them visible in X-Ray.
 */
@Configuration
@RequiredArgsConstructor
public class AwsConfig {

    private final AwsProperties awsProperties;
    private final OpenTelemetry openTelemetry;

    // ── Credential helpers ────────────────────────────────────────────────────

    /**
     * Returns a StaticCredentialsProvider with fake keys for LocalStack,
     * or the DefaultCredentialsProvider for real AWS.
     */
    private software.amazon.awssdk.auth.credentials.AwsCredentialsProvider credentialsProvider() {
        if (StringUtils.hasText(awsProperties.getEndpoint())) {
            // LocalStack accepts any non-empty key pair
            return StaticCredentialsProvider.create(
                    AwsBasicCredentials.create("test", "test"));
        }
        return DefaultCredentialsProvider.create();
    }

    /**
     * Creates the ExecutionInterceptor that hooks into the AWS SDK v2 call chain.
     * Attaching this to a client builder causes every SDK call made by that client
     * to emit an OpenTelemetry span, which the ADOT Collector forwards to X-Ray.
     *
     * A new interceptor instance is created per client builder call so that each
     * client gets its own independent interceptor (AwsSdkTelemetry is thread-safe
     * and stateless, so re-creating it is cheap).
     */
    private ExecutionInterceptor otelInterceptor() {
        return AwsSdkTelemetry.create(openTelemetry).newExecutionInterceptor();
    }

    // ── DynamoDB ──────────────────────────────────────────────────────────────

    @Bean
    public DynamoDbClient dynamoDbClient() {
        var builder = DynamoDbClient.builder()
                .region(Region.of(awsProperties.getRegion()))
                .credentialsProvider(credentialsProvider())
                .overrideConfiguration(c -> c.addExecutionInterceptor(otelInterceptor()));

        if (StringUtils.hasText(awsProperties.getEndpoint())) {
            builder.endpointOverride(URI.create(awsProperties.getEndpoint()));
        }
        return builder.build();
    }

    @Bean
    public DynamoDbEnhancedClient dynamoDbEnhancedClient(DynamoDbClient dynamoDbClient) {
        return DynamoDbEnhancedClient.builder()
                .dynamoDbClient(dynamoDbClient)
                .build();
    }

    // ── SNS ───────────────────────────────────────────────────────────────────
    //
    // The Spring Boot app no longer publishes to SNS directly.
    // SNS publishing is now the responsibility of the outbox Lambda, which is
    // triggered by DynamoDB Streams on the outbox-events table.
    // The SnsClient bean has been intentionally removed to make this boundary
    // explicit and to prevent accidental direct publishing in the future.
    //
    // If you need to re-introduce SNS publishing from the app (e.g. for status
    // update events), re-add the bean here and update OutboxEventRepository.

    // ── SQS sync (used by direct SDK calls) ───────────────────────────────────

    @Bean
    public SqsClient sqsClient() {
        var builder = SqsClient.builder()
                .region(Region.of(awsProperties.getRegion()))
                .credentialsProvider(credentialsProvider())
                .overrideConfiguration(c -> c.addExecutionInterceptor(otelInterceptor()));

        if (StringUtils.hasText(awsProperties.getEndpoint())) {
            builder.endpointOverride(URI.create(awsProperties.getEndpoint()));
        }
        return builder.build();
    }

    // ── SQS async (used by Spring Cloud AWS @SqsListener internally) ──────────
    //
    // Spring Cloud AWS 3.x creates its own SqsAsyncClient if no bean is found,
    // and that internal client ignores our aws.endpoint property — causing it
    // to hit real AWS even in local mode.
    // By declaring this bean explicitly, Spring Cloud AWS picks it up and the
    // listener is correctly redirected to LocalStack when running locally.

    @Bean
    public SqsAsyncClient sqsAsyncClient() {
        var builder = SqsAsyncClient.builder()
                .region(Region.of(awsProperties.getRegion()))
                .credentialsProvider(credentialsProvider())
                .overrideConfiguration(c -> c.addExecutionInterceptor(otelInterceptor()));

        if (StringUtils.hasText(awsProperties.getEndpoint())) {
            builder.endpointOverride(URI.create(awsProperties.getEndpoint()));
        }
        return builder.build();
    }
}
