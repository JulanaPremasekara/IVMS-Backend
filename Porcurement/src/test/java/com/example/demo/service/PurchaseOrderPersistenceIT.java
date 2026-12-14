package com.example.demo.service;

import com.example.demo.dto.CreatePurchaseOrderItemRequest;
import com.example.demo.dto.CreatePurchaseOrderRequest;
import com.example.demo.dto.PartialItemRequest;
import com.example.demo.dto.PartialReceiptRequest;
import com.example.demo.entity.PartialReceipt;
import com.example.demo.entity.PartialReceiptItem;
import com.example.demo.entity.PurchaseOrder;
import com.example.demo.entity.Shipment;
import com.example.demo.enums.PurchaseOrderStatus;
import com.example.demo.enums.ShipmentStatus;
import com.example.demo.repo.PurchaseOrderRepository;
import com.example.demo.repo.ShipmentTimelineEventRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class PurchaseOrderPersistenceIT {
    @Autowired private PurchaseOrderService orders;
    @Autowired private PurchaseOrderRepository orderRepository;
    @Autowired private ShipmentTimelineEventRepository events;
    @Autowired private EntityManager entityManager;

    @Test
    void approvalAndReceiptPersistTheirOwningSidesAndReorderOnlyOutstandingItems() {
        PurchaseOrder order = createSentOrder();
        orders.approveBySupplier(order.getPoNumber(), "supplier");
        entityManager.flush();
        entityManager.clear();

        PurchaseOrder approved = orderRepository.findById(order.getId()).orElseThrow();
        Shipment shipment = approved.getShipment();
        assertEquals(order.getId(), shipment.getId());
        assertEquals(PurchaseOrderStatus.APPROVED, approved.getStatus());
        assertEquals(ShipmentStatus.APPROVED, shipment.getStatus());
        assertEquals("Vendor Accept the Order", events
                .findByShipmentTrackingIdOrderByEventTimeAsc(shipment.getTrackingId()).getFirst().getNote());
        long firstItem = approved.getItems().stream().filter(item -> "A".equals(item.getSku())).findFirst().orElseThrow().getId();
        long secondItem = approved.getItems().stream().filter(item -> "B".equals(item.getSku())).findFirst().orElseThrow().getId();
        orders.savePartialReceipt(receiptFor(approved, List.of(
                new PartialItemRequest(firstItem, "A", 5, 2, 1, 2, 3),
                new PartialItemRequest(secondItem, "B", 1, 1, 0, 0, 0))));
        entityManager.flush();
        entityManager.clear();

        PurchaseOrder received = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(PurchaseOrderStatus.RECEIVED, received.getStatus());
        assertEquals(ShipmentStatus.DELIVERED, received.getShipment().getStatus());
        assertEquals(1, received.getOutgoingPartialReceipts().size());
        PartialReceipt receipt = received.getOutgoingPartialReceipts().getFirst();
        assertEquals(3, receipt.getTotalReceived());
        assertEquals(1, receipt.getTotalDamaged());
        PurchaseOrder replacement = receipt.getNewPurchaseOrder();
        assertEquals(PurchaseOrderStatus.DRAFT, replacement.getStatus());
        assertEquals(0, new BigDecimal("7.50").compareTo(replacement.getTotalAmount()));
        assertEquals(1, replacement.getItems().size());
        assertEquals(2, receipt.getItems().size());
        for (PartialReceiptItem line : receipt.getItems()) {
            assertEquals(received.getId(), line.getPreviousPurchaseOrderItem().getPurchaseOrder().getId());
            if (line.getPreviousPurchaseOrderItem().getId().equals(firstItem)) {
                assertEquals(replacement.getItems().getFirst().getId(), line.getNewPurchaseOrderItem().getId());
                assertEquals(3, line.getNewPurchaseOrderItem().getQuantity());
                assertEquals(2, line.getPreviousPurchaseOrderItem().getRemainingQty());
            } else {
                assertNull(line.getNewPurchaseOrderItem());
            }
        }
    }

    @Test
    void missingSecondReceiptItemMarksTheParticipatingTransactionForRollback() {
        PurchaseOrder order = createSentOrder();
        orders.approveBySupplier(order.getPoNumber(), "supplier");
        entityManager.flush();
        Long firstItem = order.getItems().getFirst().getId();
        PartialReceiptRequest invalid = receiptFor(order, List.of(
                new PartialItemRequest(firstItem, "A", 5, 2, 1, 2, 3),
                new PartialItemRequest(-1L, "missing", 1, 1, 0, 0, 0)));

        assertThrows(EntityNotFoundException.class, () -> orders.savePartialReceipt(invalid));
        TestTransaction.flagForCommit();
        assertThrows(UnexpectedRollbackException.class, TestTransaction::end);
        assertFalse(orderRepository.existsByPoNumber(order.getPoNumber()));
    }

    private PurchaseOrder createSentOrder() {
        return orders.create(new CreatePurchaseOrderRequest(17L, LocalDate.now().plusDays(2), "Air",
                null, PurchaseOrderStatus.SENT, new BigDecimal("13.50"), List.of(
                new CreatePurchaseOrderItemRequest(11L, "A", 5, new BigDecimal("2.50")),
                new CreatePurchaseOrderItemRequest(12L, "B", 1, BigDecimal.ONE))));
    }

    private PartialReceiptRequest receiptFor(PurchaseOrder order, List<PartialItemRequest> items) {
        return new PartialReceiptRequest(order.getPoNumber(), order.getShipment().getTrackingId(),
                "Supplier", "APPROVED", "APPROVED", 3, 1, items);
    }
}
