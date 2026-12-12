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

        try (AdmissionQueue.Permit ignored = admissionQueue.acquire(resolvedTier)) {
            for (int attempt = 1; attempt <= maxRetries; attempt++) {
                try {
                    return reservationCommitter.tryCommit(eventId, normalizedGuestName, resolvedTier);
                } catch (OptimisticConflictException | TransientDataAccessException ex) {
                    // Retry transient concurrency conflicts within the bounded retry budget.
                }
            }
            throw new ConcurrencyRetryExhaustedException(eventId, maxRetries);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting in admission queue", ex);
        }
    }
}
