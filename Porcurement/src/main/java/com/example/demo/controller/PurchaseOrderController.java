package com.example.demo.controller;

import com.example.demo.dto.CreatePurchaseOrderRequest;
import com.example.demo.dto.PartialReceiptRequest;
import com.example.demo.dto.PurchaseOrderResponse;
import com.example.demo.dto.VoidPurchaseOrderRequest;
import com.example.demo.entity.PurchaseOrder;
import com.example.demo.service.PurchaseOrderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/purchaseOrders")
public class PurchaseOrderController {

    private final PurchaseOrderService purchaseOrderService;

    public PurchaseOrderController(PurchaseOrderService purchaseOrderService) {
        this.purchaseOrderService = purchaseOrderService;
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody CreatePurchaseOrderRequest request) {
        PurchaseOrder savedOrder = purchaseOrderService.create(request);
        return ResponseEntity.ok(Map.of("poNumber", savedOrder.getPoNumber(), "status", savedOrder.getStatus()));
    }

    @GetMapping
    public ResponseEntity<List<PurchaseOrderResponse>> getAll() {
        return ResponseEntity.ok(purchaseOrderService.getAllPurchaseOrders());
    }

    @PostMapping("/{id}/approve")
    public PurchaseOrder approve(@PathVariable String id,
                                 @RequestParam String supplierUser) {
        return purchaseOrderService.approveBySupplier(id, supplierUser);
    }

    @PostMapping("/save-partial")
    public ResponseEntity<String> savePartialReceipt(
            @Valid @RequestBody PartialReceiptRequest request
    ) {
        purchaseOrderService.savePartialReceipt(request);
        return ResponseEntity.ok("Partial receipt processed successfully");
    }

    @PutMapping("/{poId}/void")
    public ResponseEntity<String> voidPurchaseOrder(
            @PathVariable String poId,
            @RequestBody VoidPurchaseOrderRequest request) {

        purchaseOrderService.voidPurchaseOrder(poId, request.getNote(), request.getNotifyVendor());
        return ResponseEntity.ok("PO voided successfully");
    }

    @GetMapping("/{id}/item")
    public ResponseEntity<PurchaseOrderResponse> getPurchaseOrder(
            @PathVariable String id) {
        PurchaseOrderResponse order = purchaseOrderService.getPurchaseOrderByNumber(id);
        return ResponseEntity.ok(order);
    }

    @PutMapping("/{id}")
    public ResponseEntity<PurchaseOrder> updatePurchaseOrder(
            @PathVariable String id,
            @RequestBody CreatePurchaseOrderRequest request) {
        return ResponseEntity.ok(purchaseOrderService.updatePurchaseOrder(id, request));
    }

}
