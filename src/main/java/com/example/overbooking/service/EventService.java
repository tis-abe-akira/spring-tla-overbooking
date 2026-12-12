package com.example.overbooking.service;

import com.example.overbooking.domain.Event;
import com.example.overbooking.domain.EventNotFoundException;
import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.repository.EventRepository;
import com.example.overbooking.repository.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class EventService {

    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;

    public EventService(EventRepository eventRepository, ReservationRepository reservationRepository) {
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional(readOnly = true)
    public List<Event> listEvents() {
        return eventRepository.findAll();
    }

    @Transactional(readOnly = true)
    public EventDetailSnapshot getEventDetail(long eventId) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EventNotFoundException(eventId));
        List<Reservation> reservations = reservationRepository.findByEventId(eventId);
        int duplicateGuestCount = reservationRepository.countDuplicateGuests(eventId);
        int bufferViolationsCount = reservationRepository.countBufferViolations(eventId, event.capacity());

        int standardConfirmed = 0;
        int premiumConfirmed = 0;
        for (Reservation reservation : reservations) {
            if (reservation.tier() == ReservationTier.PREMIUM) {
                premiumConfirmed++;
            } else {
                standardConfirmed++;
            }
        }
        int actualCount = reservations.size();
        boolean countConsistent = (event.reservedCount() == actualCount);

        return new EventDetailSnapshot(
                event,
                actualCount,
                countConsistent,
                standardConfirmed,
                premiumConfirmed,
                duplicateGuestCount,
                bufferViolationsCount,
                reservations
        );
    }

    @Transactional
    public EventDetailSnapshot resetEvent(long eventId) {
        if (eventRepository.findById(eventId).isEmpty()) {
            throw new EventNotFoundException(eventId);
        }
        reservationRepository.deleteByEventId(eventId);
        eventRepository.resetCounts(eventId);
        return getEventDetail(eventId);
    }

    public record EventDetailSnapshot(
            Event event,
            int actualReservationCount,
            boolean countConsistent,
            int standardConfirmedCount,
            int premiumConfirmedCount,
            int duplicateGuestCount,
            int bufferViolationsCount,
            List<Reservation> reservations
    ) {
    }
}
