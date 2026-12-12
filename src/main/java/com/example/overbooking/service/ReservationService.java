package com.example.overbooking.service;

import com.example.overbooking.domain.ConcurrencyRetryExhaustedException;
import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.queue.AdmissionQueue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

@Service
public class ReservationService {

    private final AdmissionQueue admissionQueue;
    private final ReservationCommitter reservationCommitter;
    private final int maxRetries;

    @Autowired
    public ReservationService(
            AdmissionQueue admissionQueue,
            ReservationCommitter reservationCommitter,
            @Value("${app.reservation.max-retries:50}") int maxRetries
    ) {
        if (maxRetries < 1) {
            throw new IllegalArgumentException("maxRetries must be >= 1");
        }
        this.admissionQueue = admissionQueue;
        this.reservationCommitter = reservationCommitter;
        this.maxRetries = maxRetries;
    }

    public Reservation reserve(long eventId, String guestName, ReservationTier tier) {
        String normalizedGuestName = Objects.requireNonNull(guestName, "guestName must not be null").trim();
        ReservationTier resolvedTier = ReservationTier.orDefault(tier);

        return executeWithAdmissionAndRetry(
                eventId,
                resolvedTier,
                () -> reservationCommitter.tryCommit(eventId, normalizedGuestName, resolvedTier)
        );
    }

    public Reservation cancel(long eventId, long reservationId) {
        // Use PREMIUM admission priority so cancellations free slots promptly without breaking K=3 fairness.
        return executeWithAdmissionAndRetry(
                eventId,
                ReservationTier.PREMIUM,
                () -> reservationCommitter.tryCancel(eventId, reservationId)
        );
    }

    private <T> T executeWithAdmissionAndRetry(long eventId, ReservationTier queueTier, Supplier<T> action) {
        try (AdmissionQueue.Permit ignored = admissionQueue.acquire(queueTier)) {
            for (int attempt = 1; attempt <= maxRetries; attempt++) {
                try {
                    return action.get();
                } catch (OptimisticConflictException | TransientDataAccessException ex) {
                    if (attempt < maxRetries) {
                        // Break deterministic phase lockstep across concurrent permit holders.
                        LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(50_000L, 300_000L));
                        if (Thread.currentThread().isInterrupted()) {
                            throw new IllegalStateException("Interrupted while retrying reservation operation", ex);
                        }
                    }
                }
            }
            throw new ConcurrencyRetryExhaustedException(eventId, maxRetries);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting in admission queue", ex);
        }
    }
}
