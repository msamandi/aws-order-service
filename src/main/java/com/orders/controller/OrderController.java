package com.orders.controller;

import com.orders.dto.CreateOrderRequest;
import com.orders.dto.OrderResponse;
import com.orders.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST controller for Order resources.
 *
 * POST   /api/v1/orders                        → create an order
 * GET    /api/v1/orders/{orderId}              → get one order
 * GET    /api/v1/orders?customerId={id}        → list orders for a customer
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    /** Create a new order. Returns 201 with the created resource. */
    @PostMapping
    public ResponseEntity<OrderResponse> createOrder(
            @Valid @RequestBody CreateOrderRequest request) {

        log.info("POST /api/v1/orders – customer={}", request.getCustomerId());
        OrderResponse response = orderService.createOrder(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /** Retrieve a single order by its ID. Returns 404 if not found. */
    @GetMapping("/{orderId}")
    public ResponseEntity<OrderResponse> getOrder(
            @PathVariable String orderId) {

        log.info("GET /api/v1/orders/{}", orderId);
        return ResponseEntity.ok(orderService.getOrder(orderId));
    }

    /**
     * List all orders for a customer.
     * Returns an empty list (not 404) when the customer has no orders.
     */
    @GetMapping
    public ResponseEntity<List<OrderResponse>> listOrders(
            @RequestParam String customerId) {

        log.info("GET /api/v1/orders?customerId={}", customerId);
        return ResponseEntity.ok(orderService.getOrdersByCustomer(customerId));
    }
}
