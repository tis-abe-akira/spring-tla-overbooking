package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OptimisticLockConflictException;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventReservationService {

    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;

    public EventReservationService(EventRepository eventRepository, ReservationRepository reservationRepository) {
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional(readOnly = true)
    public List<EventState> listEvents() {
        return eventRepository.findAll();
    }

    @Transactional(readOnly = true)
    public EventDetail getEventDetail(long eventId) {
        EventState event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        List<ReservationRecord> reservations = reservationRepository.findByEventId(eventId);
        return new EventDetail(event, reservations);
    }

    @Transactional
    public ReservationConfirmation reserve(long eventId, String guestName) {
        EventState event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        if (!OverbookingPolicy.hasCapacity(event)) {
            throw new EventCapacityExceededException(eventId, event.maxAllowed());
        }
        int updated = eventRepository.incrementReservedCountIfVersionMatches(eventId, event.version());
        if (updated == 0) {
            throw new OptimisticLockConflictException(eventId, event.version());
        }
        ReservationRecord saved = reservationRepository.insert(eventId, guestName.trim(), Instant.now());
        return new ReservationConfirmation(
                saved.id(),
                saved.eventId(),
                saved.guestName(),
                saved.createdAt(),
                event.reservedCount() + 1,
                event.version() + 1);
    }

    @Transactional
    public EventDetail resetEvent(long eventId) {
        eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        reservationRepository.deleteByEventId(eventId);
        eventRepository.reset(eventId);
        EventState resetState =
                eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        return new EventDetail(resetState, List.of());
    }
}
