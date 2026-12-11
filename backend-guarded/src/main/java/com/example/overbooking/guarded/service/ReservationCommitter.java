package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.exception.DuplicateReservationException;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.time.Instant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationCommitter {

    public sealed interface CommitAttempt permits CommitAttempt.Confirmed, CommitAttempt.CasConflict {

        record Confirmed(ReservationRecord reservation, int reservedCount, long version) implements CommitAttempt {}

        record CasConflict(long expectedVersion) implements CommitAttempt {}
    }

    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;

    public ReservationCommitter(EventRepository eventRepository, ReservationRepository reservationRepository) {
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public CommitAttempt tryCommit(long eventId, String normalizedGuestName, ApplicantTier tier) {
        EventState event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        if (reservationRepository.existsByEventIdAndGuestName(eventId, normalizedGuestName)) {
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
        if (!OverbookingPolicy.hasCapacity(event, tier)) {
            throw new EventCapacityExceededException(eventId, tier, event.tierLimit(tier));
        }
        int updated =
                eventRepository.incrementReservedCountIfVersionMatches(eventId, event.version(), event.tierLimit(tier));
        if (updated == 0) {
            return new CommitAttempt.CasConflict(event.version());
        }
        try {
            ReservationRecord saved = reservationRepository.insert(eventId, normalizedGuestName, tier, Instant.now());
            return new CommitAttempt.Confirmed(saved, event.reservedCount() + 1, event.version() + 1);
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
    }
}
