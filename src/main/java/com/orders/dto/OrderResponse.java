package com.orders.dto;

import com.orders.model.OrderStatus;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
@Builder
public class OrderResponse {

    private String orderId;
    private String customerId;
    private OrderStatus status;
    private List<OrderItemResponse> items;
    private BigDecimal totalAmount;
    private String currency;
    private ShippingAddressResponse shippingAddress;
    private String createdAt;
    private String updatedAt;

    @Data
    @Builder
    public static class OrderItemResponse {
        private String productId;
        private String productName;
        private Integer quantity;
        private BigDecimal unitPrice;
        private BigDecimal subtotal;
    }

    @Data
    @Builder
    public static class ShippingAddressResponse {
        private String street;
        private String city;
        private String state;
        private String postalCode;
        private String country;
    }
}
