package com.orders.config;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import org.slf4j.MDC;

import java.util.concurrent.Callable;

public class TracingUtils {

    public static Span startProducerSpan(Tracer tracer, String name) {
        return tracer.spanBuilder(name)
                .setSpanKind(io.opentelemetry.api.trace.SpanKind.PRODUCER)
                .startSpan();
    }

    public static <T> Callable<T> wrapCallableWithMdc(Callable<T> task, String correlationId) {
        return () -> {
            if (correlationId != null) {
                MDC.put("correlationId", correlationId);
            }
            try {
                return task.call();
            } finally {
                if (correlationId != null) {
                    MDC.remove("correlationId");
                }
            }
        };
    }

    public static Runnable wrapRunnableWithMdc(Runnable task, String correlationId) {
        return () -> {
            if (correlationId != null) {
                MDC.put("correlationId", correlationId);
            }
            try {
                task.run();
            } finally {
                if (correlationId != null) {
                    MDC.remove("correlationId");
                }
            }
        };
    }
}

