package com.orders.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orders.config.AwsConfig;
import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderResponse;
import com.orders.exception.OrderNotFoundException;
import com.orders.model.OrderStatus;
import com.orders.service.OrderService;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Slice test for the web layer only — no real AWS infrastructure required.
 *
 * <p>Two bean-loading problems are addressed here:
 *
 * <ol>
 *   <li><b>AwsConfig exclusion</b> — {@link AwsConfig} is a {@code @Configuration} bean
 *       that {@code @WebMvcTest} would otherwise load.  It creates SQS / SNS / DynamoDB
 *       clients and injects them into the Spring Cloud AWS listener infrastructure, which
 *       then tries to connect to real AWS at context startup.  Since {@link OrderService}
 *       is fully mocked here, none of those AWS clients are needed; excluding the class
 *       avoids the spurious connection attempt entirely.</li>
 *
 *   <li><b>OpenTelemetryFilter</b> — the filter is a {@code @Component Filter} and IS
 *       loaded by {@code @WebMvcTest}.  It needs a {@link Tracer} bean.  Without
 *       {@link AwsConfig} in the context there is no longer a competing
 *       {@link OpenTelemetry} consumer, so a single noop implementation provided by the
 *       inner {@link NoopOtelConfig} satisfies both the filter and {@code TracingConfig}
 *       without ambiguity.  The {@code @Primary} annotations ensure the test beans win
 *       if {@code TracingConfig} is also picked up by the component scan.</li>
 * </ol>
 */
@WebMvcTest(
        value = OrderController.class,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = AwsConfig.class))
@Import(OrderControllerTest.NoopOtelConfig.class)
class OrderControllerTest {

    // ── Noop OTel config ─────────────────────────────────────────────────────
    // Provides real (noop) OpenTelemetry + Tracer so OpenTelemetryFilter can
    // execute without NPEs.  @Primary ensures these beans win over any beans
    // produced by TracingConfig if it is also loaded by the component scan.

    @TestConfiguration
    static class NoopOtelConfig {

        @Bean
        @Primary
        OpenTelemetry openTelemetry() {
            return OpenTelemetry.noop();
        }

        @Bean
        @Primary
        Tracer tracer() {
            return OpenTelemetry.noop().getTracer("test");
        }
    }

    // ── Test collaborators ────────────────────────────────────────────────────

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;

    @MockBean OrderService orderService;

    // ── POST /api/v1/orders ───────────────────────────────────────────────────

    @Test
    void createOrder_returns201WithBody() throws Exception {
        CreateOrderRequest req = validRequest();
        OrderResponse resp = sampleResponse("order-1");

        when(orderService.createOrder(any())).thenReturn(resp);

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").value("order-1"))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void createOrder_withMissingCustomerId_returns400() throws Exception {
        CreateOrderRequest req = validRequest();
        req.setCustomerId(null);

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation Error"));
    }

    // ── GET /api/v1/orders/{orderId} ──────────────────────────────────────────

    @Test
    void getOrder_existingId_returns200() throws Exception {
        when(orderService.getOrder("order-1")).thenReturn(sampleResponse("order-1"));

        mockMvc.perform(get("/api/v1/orders/order-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value("order-1"));
    }

    @Test
    void getOrder_unknownId_returns404() throws Exception {
        when(orderService.getOrder("unknown")).thenThrow(new OrderNotFoundException("unknown"));

        mockMvc.perform(get("/api/v1/orders/unknown"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Order Not Found"));
    }

    // ── GET /api/v1/orders?customerId=xxx ─────────────────────────────────────

    @Test
    void listOrders_byCustomer_returns200() throws Exception {
        when(orderService.getOrdersByCustomer("cust-1"))
                .thenReturn(List.of(sampleResponse("order-1"), sampleResponse("order-2")));

        mockMvc.perform(get("/api/v1/orders").param("customerId", "cust-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private CreateOrderRequest validRequest() {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setCustomerId("cust-1");
        req.setCurrency("EUR");

        CreateOrderRequest.OrderItemRequest item = new CreateOrderRequest.OrderItemRequest();
        item.setProductId("prod-1");
        item.setProductName("Widget");
        item.setQuantity(2);
        item.setUnitPrice(new BigDecimal("9.99"));
        req.setItems(List.of(item));

        CreateOrderRequest.ShippingAddressRequest addr = new CreateOrderRequest.ShippingAddressRequest();
        addr.setStreet("1 Main St");
        addr.setCity("Dublin");
        addr.setState("Leinster");
        addr.setPostalCode("D01 X0X0");
        addr.setCountry("IE");
        req.setShippingAddress(addr);

        return req;
    }

    private OrderResponse sampleResponse(String orderId) {
        return OrderResponse.builder()
                .orderId(orderId)
                .customerId("cust-1")
                .status(OrderStatus.PENDING)
                .totalAmount(new BigDecimal("19.98"))
                .currency("EUR")
                .createdAt("2024-01-01T00:00:00Z")
                .updatedAt("2024-01-01T00:00:00Z")
                .items(List.of())
                .shippingAddress(OrderResponse.ShippingAddressResponse.builder()
                        .street("1 Main St").city("Dublin")
                        .state("Leinster").postalCode("D01 X0X0").country("IE").build())
                .build();
    }
}
