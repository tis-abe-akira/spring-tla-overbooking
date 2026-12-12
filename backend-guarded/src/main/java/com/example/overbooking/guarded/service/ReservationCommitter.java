package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.CancelDecision;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.domain.ReservationStatus;
import com.example.overbooking.guarded.exception.DuplicateReservationException;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OverbookingErrorCode;
import com.example.overbooking.guarded.exception.ReservationAlreadyCancelledException;
import com.example.overbooking.guarded.exception.ReservationNotFoundException;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationCommitter {

    private static final Logger log = LoggerFactory.getLogger(ReservationCommitter.class);

    public sealed interface CommitAttempt permits CommitAttempt.Confirmed, CommitAttempt.CasConflict {

        record Confirmed(ReservationRecord reservation, int reservedCount, long version) implements CommitAttempt {}

        record CasConflict(long expectedVersion) implements CommitAttempt {}
    }

    public sealed interface CancelAttempt permits CancelAttempt.Cancelled, CancelAttempt.CasConflict {

        record Cancelled(ReservationRecord reservation, int reservedCount, long version) implements CancelAttempt {}

        record CasConflict(long expectedVersion) implements CancelAttempt {}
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
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "DUPLICATE",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.DUPLICATE_RESERVATION.code());
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
        if (!OverbookingPolicy.hasCapacity(event, tier)) {
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "FULL",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED.code());
            throw new EventCapacityExceededException(eventId, tier, event.tierLimit(tier));
        }
        int updated =
                eventRepository.incrementReservedCountIfVersionMatches(eventId, event.version(), event.tierLimit(tier));
        if (updated == 0) {
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "CAS_CONFLICT",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    "NONE");
            return new CommitAttempt.CasConflict(event.version());
        }
        try {
            ReservationRecord saved = reservationRepository.insert(eventId, normalizedGuestName, tier, Instant.now());
            String slotZone = event.reservedCount() < event.capacity() ? "BASE_CAPACITY" : "PREMIUM_BUFFER";
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "CONFIRMED",
                    slotZone,
                    event.reservedCount() + 1,
                    event.version() + 1,
                    "NONE");
            return new CommitAttempt.Confirmed(saved, event.reservedCount() + 1, event.version() + 1);
        } catch (DataIntegrityViolationException ex) {
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "DUPLICATE",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.DUPLICATE_RESERVATION.code());
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
    }

    @Transactional
    public CancelAttempt tryCancel(long eventId, long reservationId) {
        EventState event = eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        ReservationRecord reservation = reservationRepository
                .findByIdAndEventId(reservationId, eventId)
                .orElseThrow(() -> {
                    logCancelDecision(
                            event,
                            reservationId,
                            "NONE",
                            "NONE",
                            "NOT_FOUND",
                            event.reservedCount(),
                            event.version(),
                            OverbookingErrorCode.RESERVATION_NOT_FOUND.code());
                    return new ReservationNotFoundException(eventId, reservationId);
                });

        CancelDecision decision = OverbookingPolicy.evaluateCancel(event, event.version(), reservation);
        switch (decision) {
            case CancelDecision.AlreadyCancelled ignored -> {
                logCancelDecision(
                        event,
                        reservationId,
                        reservation.guestName(),
                        reservation.tier().name(),
                        "ALREADY_CANCELLED",
                        event.reservedCount(),
                        event.version(),
                        OverbookingErrorCode.RESERVATION_ALREADY_CANCELLED.code());
                throw new ReservationAlreadyCancelledException(eventId, reservationId);
            }
            case CancelDecision.Conflict ignored -> {
                logCancelDecision(
                        event,
                        reservationId,
                        reservation.guestName(),
                        reservation.tier().name(),
                        "CAS_CONFLICT",
                        event.reservedCount(),
                        event.version(),
                        "NONE");
                return new CancelAttempt.CasConflict(event.version());
            }
            case CancelDecision.Cancelled cancelled -> {
                int updatedEvent = eventRepository.decrementReservedCountIfVersionMatches(eventId, event.version());
                if (updatedEvent == 0) {
                    logCancelDecision(
                            event,
                            reservationId,
                            reservation.guestName(),
                            reservation.tier().name(),
                            "CAS_CONFLICT",
                            event.reservedCount(),
                            event.version(),
                            "NONE");
                    return new CancelAttempt.CasConflict(event.version());
                }
                Instant cancelledAt = Instant.now();
                int updatedReservation =
                        reservationRepository.markCancelledIfConfirmed(eventId, reservationId, cancelledAt);
                if (updatedReservation == 0) {
                    logCancelDecision(
                            event,
                            reservationId,
                            reservation.guestName(),
                            reservation.tier().name(),
                            "ALREADY_CANCELLED",
                            event.reservedCount(),
                            event.version(),
                            OverbookingErrorCode.RESERVATION_ALREADY_CANCELLED.code());
                    throw new ReservationAlreadyCancelledException(eventId, reservationId);
                }
                ReservationRecord updatedRecord = new ReservationRecord(
                        reservation.id(),
                        reservation.eventId(),
                        reservation.guestName(),
                        reservation.tier(),
                        ReservationStatus.CANCELLED,
                        reservation.createdAt(),
                        cancelledAt);
                logCancelDecision(
                        event,
                        reservationId,
                        reservation.guestName(),
                        reservation.tier().name(),
                        "CANCELLED",
                        cancelled.nextState().reservedCount(),
                        cancelled.nextState().version(),
                        "NONE");
                return new CancelAttempt.Cancelled(
                        updatedRecord,
                        cancelled.nextState().reservedCount(),
                        cancelled.nextState().version());
            }
        }
    }

    private void logCancelDecision(
            EventState event,
            long reservationId,
            String guestName,
            String tier,
            String outcome,
            int reservedCountAfter,
            long versionAfter,
            String errorCode) {
        if (!log.isDebugEnabled()) {
            return;
        }
        log.atDebug()
                .addKeyValue("event", OverbookingLogEvent.CANCEL_DECISION_TRACE.eventName())
                .addKeyValue("eventId", event.id())
                .addKeyValue("reservationId", reservationId)
                .addKeyValue("guestName", guestName)
                .addKeyValue("tier", tier)
                .addKeyValue("outcome", outcome)
                .addKeyValue("reservedCountBefore", event.reservedCount())
                .addKeyValue("reservedCountAfter", reservedCountAfter)
                .addKeyValue("versionBefore", event.version())
                .addKeyValue("versionAfter", versionAfter)
                .addKeyValue("errorCode", errorCode)
                .log("Cancel decision snapshot");
    }

    private void logCommitDecision(
            EventState event,
            String guestName,
            ApplicantTier tier,
            String outcome,
            String slotZone,
            int reservedCountAfter,
            long versionAfter,
            String errorCode) {
        if (!log.isDebugEnabled()) {
            return;
        }
        log.atDebug()
                .addKeyValue("event", OverbookingLogEvent.COMMIT_DECISION_TRACE.eventName())
                .addKeyValue("eventId", event.id())
                .addKeyValue("guestName", guestName)
                .addKeyValue("tier", tier.name())
                .addKeyValue("outcome", outcome)
                .addKeyValue("slotZone", slotZone)
                .addKeyValue("capacity", event.capacity())
                .addKeyValue("overbookingLimit", event.overbookingLimit())
                .addKeyValue("tierLimit", event.tierLimit(tier))
                .addKeyValue("reservedCountBefore", event.reservedCount())
                .addKeyValue("reservedCountAfter", reservedCountAfter)
                .addKeyValue("versionBefore", event.version())
                .addKeyValue("versionAfter", versionAfter)
                .addKeyValue("errorCode", errorCode)
                .log("Commit decision snapshot");
    }
}
