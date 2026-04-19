package com.orders.config;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@RequiredArgsConstructor
public class TracingConfig implements DisposableBean {

    private SdkTracerProvider tracerProvider;

    @Value("${otel.exporter.otlp.endpoint:}")
    private String otlpEndpoint;

    @Value("${spring.application.name:aws-order-service}")
    private String serviceName;

    /**
     * Builds and globally registers the OpenTelemetry SDK instance.
     *
     * Exposed as a bean so that AwsConfig can pass it to AwsSdkTelemetry,
     * which creates the ExecutionInterceptor that instruments every AWS SDK
     * call (DynamoDB, SQS, SNS) automatically.
     *
     * If no OTLP endpoint is configured the global noop instance is returned,
     * which is safe — all instrumentation calls become no-ops.
     */
    @Bean
    @SuppressWarnings("resource")
    public OpenTelemetry openTelemetry() {
        if (otlpEndpoint != null && !otlpEndpoint.isEmpty()) {
            OtlpGrpcSpanExporter exporter = OtlpGrpcSpanExporter.builder()
                    .setEndpoint(otlpEndpoint)
                    .setTimeout(Duration.ofSeconds(10))
                    .build();

            tracerProvider = SdkTracerProvider.builder()
                    // AlwaysOn sampler for local/dev so traces are recorded for verification
                    .setSampler(Sampler.alwaysOn())
                    .addSpanProcessor(BatchSpanProcessor.builder(exporter).build())
                    .setResource(Resource.getDefault().merge(Resource.create(
                            Attributes.of(AttributeKey.stringKey("service.name"), serviceName)
                    )))
                    .build();

            return OpenTelemetrySdk.builder()
                    .setTracerProvider(tracerProvider)
                    .buildAndRegisterGlobal();
        }

        // No endpoint — return the global noop instance
        return GlobalOpenTelemetry.get();
    }

    /**
     * Application-level tracer for manual spans (repository, listener, publisher).
     * Derived from the OpenTelemetry bean so both share the same provider and exporter.
     */
    @Bean
    public Tracer tracer(OpenTelemetry openTelemetry) {
        return openTelemetry.getTracer("com.orders");
    }

    @Override
    public void destroy() {
        if (tracerProvider != null) {
            tracerProvider.close();
        }
    }
}
