package com.example.overbooking.api;

import com.example.overbooking.domain.Reservation;
import com.example.overbooking.service.EventService;
import com.example.overbooking.service.ReservationService;
import com.example.overbooking.service.SimulationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private final EventService eventService;
    private final ReservationService reservationService;
    private final SimulationService simulationService;

    public EventController(
            EventService eventService,
            ReservationService reservationService,
            SimulationService simulationService
    ) {
        this.eventService = eventService;
        this.reservationService = reservationService;
        this.simulationService = simulationService;
    }

    @GetMapping
    public List<EventSummaryResponse> listEvents() {
        return eventService.listEvents().stream()
                .map(EventSummaryResponse::from)
                .toList();
    }

    @GetMapping("/{eventId}")
    public EventDetailResponse getEventDetail(@PathVariable long eventId) {
        return EventDetailResponse.from(eventService.getEventDetail(eventId));
    }

    @PostMapping("/{eventId}/reservations")
    public ResponseEntity<ReservationResponse> createReservation(
            @PathVariable long eventId,
            @Valid @RequestBody ReservationRequest request
    ) {
        Reservation created = reservationService.reserve(
                eventId,
                request.normalizedGuestName(),
                request.resolvedTier()
        );
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.id())
                .toUri();
        return ResponseEntity.created(location).body(ReservationResponse.from(created));
    }

    @PostMapping("/{eventId}/reservations/{reservationId}/cancel")
    public ReservationResponse cancelReservation(
            @PathVariable long eventId,
            @PathVariable long reservationId
    ) {
        return ReservationResponse.from(reservationService.cancel(eventId, reservationId));
    }

    @PostMapping("/{eventId}/simulate")
    public SimulationResponse simulate(
            @PathVariable long eventId,
            @Valid @RequestBody(required = false) SimulateRequest request
    ) {
        SimulateRequest resolved = request == null ? SimulateRequest.defaults() : request;
        SimulationService.SimulationResult result = simulationService.simulate(
                eventId,
                resolved.resolvedTotalRequests(),
                resolved.resolvedPremiumRatioPercent(),
                resolved.resolvedDuplicatePairs(),
                resolved.resolvedResetBeforeRun()
        );
        return SimulationResponse.from(result);
    }

    @PostMapping("/{eventId}/reset")
    public EventDetailResponse resetEvent(@PathVariable long eventId) {
        return EventDetailResponse.from(eventService.resetEvent(eventId));
    }
}
