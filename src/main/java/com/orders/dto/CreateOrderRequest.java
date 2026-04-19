package com.orders.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.util.List;

@Data
public class CreateOrderRequest {

    @NotBlank(message = "customerId is required")
    private String customerId;

    @NotEmpty(message = "At least one item is required")
    @Valid
    private List<OrderItemRequest> items;

    @NotNull(message = "shippingAddress is required")
    @Valid
    private ShippingAddressRequest shippingAddress;

    @NotBlank(message = "currency is required")
    @Size(min = 3, max = 3, message = "currency must be a 3-letter ISO code")
    private String currency;

    @Data
    public static class OrderItemRequest {

        @NotBlank(message = "productId is required")
        private String productId;

        @NotBlank(message = "productName is required")
        private String productName;

        @NotNull
        @Min(value = 1, message = "quantity must be at least 1")
        private Integer quantity;

        @NotNull
        @DecimalMin(value = "0.01", message = "unitPrice must be positive")
        private java.math.BigDecimal unitPrice;
    }

    @Data
    public static class ShippingAddressRequest {

        @NotBlank private String street;
        @NotBlank private String city;
        @NotBlank private String state;
        @NotBlank private String postalCode;
        @NotBlank private String country;
    }
}
