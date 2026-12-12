package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.service.CancelConfirmation;
import com.example.overbooking.guarded.service.EventReservationService;
import com.example.overbooking.guarded.service.ReservationConfirmation;
import com.example.overbooking.guarded.service.SimulationResult;
import com.example.overbooking.guarded.service.SimulationSpec;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private final EventReservationService service;

    public EventController(EventReservationService service) {
        this.service = service;
    }

    @GetMapping
    public List<EventSummaryResponse> listEvents() {
        return service.listEvents().stream().map(EventSummaryResponse::from).toList();
    }

    @GetMapping("/{eventId}")
    public EventDetailResponse getEventDetail(@PathVariable long eventId) {
        return EventDetailResponse.from(service.getEventDetail(eventId));
    }

    @PostMapping("/{eventId}/reservations")
    public ResponseEntity<ReservationResponse> createReservation(
            @PathVariable long eventId, @Valid @RequestBody CreateReservationRequest request) {
        ReservationConfirmation confirmation = service.reserve(eventId, request.guestName(), request.resolvedTier());
        return ResponseEntity.status(HttpStatus.CREATED).body(ReservationResponse.from(confirmation));
    }

    @PostMapping("/{eventId}/reservations/{reservationId}/cancel")
    public CancelReservationResponse cancelReservation(@PathVariable long eventId, @PathVariable long reservationId) {
        CancelConfirmation confirmation = service.cancel(eventId, reservationId);
        return CancelReservationResponse.from(confirmation);
    }

    @PostMapping("/{eventId}/reset")
    public EventDetailResponse resetEvent(@PathVariable long eventId) {
        return EventDetailResponse.from(service.resetEvent(eventId));
    }

    @PostMapping("/{eventId}/simulate")
    public SimulationResultResponse simulateBurst(
            @PathVariable long eventId, @Valid @RequestBody(required = false) SimulationRequest request) {
        SimulationSpec spec = request == null ? SimulationRequest.defaultSpec() : request.toSpec();
        SimulationResult result = service.simulateBurst(eventId, spec);
        return SimulationResultResponse.from(result);
    }
}
