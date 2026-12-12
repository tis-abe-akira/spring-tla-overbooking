package com.example.overbooking.service;

import com.example.overbooking.domain.CapacityExceededException;
import com.example.overbooking.domain.DuplicateReservationException;
import com.example.overbooking.domain.Event;
import com.example.overbooking.domain.EventNotFoundException;
import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationAlreadyCancelledException;
import com.example.overbooking.domain.ReservationNotFoundException;
import com.example.overbooking.domain.ReservationStatus;
import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.repository.EventRepository;
import com.example.overbooking.repository.ReservationRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

@Component
public class ReservationCommitter {

    private final TransactionTemplate transactionTemplate;
    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;

    public ReservationCommitter(
            PlatformTransactionManager transactionManager,
            EventRepository eventRepository,
            ReservationRepository reservationRepository
    ) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
    }

    public Reservation tryCommit(long eventId, String guestName, ReservationTier tier) {
        return transactionTemplate.execute(status -> {
            Event event = eventRepository.findById(eventId)
                    .orElseThrow(() -> new EventNotFoundException(eventId));

            if (reservationRepository.existsByEventIdAndGuestName(eventId, guestName)) {
                throw new DuplicateReservationException(eventId, guestName);
            }

            int allowedLimit = tier.allowedLimit(event.capacity(), event.overbookingLimit());
            if (event.reservedCount() >= allowedLimit) {
                throw new CapacityExceededException(eventId, tier, event.reservedCount(), allowedLimit);
            }

            int updated = eventRepository.tryIncrementReservedCount(eventId, event.version(), allowedLimit);
            if (updated == 0) {
                throw new OptimisticConflictException();
            }

            int slotNumber = event.reservedCount() + 1;
            try {
                return reservationRepository.insert(eventId, guestName, tier, slotNumber, Instant.now());
            } catch (DuplicateKeyException ex) {
                throw new DuplicateReservationException(eventId, guestName);
            }
        });
    }

    public Reservation tryCancel(long eventId, long reservationId) {
        return transactionTemplate.execute(status -> {
            Event event = eventRepository.findById(eventId)
                    .orElseThrow(() -> new EventNotFoundException(eventId));

            Reservation reservation = reservationRepository.findByIdAndEventId(reservationId, eventId)
                    .orElseThrow(() -> new ReservationNotFoundException(eventId, reservationId));

            if (reservation.status() == ReservationStatus.CANCELLED) {
                throw new ReservationAlreadyCancelledException(eventId, reservationId);
            }

            // Acquire events lock before updating reservations to keep lock order identical to tryCommit.
            int updatedEvent = eventRepository.tryDecrementReservedCount(eventId, event.version());
            if (updatedEvent == 0) {
                throw new OptimisticConflictException();
            }

            Instant cancelledAt = Instant.now();
            int updatedReservation = reservationRepository.markCancelled(reservationId, eventId, cancelledAt);
            if (updatedReservation == 0) {
                throw new ReservationAlreadyCancelledException(eventId, reservationId);
            }

            return reservation.cancel(cancelledAt);
        });
    }
}
