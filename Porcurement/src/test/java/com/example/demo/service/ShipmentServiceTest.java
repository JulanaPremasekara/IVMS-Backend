package com.example.demo.service;

import com.example.demo.config.InventoryClient;
import com.example.demo.config.VendorClient;
import com.example.demo.dto.ArrivalShipmentDto;
import com.example.demo.dto.InventoryItemResponse;
import com.example.demo.dto.ItemDto;
import com.example.demo.dto.TimeLineEventsDto;
import com.example.demo.dto.VendorResponse;
import com.example.demo.entity.PurchaseOrder;
import com.example.demo.entity.PurchaseOrderItem;
import com.example.demo.entity.Shipment;
import com.example.demo.entity.ShipmentTimeLineEvent;
import com.example.demo.enums.ShipmentStatus;
import com.example.demo.repo.ShipmentRepository;
import com.example.demo.repo.ShipmentTimelineEventRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ShipmentServiceTest {

    @Mock
    private ShipmentRepository shipmentRepository;

    @Mock
    private ShipmentTimelineEventRepository shipmentTimelineEventRepository;

    @Mock
    private InventoryClient inventoryClient;

    @Mock
    private VendorClient vendorClient;

    @InjectMocks
    private ShipmentService shipmentService;

    @Test
    void activeRowsUseOrderVendorAndKeepSkuFallbackAndItemOrder() {
        PurchaseOrderItem withSku = new PurchaseOrderItem();
        withSku.setSku("A");
        withSku.setQuantity(2);
        PurchaseOrderItem withoutSku = new PurchaseOrderItem();
        withoutSku.setInventoryItemId(42L);
        withoutSku.setQuantity(3);
        PurchaseOrder order = new PurchaseOrder();
        order.setVendorId(8L);
        order.setItems(List.of(withSku, withoutSku));
        Shipment shipment = Shipment.builder().purchaseOrder(order).status(ShipmentStatus.IN_TRANSIT).build();
        VendorResponse vendor = new VendorResponse();
        vendor.setCompanyName("Warehouse supplier");
        when(shipmentRepository.findByStatusIn(List.of(ShipmentStatus.APPROVED, ShipmentStatus.IN_TRANSIT)))
                .thenReturn(List.of(shipment));
        when(vendorClient.getVendor(8L)).thenReturn(vendor);

        var row = shipmentService.getActiveShipmentRows().getFirst();

        assertEquals("Warehouse supplier", row.vendorId());
        assertEquals("A x2, Item#42 x3", row.items());
        assertEquals(5, row.qty());
        verifyNoInteractions(inventoryClient);
    }

    @Test
    void getIncomingShipmentsForCurrentWeek_shouldReturnMappedArrivalShipments() {
        // Arrange
        PurchaseOrderItem item1 = new PurchaseOrderItem();
        item1.setInventoryItemId(101L);
        item1.setSku("SKU-101");
        item1.setQuantity(5);

        PurchaseOrderItem item2 = new PurchaseOrderItem();
        item2.setInventoryItemId(102L);
        item2.setSku("SKU-102");
        item2.setQuantity(3);

        PurchaseOrder purchaseOrder = new PurchaseOrder();
        purchaseOrder.setPoNumber("PO-1001");
        purchaseOrder.setVendorId(10L);
        purchaseOrder.setItems(List.of(item1, item2));

        Shipment shipment = new Shipment();
        shipment.setId(1L);
        shipment.setPurchaseOrder(purchaseOrder);
        shipment.setTrackingId("TRK-123");
        shipment.setEstimatedArrival(LocalDate.of(2026, 4, 5));
        shipment.setStatus(ShipmentStatus.APPROVED);

        VendorResponse vendor = new VendorResponse();
        vendor.setCompanyName("Stark Industry");
        InventoryItemResponse firstProduct = new InventoryItemResponse();
        firstProduct.setName("101");
        InventoryItemResponse secondProduct = new InventoryItemResponse();
        secondProduct.setName("102");
        when(vendorClient.getVendor(10L)).thenReturn(vendor);
        when(inventoryClient.getInventoryItemResponse(101L)).thenReturn(firstProduct);
        when(inventoryClient.getInventoryItemResponse(102L)).thenReturn(secondProduct);
        when(shipmentRepository.findByEstimatedArrivalBetween(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of(shipment));

        // Act
        List<ArrivalShipmentDto> result = shipmentService.getIncomingShipmentsForCurrentWeek();

        // Assert
        assertNotNull(result);
        assertEquals(1, result.size());

        ArrivalShipmentDto dto = result.get(0);

        assertEquals(1L, dto.id());
        assertEquals("PO-1001", dto.poNumber());
        assertEquals("TRK-123", dto.trackingNumber());
        assertEquals("Stark Industry", dto.vendor());
        assertEquals(LocalDate.of(2026, 4, 5), dto.dueDate());
        assertEquals("APPROVED", dto.status());

        assertEquals(2, dto.items().size());

        ItemDto firstItem = dto.items().get(0);
        assertEquals("101", firstItem.name());
        assertEquals("SKU-101", firstItem.sku());
        assertEquals(5, firstItem.ordered());
        assertEquals(50, firstItem.remaining());

        ItemDto secondItem = dto.items().get(1);
        assertEquals("102", secondItem.name());
        assertEquals("SKU-102", secondItem.sku());
        assertEquals(3, secondItem.ordered());
        assertEquals(50, secondItem.remaining());

        verify(vendorClient).getVendor(10L);
        verify(inventoryClient).getInventoryItemResponse(101L);
        verify(inventoryClient).getInventoryItemResponse(102L);
    }

    @Test
    void getIncomingShipmentsForCurrentWeek_shouldReturnEmptyList_whenRepositoryReturnsEmpty() {
        // Arrange
        when(shipmentRepository.findByEstimatedArrivalBetween(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of());

        // Act
        List<ArrivalShipmentDto> result = shipmentService.getIncomingShipmentsForCurrentWeek();

        // Assert
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void updateShipmentStatus_shouldUpdateShipmentAndSaveTimelineEvent() {
        // Arrange
        Shipment shipment = new Shipment();
        shipment.setTrackingId("TRK-999");
        shipment.setStatus(ShipmentStatus.APPROVED);

        when(shipmentRepository.findByTrackingId("TRK-999"))
                .thenReturn(Optional.of(shipment));

        // Act
        shipmentService.updateShipmentStatus(
                "TRK-999",
                ShipmentStatus.IN_TRANSIT,
                "Chennai",
                "Shipment moved to next hub"
        );

        // Assert
        assertEquals(ShipmentStatus.IN_TRANSIT, shipment.getStatus());
        verify(shipmentRepository).save(shipment);
        verify(shipmentTimelineEventRepository).save(any(ShipmentTimeLineEvent.class));
    }

    @Test
    void updateShipmentStatus_shouldSaveCorrectTimelineEventDetails() {
        // Arrange
        Shipment shipment = new Shipment();
        shipment.setTrackingId("TRK-777");
        shipment.setStatus(ShipmentStatus.APPROVED);

        when(shipmentRepository.findByTrackingId("TRK-777"))
                .thenReturn(Optional.of(shipment));

        ArgumentCaptor<ShipmentTimeLineEvent> eventCaptor =
                ArgumentCaptor.forClass(ShipmentTimeLineEvent.class);

        // Act
        shipmentService.updateShipmentStatus(
                "TRK-777",
                ShipmentStatus.DELIVERED,
                "Mumbai",
                "Delivered successfully"
        );

        // Assert
        verify(shipmentTimelineEventRepository).save(eventCaptor.capture());
        verify(shipmentRepository).save(shipment);

        ShipmentTimeLineEvent savedEvent = eventCaptor.getValue();

        assertEquals(ShipmentStatus.DELIVERED, savedEvent.getStatus());
        assertEquals("Mumbai", savedEvent.getLocation());
        assertEquals("Delivered successfully", savedEvent.getNote());
        assertEquals(shipment, savedEvent.getShipment());
        assertNotNull(savedEvent.getEventTime());
    }

    @Test
    void updateShipmentStatus_shouldThrowException_whenShipmentNotFound() {
        // Arrange
        when(shipmentRepository.findByTrackingId("BAD-ID"))
                .thenReturn(Optional.empty());

        // Act + Assert
        RuntimeException exception = assertThrows(RuntimeException.class, () ->
                shipmentService.updateShipmentStatus(
                        "BAD-ID",
                        ShipmentStatus.DELIVERED,
                        "Hyderabad",
                        "Delivered"
                )
        );

        assertEquals("Shipment not found", exception.getMessage());
        verify(shipmentTimelineEventRepository, never()).save(any());
        verify(shipmentRepository, never()).save(any());
    }

    @Test
    void getShipmentTimeline_shouldReturnMappedTimelineEvents() {
        // Arrange
        PurchaseOrderItem item1 = new PurchaseOrderItem();
        item1.setSku("SKU-101");

        PurchaseOrderItem item2 = new PurchaseOrderItem();
        item2.setSku("SKU-102");

        PurchaseOrder purchaseOrder = new PurchaseOrder();
        purchaseOrder.setItems(List.of(item1, item2));

        Shipment shipment = new Shipment();
        shipment.setPurchaseOrder(purchaseOrder);
        shipment.setTrackingId("TRK-555");

        ShipmentTimeLineEvent event = new ShipmentTimeLineEvent();
        event.setShipment(shipment);
        event.setStatus(ShipmentStatus.IN_TRANSIT);
        event.setEventTime(LocalDateTime.of(2026, 4, 1, 10, 30));
        event.setLocation("Bangalore");
        event.setNote("Reached sorting center");

        when(shipmentTimelineEventRepository.findByShipmentTrackingIdOrderByEventTimeAsc("TRK-555"))
                .thenReturn(List.of(event));

        // Act
        List<TimeLineEventsDto> result = shipmentService.getShipmentTimeline("TRK-555");

        // Assert
        assertNotNull(result);
        assertEquals(1, result.size());

        TimeLineEventsDto dto = result.get(0);
        assertEquals("IN_TRANSIT", dto.status());
        assertEquals(LocalDateTime.of(2026, 4, 1, 10, 30), dto.time());
        assertEquals("Bangalore", dto.Location());
        assertEquals("Reached sorting center", dto.note());
        assertEquals(List.of("SKU-101", "SKU-102"), dto.items());
    }

    @Test
    void getShipmentTimeline_shouldReturnEmptyList_whenNoEventsFound() {
        // Arrange
        when(shipmentTimelineEventRepository.findByShipmentTrackingIdOrderByEventTimeAsc("TRK-EMPTY"))
                .thenReturn(List.of());

        // Act
        List<TimeLineEventsDto> result = shipmentService.getShipmentTimeline("TRK-EMPTY");

        // Assert
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }
}
