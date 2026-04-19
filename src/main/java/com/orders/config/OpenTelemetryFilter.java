package com.orders.config;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Scope;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

@Component
@RequiredArgsConstructor
@Order(Ordered.HIGHEST_PRECEDENCE)
public class OpenTelemetryFilter implements Filter {

    private final Tracer tracer;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest http = (HttpServletRequest) request;
        HttpServletResponse res = (HttpServletResponse) response;

        String spanName = http.getMethod() + " " + http.getRequestURI();
        Span span = tracer.spanBuilder(spanName)
                .setSpanKind(SpanKind.SERVER)
                .startSpan();

        try (Scope scope = span.makeCurrent()) {
            String traceId = span.getSpanContext().getTraceId();
            // Put trace id into MDC as correlationId for structured logs
            MDC.put("correlationId", traceId);

            chain.doFilter(request, response);

        } finally {
            // Must use the local variable here, NOT Span.current().
            // By the time finally runs, the try-with-resources has already closed
            // the Scope, restoring the previous (noop) context — so Span.current()
            // no longer refers to this span. Using span.end() ensures the SERVER
            // span is always exported, which is required for X-Ray to draw the
            // aws-order-service → DynamoDB edge on the service map.
            span.end();
            MDC.remove("correlationId");
        }
    }
}
