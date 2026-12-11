package com.example.overbooking.naive;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private final NaiveReservationService reservationService;

    public EventController(NaiveReservationService reservationService) {
        this.reservationService = reservationService;
    }

    @GetMapping
    public List<EventDetailResponse> listEvents() {
        return reservationService.listEvents();
    }

    @GetMapping("/{eventId}")
    public EventDetailResponse getEvent(@PathVariable long eventId) {
        return reservationService.getEvent(eventId);
    }

    @PostMapping("/{eventId}/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    public CreateReservationResponse createReservation(
            @PathVariable long eventId, @RequestBody(required = false) CreateReservationRequest request) {
        String guestName = request == null ? null : request.guestName();
        ApplicantTier tier = request == null ? null : request.tier();
        return reservationService.createReservation(eventId, guestName, tier);
    }

    @PostMapping("/{eventId}/reset")
    public EventDetailResponse resetEvent(@PathVariable long eventId) {
        return reservationService.resetEvent(eventId);
    }

    @PostMapping("/{eventId}/simulate")
    public SimulationResultResponse simulate(
            @PathVariable long eventId, @RequestBody(required = false) SimulationRequest request) {
        return reservationService.simulate(eventId, request);
    }
}
