package com.example.demo.service;

import com.example.demo.config.InventoryClient;
import com.example.demo.config.VendorClient;
import com.example.demo.dto.*;
import com.example.demo.entity.PurchaseOrder;
import com.example.demo.entity.PurchaseOrderItem;
import com.example.demo.entity.Shipment;
import com.example.demo.entity.ShipmentTimeLineEvent;
import com.example.demo.enums.ShipmentStatus;
import com.example.demo.repo.ShipmentRepository;
import com.example.demo.repo.ShipmentTimelineEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final ShipmentRepository shipmentRepository;
    private final ShipmentTimelineEventRepository shipmentTimelineEventRepository;
    private final InventoryClient inventoryClient;
    private final VendorClient vendorClient;

    public List<ActiveShipmentRowDto> getActiveShipmentRows() {
        List<Shipment> shipments = shipmentRepository.findByStatusIn(
                List.of(ShipmentStatus.APPROVED, ShipmentStatus.IN_TRANSIT)
        );

        return shipments.stream().map(this::toActiveShipmentRow).toList();
    }

    private ActiveShipmentRowDto toActiveShipmentRow(Shipment shipment) {
        PurchaseOrder order = shipment.getPurchaseOrder();
        List<PurchaseOrderItem> items = order.getItems();
        int totalQuantity = items == null ? 0 : items.stream().mapToInt(PurchaseOrderItem::getQuantity).sum();
        String itemsText = items == null ? "" : items.stream()
                .map(this::formatItemQuantity)
                .collect(Collectors.joining(", "));
        VendorResponse vendor = vendorClient.getVendor(order.getVendorId());
        return new ActiveShipmentRowDto(
                order.getPoNumber(), vendor.getCompanyName(), itemsText, totalQuantity,
                shipment.getOrigin(), shipment.getDestination(), shipment.getStatus().name(),
                shipment.getTrackingId(), shipment.getEstimatedArrival());
    }

    private String formatItemQuantity(PurchaseOrderItem item) {
        String label = item.getSku() != null ? item.getSku() : "Item#" + item.getInventoryItemId();
        return label + " x" + item.getQuantity();
    }

    public List<ArrivalShipmentDto> getIncomingShipmentsForCurrentWeek() {
        LocalDate today = LocalDate.now();

        LocalDate startOfWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate endOfWeek = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));

        return shipmentRepository.findByEstimatedArrivalBetween(startOfWeek, endOfWeek)
                .stream()
                .map(this::toArrivalShipment)
                .toList();
    }

    private ArrivalShipmentDto toArrivalShipment(Shipment shipment) {
        PurchaseOrder order = shipment.getPurchaseOrder();
        return new ArrivalShipmentDto(
                shipment.getId(), order.getPoNumber(), shipment.getTrackingId(),
                vendorClient.getVendor(order.getVendorId()).getCompanyName(),
                shipment.getEstimatedArrival(), shipment.getStatus().toString(),
                order.getItems().stream().map(this::toArrivalItem).toList());
    }

    private ItemDto toArrivalItem(PurchaseOrderItem item) {
        return new ItemDto(
                item.getId(), inventoryClient.getInventoryItemResponse(item.getInventoryItemId()).getName(),
                item.getSku(), item.getQuantity(), 50);
    }

    @Transactional
    public void updateShipmentStatus(
            String trackingId,
            ShipmentStatus newStatus,
            String location,
            String note
    ) {
        Shipment shipment = shipmentRepository.findByTrackingId(trackingId)
                .orElseThrow(() -> new RuntimeException("Shipment not found"));

        shipment.setStatus(newStatus);
        saveTimelineEvent(shipment, newStatus, location, note);
        shipmentRepository.save(shipment);
    }

    private void saveTimelineEvent(Shipment shipment, ShipmentStatus newStatus, String location, String note) {
        ShipmentTimeLineEvent event = new ShipmentTimeLineEvent();
        event.setShipment(shipment);
        event.setStatus(newStatus);
        event.setEventTime(LocalDateTime.now());
        event.setLocation(location);
        event.setNote(note);

        shipmentTimelineEventRepository.save(event);
    }

    public List<TimeLineEventsDto> getShipmentTimeline(String trackingId) {
        return shipmentTimelineEventRepository.findByShipmentTrackingIdOrderByEventTimeAsc(trackingId)
                .stream()
                .map(this::toTimelineEvent)
                .toList();
    }

    private TimeLineEventsDto toTimelineEvent(ShipmentTimeLineEvent event) {
        return new TimeLineEventsDto(
                event.getStatus().toString(), event.getEventTime(), event.getLocation(), event.getNote(),
                event.getShipment().getPurchaseOrder().getItems().stream().map(PurchaseOrderItem::getSku).toList());
    }
}
