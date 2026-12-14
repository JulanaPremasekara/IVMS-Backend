package com.example.demo.controller;

import com.example.demo.config.VendorClient;
import com.example.demo.entity.PurchaseOrder;
import com.example.demo.entity.PurchaseOrderItem;
import com.example.demo.enums.PurchaseOrderStatus;
import com.example.demo.exception.GlobalExceptionHandler;
import com.example.demo.repo.PurchaseOrderRepository;
import com.example.demo.service.PurchaseOrderService;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class PurchaseOrderControllerTest {
    @Mock private PurchaseOrderRepository orders;
    @Mock private VendorClient vendors;
    @InjectMocks private PurchaseOrderService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new PurchaseOrderController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void detailAndListReturnTheSameOrderJson() throws Exception {
        LocalDateTime created = LocalDateTime.of(2026, 1, 9, 8, 0);
        PurchaseOrder order = PurchaseOrder.builder().poNumber("PO-1").vendorId(9L)
                .status(PurchaseOrderStatus.SENT).totalAmount(BigDecimal.TEN)
                .createdBy("SYSTEM_USER").createdDate(created).build();
        order.addItem(PurchaseOrderItem.builder().sku("SKU-1").build());
        when(orders.findByPoNumber("PO-1")).thenReturn(Optional.of(order));
        when(orders.findAllWithItemsOrderByPoNumberDesc()).thenReturn(List.of(order));

        String expected = """
                {"id":"PO-1","vendor":"Unknown Vendor","status":"SENT","date":"%s","delivery":null,
                 "total":10,"creator":"SYSTEM_USER","items":["SKU-1"]}
                """.formatted(created.format(DateTimeFormatter.ofPattern("MMM dd, yyyy")));
        mvc.perform(get("/api/v1/purchaseOrders/PO-1/item")).andExpect(status().isOk())
                .andExpect(content().json(expected, JsonCompareMode.STRICT));
        mvc.perform(get("/api/v1/purchaseOrders")).andExpect(status().isOk())
                .andExpect(content().json("[" + expected + "]", JsonCompareMode.STRICT));
        verify(vendors, times(2)).getVendor(9L);
    }

    @Test
    void missingDetailPropagatesTheOriginalExceptionThroughMvc() {
        ServletException error = assertThrows(ServletException.class,
                () -> mvc.perform(get("/api/v1/purchaseOrders/missing/item")));
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
        assertEquals("Purchase Order not found", error.getCause().getMessage());
    }

    @Test
    void invalidReceiptReturnsFieldErrorsBeforeAnyLookup() throws Exception {
        mvc.perform(post("/api/v1/purchaseOrders/save-partial").contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation Failed"))
                .andExpect(jsonPath("$.errors.orderId").value("Order ID is required"))
                .andExpect(jsonPath("$.errors.items").value("Items list cannot be empty"))
                .andExpect(jsonPath("$.timestamp").exists());
        verifyNoInteractions(orders, vendors);
    }
}
