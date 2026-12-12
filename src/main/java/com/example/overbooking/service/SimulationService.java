package com.example.overbooking.service;

import com.example.overbooking.domain.CapacityExceededException;
import com.example.overbooking.domain.ConcurrencyRetryExhaustedException;
import com.example.overbooking.domain.DuplicateReservationException;
import com.example.overbooking.domain.EventNotFoundException;
import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.repository.EventRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@Service
public class SimulationService {

    private final EventRepository eventRepository;
    private final EventService eventService;
    private final ReservationService reservationService;

    public SimulationService(
            EventRepository eventRepository,
            EventService eventService,
            ReservationService reservationService
    ) {
        this.eventRepository = eventRepository;
        this.eventService = eventService;
        this.reservationService = reservationService;
    }

    public SimulationResult simulate(
            long eventId,
            int totalRequests,
            int premiumRatioPercent,
            int duplicatePairs,
            boolean resetBeforeRun
    ) {
        if (resetBeforeRun) {
            eventService.resetEvent(eventId);
        } else if (eventRepository.findById(eventId).isEmpty()) {
            throw new EventNotFoundException(eventId);
        }

        int premiumCount = Math.round(totalRequests * (premiumRatioPercent / 100.0f));
        int standardCount = totalRequests - premiumCount;

        List<PlannedRequest> workload = buildWorkload(totalRequests, premiumCount, duplicatePairs);

        long startNanos = System.nanoTime();
        List<AttemptResult> attempts = executeBurst(eventId, workload);
        long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

        int confirmedCount = 0;
        int rejectedCapacityCount = 0;
        int rejectedDuplicateCount = 0;
        int otherErrorCount = 0;
        for (AttemptResult attempt : attempts) {
            switch (attempt.outcome()) {
                case CONFIRMED -> confirmedCount++;
                case REJECTED_CAPACITY -> rejectedCapacityCount++;
                case REJECTED_DUPLICATE -> rejectedDuplicateCount++;
                case ERROR -> otherErrorCount++;
            }
        }

        EventService.EventDetailSnapshot finalDetail = eventService.getEventDetail(eventId);
        return new SimulationResult(
                eventId,
                totalRequests,
                premiumCount,
                standardCount,
                duplicatePairs,
                confirmedCount,
                rejectedCapacityCount,
                rejectedDuplicateCount,
                otherErrorCount,
                durationMs,
                finalDetail,
                attempts
        );
    }

    private List<PlannedRequest> buildWorkload(int totalRequests, int premiumCount, int duplicatePairs) {
        List<ReservationTier> tiers = new ArrayList<>(totalRequests);
        for (int i = 0; i < premiumCount; i++) {
            tiers.add(ReservationTier.PREMIUM);
        }
        for (int i = premiumCount; i < totalRequests; i++) {
            tiers.add(ReservationTier.STANDARD);
        }
        Collections.shuffle(tiers);

        List<String> guestNames = new ArrayList<>(totalRequests);
        for (int i = 1; i <= duplicatePairs; i++) {
            String duplicateName = String.format(Locale.ROOT, "sim-dup-%03d", i);
            guestNames.add(duplicateName);
            guestNames.add(duplicateName);
        }
        int uniqueCount = totalRequests - (duplicatePairs * 2);
        for (int i = 1; i <= uniqueCount; i++) {
            guestNames.add(String.format(Locale.ROOT, "sim-guest-%03d", i));
        }
        Collections.shuffle(guestNames);

        List<PlannedRequest> workload = new ArrayList<>(totalRequests);
        for (int i = 0; i < totalRequests; i++) {
            workload.add(new PlannedRequest(i, guestNames.get(i), tiers.get(i)));
        }
        return workload;
    }

    private List<AttemptResult> executeBurst(long eventId, List<PlannedRequest> workload) {
        CountDownLatch readyGate = new CountDownLatch(workload.size());
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<AttemptResult>> futures = new ArrayList<>(workload.size());

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (PlannedRequest req : workload) {
                futures.add(executor.submit(() -> runSingleAttempt(eventId, req, readyGate, startGate)));
            }
            readyGate.await();
            startGate.countDown();

            List<AttemptResult> results = new ArrayList<>(workload.size());
            for (Future<AttemptResult> future : futures) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Simulation interrupted", ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException("Simulation worker failed unexpectedly", ex.getCause());
        }
    }

    private AttemptResult runSingleAttempt(
            long eventId,
            PlannedRequest req,
            CountDownLatch readyGate,
            CountDownLatch startGate
    ) {
        readyGate.countDown();
        try {
            startGate.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new AttemptResult(
                    req.index(),
                    req.guestName(),
                    req.tier(),
                    AttemptOutcome.ERROR,
                    500,
                    "INTERNAL_ERROR",
                    null,
                    0L
            );
        }

        long attemptStart = System.nanoTime();
        try {
            Reservation reservation = reservationService.reserve(eventId, req.guestName(), req.tier());
            long elapsedMs = Math.max(0L, (System.nanoTime() - attemptStart) / 1_000_000L);
            return new AttemptResult(
                    req.index(),
                    req.guestName(),
                    req.tier(),
                    AttemptOutcome.CONFIRMED,
                    201,
                    null,
                    reservation.slotNumber(),
                    elapsedMs
            );
        } catch (CapacityExceededException ex) {
            return rejectedAttempt(req, AttemptOutcome.REJECTED_CAPACITY, 409, "EVENT_CAPACITY_EXCEEDED", attemptStart);
        } catch (DuplicateReservationException ex) {
            return rejectedAttempt(req, AttemptOutcome.REJECTED_DUPLICATE, 409, "DUPLICATE_RESERVATION", attemptStart);
        } catch (ConcurrencyRetryExhaustedException ex) {
            return rejectedAttempt(req, AttemptOutcome.ERROR, 409, "CONCURRENCY_RETRY_EXHAUSTED", attemptStart);
        } catch (EventNotFoundException ex) {
            return rejectedAttempt(req, AttemptOutcome.ERROR, 404, "EVENT_NOT_FOUND", attemptStart);
        } catch (RuntimeException ex) {
            return rejectedAttempt(req, AttemptOutcome.ERROR, 500, "INTERNAL_ERROR", attemptStart);
        }
    }

    private static AttemptResult rejectedAttempt(
            PlannedRequest req,
            AttemptOutcome outcome,
            int httpStatus,
            String errorCode,
            long attemptStartNanos
    ) {
        long elapsedMs = Math.max(0L, (System.nanoTime() - attemptStartNanos) / 1_000_000L);
        return new AttemptResult(
                req.index(),
                req.guestName(),
                req.tier(),
                outcome,
                httpStatus,
                errorCode,
                null,
                elapsedMs
        );
    }

    private record PlannedRequest(int index, String guestName, ReservationTier tier) {
    }

    public enum AttemptOutcome {
        CONFIRMED,
        REJECTED_CAPACITY,
        REJECTED_DUPLICATE,
        ERROR
    }

    public record AttemptResult(
            int requestIndex,
            String guestName,
            ReservationTier tier,
            AttemptOutcome outcome,
            int httpStatus,
            String errorCode,
            Integer slotNumber,
            long durationMs
    ) {
    }

    public record SimulationResult(
            long eventId,
            int totalRequests,
            int premiumRequests,
            int standardRequests,
            int duplicatePairs,
            int confirmedCount,
            int rejectedCapacityCount,
            int rejectedDuplicateCount,
            int otherErrorCount,
            long durationMs,
            EventService.EventDetailSnapshot eventDetail,
            List<AttemptResult> attempts
    ) {
    }
}
