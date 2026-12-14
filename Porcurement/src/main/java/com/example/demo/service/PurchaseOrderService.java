package com.example.demo.service;

import com.example.demo.config.VendorClient;
import com.example.demo.dto.*;
import com.example.demo.entity.*;
import com.example.demo.enums.PurchaseOrderStatus;
import com.example.demo.enums.ShipmentStatus;
import com.example.demo.repo.*;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Service
public class PurchaseOrderService {

    private static final String ORDER_DATE_PATTERN = "MMM dd, yyyy";
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PartialReceiptRepository partialReceiptRepository;
    private final PartialReceiptItemRepository partialReceiptItemRepository;
    private final PurchaseOrderItemRepository purchaseOrderItemRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentTimelineEventRepository shipmentTimelineEventRepository;
    private final VendorClient vendorClient;

    public PurchaseOrderService(
            PurchaseOrderRepository purchaseOrderRepository,
            PurchaseOrderItemRepository purchaseOrderItemRepository,
            PartialReceiptRepository partialReceiptRepository,
            PartialReceiptItemRepository partialReceiptItemRepository,
            ShipmentRepository shipmentRepository,
            ShipmentTimelineEventRepository shipmentTimelineEventRepository,
            VendorClient vendorClient) {
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.purchaseOrderItemRepository = purchaseOrderItemRepository;
        this.partialReceiptRepository = partialReceiptRepository;
        this.partialReceiptItemRepository = partialReceiptItemRepository;
        this.shipmentRepository = shipmentRepository;
        this.shipmentTimelineEventRepository = shipmentTimelineEventRepository;
        this.vendorClient = vendorClient;
    }

    @Transactional
    public PurchaseOrder create(CreatePurchaseOrderRequest request) {
        PurchaseOrder purchaseOrder = initializePurchaseOrder(request);
        List<PurchaseOrderItem> items = request.items().stream()
                .map(item -> createOrderItem(purchaseOrder, item))
                .toList();
        purchaseOrder.setItems(items);
        return purchaseOrderRepository.save(purchaseOrder);
    }

    private PurchaseOrder initializePurchaseOrder(CreatePurchaseOrderRequest request) {
        PurchaseOrder purchaseOrder = new PurchaseOrder();
        applyOrderDetails(purchaseOrder, request);
        purchaseOrder.setPoNumber(generatePoNumber());
        purchaseOrder.setTotalAmount(request.totalAmount());
        purchaseOrder.setCreatedDate(LocalDateTime.now());
        purchaseOrder.setCreatedBy("SYSTEM_USER");
        return purchaseOrder;
    }

    private PurchaseOrderItem createOrderItem(PurchaseOrder order, CreatePurchaseOrderItemRequest request) {
        PurchaseOrderItem item = new PurchaseOrderItem();
        applyItemDetails(item, request);
        item.setReceivedQty(0);
        item.setDamagedQty(0);
        item.setRemainingQty(request.quantity());
        item.setPurchaseOrder(order);
        return item;
    }

    private String generatePoNumber() {
        LocalDate today = LocalDate.now();
        return String.format("PO-%s-%04d", today, nextNumberFromOrderCount(today));
    }

    public List<PurchaseOrderResponse> mapToResponseList(List<PurchaseOrder> purchaseOrders) {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(ORDER_DATE_PATTERN);
        return purchaseOrders.stream()
                .map(order -> mapToResponse(order, formatter))
                .toList();
    }

    public List<PurchaseOrderResponse> getAllPurchaseOrders() {
        List<PurchaseOrder> purchaseOrders = purchaseOrderRepository.findAllWithItemsOrderByPoNumberDesc();
        return mapToResponseList(purchaseOrders);
    }

    @Transactional
    public PurchaseOrder approveBySupplier(String purchaseOrderNumber, String supplierUser) {
        PurchaseOrder purchaseOrder = purchaseOrderRepository.findByPoNumber(purchaseOrderNumber)
                .orElseThrow(() -> new IllegalArgumentException("PO not found: " + purchaseOrderNumber));

        if (purchaseOrder.getStatus() != PurchaseOrderStatus.SENT) {
            throw new IllegalStateException("Only SENT purchase orders can be approved.");
        }

        purchaseOrder.setStatus(PurchaseOrderStatus.APPROVED);

        if (purchaseOrder.getShipment() == null) {
            purchaseOrder.attachShipment(createApprovedShipment(purchaseOrder));
        }

        Shipment shipment = shipmentRepository.findByTrackingId(purchaseOrder.getShipment().getTrackingId())
                .orElseThrow(() -> new RuntimeException("Shipment not found"));

        shipment.setStatus(ShipmentStatus.APPROVED);
        saveApprovalEvent(shipment);
        shipmentRepository.save(shipment);
        return purchaseOrderRepository.save(purchaseOrder);
    }

    private Shipment createApprovedShipment(PurchaseOrder purchaseOrder) {
        return Shipment.builder()
                .vendorId(purchaseOrder.getVendorId())
                .origin("TBD")
                .destination("TBD")
                .status(ShipmentStatus.APPROVED)
                .trackingId(generateTrackingNumber())
                .estimatedArrival(purchaseOrder.getExpectedDeliveryDate())
                .createdDate(LocalDateTime.now())
                .build();
    }

    private void saveApprovalEvent(Shipment shipment) {
        ShipmentTimeLineEvent event = new ShipmentTimeLineEvent();
        event.setShipment(shipment);
        event.setStatus(ShipmentStatus.APPROVED);
        event.setEventTime(LocalDateTime.now());
        event.setLocation(shipment.getOrigin());
        event.setNote("Vendor Accept the Order");

        shipmentTimelineEventRepository.save(event);
    }

    public PurchaseOrder get(Long purchaseOrderId) {
        return purchaseOrderRepository.findById(purchaseOrderId)
                .orElseThrow(() -> new IllegalArgumentException("PO not found: " + purchaseOrderId));
    }

    private String generateTrackingNumber() {
        LocalDate today = LocalDate.now();
        return String.format("TRC-%s-%04d", today, nextNumberFromOrderCount(today));
    }

    private long nextNumberFromOrderCount(LocalDate date) {
        return purchaseOrderRepository.countByCreatedDateBetween(date.atStartOfDay(), date.atTime(LocalTime.MAX)) + 1;
    }

    @Transactional
    public void savePartialReceipt(PartialReceiptRequest request) {
        PurchaseOrder originalOrder = purchaseOrderRepository.findByPoNumber(request.orderId())
                .orElseThrow(() -> new EntityNotFoundException("PO not found: " + request.orderId()));

        Shipment shipment = shipmentRepository.findByTrackingId(request.shipmentId())
                .orElseThrow(() -> new EntityNotFoundException("Shipment not found: " + request.shipmentId()));

        validateShipmentBelongsToOrder(originalOrder, shipment);

        originalOrder.setStatus(PurchaseOrderStatus.RECEIVED);
        shipment.setStatus(ShipmentStatus.DELIVERED);

        PurchaseOrder replacement = initializeReplacementOrder(originalOrder);
        BigDecimal reorderTotal = BigDecimal.ZERO;
        List<PartialReceiptItem> receiptItems = new ArrayList<>();
        for (PartialItemRequest itemRequest : request.items()) {
            PurchaseOrderItem originalItem = receiveOriginalItem(originalOrder, itemRequest);
            int reorderQuantity = quantityOrZero(itemRequest.newOrderQty());
            PurchaseOrderItem reorderItem = null;
            if (reorderQuantity > 0) {
                reorderItem = addReorderItem(replacement, originalItem, reorderQuantity);
                BigDecimal lineTotal = originalItem.getPrice().multiply(BigDecimal.valueOf(reorderQuantity));
                reorderTotal = reorderTotal.add(lineTotal);
            }
            receiptItems.add(createReceiptItem(originalItem, reorderItem, itemRequest, reorderQuantity));
        }

        purchaseOrderRepository.save(originalOrder);
        shipmentRepository.save(shipment);
        PurchaseOrder savedReplacement = null;
        if (!replacement.getItems().isEmpty()) {
            replacement.setTotalAmount(reorderTotal);
            savedReplacement = purchaseOrderRepository.save(replacement);
        }
        saveReceiptWithItems(request, originalOrder, savedReplacement, receiptItems);
    }

    private PurchaseOrder initializeReplacementOrder(PurchaseOrder originalOrder) {
        PurchaseOrder newOrder = new PurchaseOrder();
        newOrder.setPoNumber(generatePoNumber());
        newOrder.setVendorId(originalOrder.getVendorId());
        newOrder.setExpectedDeliveryDate(LocalDate.now().plusDays(7));
        newOrder.setShippingMethod(originalOrder.getShippingMethod());
        newOrder.setInternalNotes("Auto-created from partial receipt of " + originalOrder.getPoNumber());
        newOrder.setStatus(PurchaseOrderStatus.DRAFT);
        newOrder.setTotalAmount(BigDecimal.ZERO);
        newOrder.setCreatedDate(LocalDateTime.now());
        newOrder.setCreatedBy("SYSTEM_USER");
        return newOrder;
    }

    private PurchaseOrderItem receiveOriginalItem(PurchaseOrder originalOrder, PartialItemRequest request) {
        PurchaseOrderItem item = purchaseOrderItemRepository.findByIdAndPurchaseOrderId(request.itemId(), originalOrder.getId())
                .orElseThrow(() -> new EntityNotFoundException(
                        "PO item not found for itemId=" + request.itemId() + " and purchaseOrderId=" + originalOrder.getId()));
        validatePartialItem(request);
        item.setReceivedQty(request.receivedQty());
        item.setDamagedQty(request.damagedQty());
        item.setRemainingQty(request.remainingQty());
        return item;
    }

    private PurchaseOrderItem addReorderItem(PurchaseOrder replacement, PurchaseOrderItem original, int quantity) {
        PurchaseOrderItem reorderItem = PurchaseOrderItem.builder()
                .inventoryItemId(original.getInventoryItemId())
                .sku(original.getSku())
                .quantity(quantity)
                .price(original.getPrice())
                .receivedQty(0)
                .damagedQty(0)
                .remainingQty(quantity)
                .build();
        replacement.addItem(reorderItem);
        return reorderItem;
    }

    private PartialReceiptItem createReceiptItem(PurchaseOrderItem original, PurchaseOrderItem reorderItem,
                                                 PartialItemRequest request, int reorderQuantity) {
        return PartialReceiptItem.builder()
                .previousPurchaseOrderItem(original)
                .newPurchaseOrderItem(reorderItem)
                .inventoryItemId(original.getInventoryItemId())
                .sku(original.getSku())
                .orderedQty(request.orderedQty())
                .receivedQty(request.receivedQty())
                .damagedQty(request.damagedQty())
                .remainingQty(request.remainingQty())
                .newOrderQty(reorderQuantity)
                .build();
    }

    private void saveReceiptWithItems(PartialReceiptRequest request, PurchaseOrder originalOrder,
                                      PurchaseOrder savedNewOrder, List<PartialReceiptItem> partialItems) {
        PartialReceipt partialReceipt = PartialReceipt.builder()
                .previousPurchaseOrder(originalOrder)
                .newPurchaseOrder(savedNewOrder)
                .totalReceived(request.totalReceived())
                .totalDamaged(request.totalDamaged())
                .createdDate(LocalDateTime.now())
                .createdBy("SYSTEM_USER")
                .build();

        partialReceiptRepository.save(partialReceipt);

        for (PartialReceiptItem partialItem : partialItems) {
            partialItem.setPartialReceipt(partialReceipt);
        }

        partialReceiptItemRepository.saveAll(partialItems);
    }

    private void validateShipmentBelongsToOrder(PurchaseOrder order, Shipment shipment) {
        PurchaseOrder shipmentOrder = shipment.getPurchaseOrder();
        if (shipmentOrder == null || !shipmentOrder.getId().equals(order.getId())) {
            throw new IllegalArgumentException("Shipment does not belong to the provided purchase order");
        }
    }

    private void validatePartialItem(PartialItemRequest item) {
        int orderedQty = quantityOrZero(item.orderedQty());
        int receivedQty = quantityOrZero(item.receivedQty());
        int damagedQty = quantityOrZero(item.damagedQty());
        int remainingQty = quantityOrZero(item.remainingQty());
        int newOrderQty = quantityOrZero(item.newOrderQty());

        if (orderedQty < 0 || receivedQty < 0 || damagedQty < 0 || remainingQty < 0 || newOrderQty < 0) {
            throw new IllegalArgumentException("Quantities cannot be negative for item: " + item.itemName());
        }

        if (receivedQty + damagedQty > orderedQty) {
            throw new IllegalArgumentException(
                    "Received quantity + damaged quantity cannot exceed ordered quantity for item: " + item.itemName()
            );
        }

        int expectedRemaining = orderedQty - receivedQty - damagedQty;
        if (remainingQty != expectedRemaining) {
            throw new IllegalArgumentException(
                    "Remaining quantity is invalid for item: " + item.itemName()
            );
        }

        int expectedNewOrderQty = remainingQty + damagedQty;
        if (newOrderQty != expectedNewOrderQty) {
            throw new IllegalArgumentException(
                    "New order quantity must equal remaining quantity + damaged quantity for item: " + item.itemName()
            );
        }
    }

    private int quantityOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    @Transactional
    public void voidPurchaseOrder(String purchaseOrderNumber, String note, Boolean notifyVendor) {
        String reason = validateAndTrimVoidReason(note);
        PurchaseOrder purchaseOrder = requirePurchaseOrder(purchaseOrderNumber);
        purchaseOrder.setStatus(PurchaseOrderStatus.VOIDED);
        purchaseOrder.setInternalNotes(reason);
        purchaseOrderRepository.save(purchaseOrder);
    }

    private String validateAndTrimVoidReason(String note) {
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("Reason is required");
        }

        String cleanNote = note.trim();

        if (cleanNote.length() < 3) {
            throw new IllegalArgumentException("Reason must be a short sentence");
        }

        if (cleanNote.length() > 120) {
            throw new IllegalArgumentException("Reason must be one short sentence only");
        }

        String[] sentences = cleanNote.split("[.!?]+");
        int sentenceCount = 0;
        for (String sentence : sentences) {
            if (!sentence.trim().isEmpty()) {
                sentenceCount++;
            }
        }

        if (sentenceCount > 1) {
            throw new IllegalArgumentException("Reason must contain only one sentence");
        }

        return cleanNote;
    }

    @Transactional
    public PurchaseOrder updatePurchaseOrder(String purchaseOrderNumber, CreatePurchaseOrderRequest request) {
        PurchaseOrder purchaseOrder = requirePurchaseOrder(purchaseOrderNumber);
        applyOrderDetails(purchaseOrder, request);
        purchaseOrder.setTotalAmount(request.totalAmount());
        updateOrderItems(purchaseOrder, request.items());
        return purchaseOrderRepository.save(purchaseOrder);
    }

    private void applyOrderDetails(PurchaseOrder purchaseOrder, CreatePurchaseOrderRequest request) {
        purchaseOrder.setVendorId(request.vendorId());
        purchaseOrder.setExpectedDeliveryDate(request.expectedDeliveryDate());
        purchaseOrder.setShippingMethod(request.shippingMethod());
        purchaseOrder.setInternalNotes(request.internalNotes());
        purchaseOrder.setStatus(request.status());
    }

    private void updateOrderItems(PurchaseOrder purchaseOrder, List<CreatePurchaseOrderItemRequest> requestedItems) {
        if (purchaseOrder.getItems() == null) {
            purchaseOrder.setItems(new ArrayList<>());
        }

        List<PurchaseOrderItem> existingItems = purchaseOrder.getItems();

        for (CreatePurchaseOrderItemRequest itemRequest : requestedItems) {
            PurchaseOrderItem matchedItem = findMatchingItem(existingItems, itemRequest);
            if (matchedItem != null) {
                updateExistingItem(matchedItem, itemRequest);
            } else {
                existingItems.add(createOrderItem(purchaseOrder, itemRequest));
            }
        }

        validateNoItemsRemoved(existingItems, requestedItems);
    }

    private PurchaseOrderItem findMatchingItem(List<PurchaseOrderItem> items, CreatePurchaseOrderItemRequest request) {
        for (PurchaseOrderItem item : items) {
            if (matchesInventoryId(item, request)) {
                return item;
            }
        }
        for (PurchaseOrderItem item : items) {
            if (matchesSku(item, request)) {
                return item;
            }
        }
        return null;
    }

    private void updateExistingItem(PurchaseOrderItem item, CreatePurchaseOrderItemRequest request) {
        applyItemDetails(item, request);
        int received = quantityOrZero(item.getReceivedQty());
        int damaged = quantityOrZero(item.getDamagedQty());
        int remaining = request.quantity() - received - damaged;
        item.setRemainingQty(Math.max(remaining, 0));
    }

    private void applyItemDetails(PurchaseOrderItem item, CreatePurchaseOrderItemRequest request) {
        item.setInventoryItemId(request.inventoryItemId());
        item.setSku(request.sku());
        item.setQuantity(request.quantity());
        item.setPrice(request.price());
    }

    private void validateNoItemsRemoved(List<PurchaseOrderItem> existingItems,
                                        List<CreatePurchaseOrderItemRequest> requestedItems) {
        for (PurchaseOrderItem existingItem : existingItems) {
            boolean existsInRequest = requestedItems.stream()
                    .anyMatch(request -> matchesInventoryId(existingItem, request) || matchesSku(existingItem, request));

            if (!existsInRequest) {
                throw new IllegalStateException(
                        "Cannot remove existing item with SKU: " + existingItem.getSku() +
                                ". This item may already be referenced by partial receipts."
                );
            }
        }
    }

    private boolean matchesInventoryId(PurchaseOrderItem item, CreatePurchaseOrderItemRequest request) {
        return item.getInventoryItemId() != null && item.getInventoryItemId().equals(request.inventoryItemId());
    }

    private boolean matchesSku(PurchaseOrderItem item, CreatePurchaseOrderItemRequest request) {
        return item.getSku() != null && item.getSku().equals(request.sku());
    }

    private PurchaseOrder requirePurchaseOrder(String purchaseOrderNumber) {
        return purchaseOrderRepository.findByPoNumber(purchaseOrderNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found"));
    }

    public PurchaseOrderResponse getPurchaseOrderByNumber(String purchaseOrderNumber) {
        PurchaseOrder order = requirePurchaseOrder(purchaseOrderNumber);
        return mapToResponse(order, DateTimeFormatter.ofPattern(ORDER_DATE_PATTERN));
    }

    private PurchaseOrderResponse mapToResponse(PurchaseOrder purchaseOrder, DateTimeFormatter formatter) {
        VendorResponse vendor = vendorClient.getVendor(purchaseOrder.getVendorId());

        return new PurchaseOrderResponse(
                purchaseOrder.getPoNumber(),
                vendor != null ? vendor.getCompanyName() : "Unknown Vendor",
                purchaseOrder.getStatus().name(),
                purchaseOrder.getCreatedDate().format(formatter),
                purchaseOrder.getExpectedDeliveryDate() != null
                        ? purchaseOrder.getExpectedDeliveryDate().format(formatter)
                        : null,
                purchaseOrder.getTotalAmount(),
                purchaseOrder.getCreatedBy(),
                purchaseOrder.getItems().stream()
                        .map(PurchaseOrderItem::getSku)
                        .toList()
        );
    }
}
