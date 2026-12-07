package com.example.erp.ecommerce.order;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Provides customer-scoped and staff-scoped online-order queries. */
@Service
public class StorefrontOrderQueryService {

    private final StorefrontCustomerIdentity customers;
    private final OnlineOrderRepository orders;

    StorefrontOrderQueryService(StorefrontCustomerIdentity customers, OnlineOrderRepository orders) {
        this.customers = customers;
        this.orders = orders;
    }

    @Transactional(readOnly = true)
    public List<OnlineOrder> listOrders(String username) {
        return orders.findAllByCustomerIdOrderByCreatedAtDesc(customers.customerId(username));
    }

    @Transactional(readOnly = true)
    public OnlineOrder getOrder(String username, UUID orderId) {
        return orders.findByIdAndCustomerId(orderId, customers.customerId(username))
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
    }

    @Transactional(readOnly = true)
    public List<OnlineOrder> listAllOrders() {
        return orders.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public OnlineOrder getOrderForStaff(UUID orderId) {
        return orders.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
    }
}
