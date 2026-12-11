package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.exception.DomainException;
import com.example.overbooking.guarded.exception.DuplicateReservationException;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OptimisticLockConflictException;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventReservationService {

    private static final Logger log = LoggerFactory.getLogger(EventReservationService.class);

    private record WorkloadItem(String guestName, ApplicantTier tier) {}

    private sealed interface ReserveExecution permits ReserveExecution.Succeeded, ReserveExecution.Failed {
        record Succeeded(ReservationConfirmation confirmation) implements ReserveExecution {}

        record Failed(DomainException exception, int overtakenCount, int casRetries, long queueWaitMs)
                implements ReserveExecution {}
    }

    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;
    private final ReservationCommitter reservationCommitter;
    private final PriorityAdmissionQueue admissionQueue;
    private final int maxCasRetries;

    public EventReservationService(
            EventRepository eventRepository,
            ReservationRepository reservationRepository,
            ReservationCommitter reservationCommitter,
            PriorityAdmissionQueue admissionQueue,
            @Value("${lab.guarded.max-cas-retries:50}") int maxCasRetries) {
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
        this.reservationCommitter = reservationCommitter;
        this.admissionQueue = admissionQueue;
        this.maxCasRetries = maxCasRetries;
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

    public ReservationConfirmation reserve(long eventId, String guestName, ApplicantTier tier) {
        ReserveExecution execution = executeReserve(eventId, guestName, tier);
        return switch (execution) {
            case ReserveExecution.Succeeded succeeded -> succeeded.confirmation();
            case ReserveExecution.Failed failed -> throw failed.exception();
        };
    }

    public SimulationResult simulateBurst(long eventId, SimulationSpec spec) {
        if (spec.resetBeforeRun()) {
            resetEvent(eventId);
        } else {
            eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        }

        List<WorkloadItem> workload = buildWorkload(spec);
        int totalRequests = workload.size();
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        long burstStartNanos = System.nanoTime();

        List<SimulationAttempt> attempts = new ArrayList<>(totalRequests);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<SimulationAttempt>> futures = new ArrayList<>(totalRequests);
            for (int i = 0; i < totalRequests; i++) {
                int requestIndex = i + 1;
                WorkloadItem item = workload.get(i);
                futures.add(executor.submit(() -> executeSimulatedRequest(eventId, requestIndex, item, ready, start)));
            }
            ready.await();
            start.countDown();

            for (int i = 0; i < futures.size(); i++) {
                WorkloadItem item = workload.get(i);
                try {
                    attempts.add(futures.get(i).get());
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    attempts.add(errorAttempt(
                            i + 1, item, cause == null ? "Simulation execution failed" : cause.getMessage()));
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OptimisticLockConflictException(eventId, -1L);
        }

        double totalDurationMs = Math.round(((System.nanoTime() - burstStartNanos) / 1_000_000.0) * 100.0) / 100.0;
        EventDetail eventAfter = getEventDetail(eventId);
        TierSummary premiumSummary = summarizeTier(attempts, ApplicantTier.PREMIUM);
        TierSummary standardSummary = summarizeTier(attempts, ApplicantTier.STANDARD);

        int confirmedCount = premiumSummary.confirmed() + standardSummary.confirmed();
        int capacityRejectedCount = premiumSummary.capacityRejected() + standardSummary.capacityRejected();
        int duplicateRejectedCount = premiumSummary.duplicateRejected() + standardSummary.duplicateRejected();
        int conflictRejectedCount = premiumSummary.conflictRejected() + standardSummary.conflictRejected();
        int maxOvertakesObserved = attempts.stream()
                .mapToInt(SimulationAttempt::overtakenCount)
                .max()
                .orElse(0);
        int totalCasRetries =
                attempts.stream().mapToInt(SimulationAttempt::casRetries).sum();

        log.info(
                "simulation_completed eventId={} totalRequests={} confirmed={} full={} duplicate={} conflict={} maxOvertakes={} totalCasRetries={} totalDurationMs={}",
                eventId,
                totalRequests,
                confirmedCount,
                capacityRejectedCount,
                duplicateRejectedCount,
                conflictRejectedCount,
                maxOvertakesObserved,
                totalCasRetries,
                totalDurationMs);

        return new SimulationResult(
                eventId,
                totalRequests,
                premiumSummary.total(),
                standardSummary.total(),
                spec.duplicatePairs(),
                totalDurationMs,
                maxOvertakesObserved,
                totalCasRetries,
                premiumSummary,
                standardSummary,
                eventAfter,
                attempts);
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

    private ReserveExecution executeReserve(long eventId, String guestName, ApplicantTier tier) {
        String normalizedGuestName = OverbookingPolicy.normalizeGuestName(guestName);
        int overtakenCount = 0;
        long totalWaitMs = 0L;
        int casRetries = 0;

        PriorityAdmissionQueue.AdmissionPermit permit;
        try {
            permit = acquirePermit(eventId, tier, 0, false);
        } catch (DomainException ex) {
            return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
        }
        overtakenCount = permit.overtakenCount();
        totalWaitMs = permit.waitMs();

        while (true) {
            ReservationCommitter.CommitAttempt attempt;
            try {
                attempt = reservationCommitter.tryCommit(eventId, normalizedGuestName, tier);
            } catch (DomainException ex) {
                log.debug(
                        "reservation_rejected eventId={} guest={} tier={} errorCode={} overtaken={} casRetries={} waitMs={}",
                        eventId,
                        normalizedGuestName,
                        tier,
                        ex.getErrorCode(),
                        overtakenCount,
                        casRetries,
                        totalWaitMs);
                return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
            } finally {
                admissionQueue.release();
            }

            switch (attempt) {
                case ReservationCommitter.CommitAttempt.Confirmed confirmed -> {
                    ReservationRecord saved = confirmed.reservation();
                    log.debug(
                            "reservation_confirmed eventId={} guest={} tier={} reservedCount={} version={} overtaken={} casRetries={} waitMs={}",
                            eventId,
                            saved.guestName(),
                            saved.tier(),
                            confirmed.reservedCount(),
                            confirmed.version(),
                            overtakenCount,
                            casRetries,
                            totalWaitMs);
                    return new ReserveExecution.Succeeded(new ReservationConfirmation(
                            saved.id(),
                            saved.eventId(),
                            saved.guestName(),
                            saved.tier(),
                            saved.createdAt(),
                            confirmed.reservedCount(),
                            confirmed.version(),
                            overtakenCount,
                            casRetries,
                            totalWaitMs));
                }
                case ReservationCommitter.CommitAttempt.CasConflict conflict -> {
                    casRetries++;
                    if (casRetries > maxCasRetries) {
                        return new ReserveExecution.Failed(
                                new OptimisticLockConflictException(eventId, conflict.expectedVersion()),
                                overtakenCount,
                                casRetries,
                                totalWaitMs);
                    }
                    try {
                        PriorityAdmissionQueue.AdmissionPermit retryPermit =
                                acquirePermit(eventId, tier, overtakenCount, true);
                        overtakenCount = retryPermit.overtakenCount();
                        totalWaitMs += retryPermit.waitMs();
                    } catch (DomainException ex) {
                        return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
                    }
                }
            }
        }
    }

    private PriorityAdmissionQueue.AdmissionPermit acquirePermit(
            long eventId, ApplicantTier tier, int previousOvertakenCount, boolean requeue) {
        try {
            if (requeue) {
                return admissionQueue.requeueAndAcquire(tier, previousOvertakenCount);
            }
            return admissionQueue.acquire(tier);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OptimisticLockConflictException(eventId, -1L);
        }
    }

    private SimulationAttempt executeSimulatedRequest(
            long eventId, int requestIndex, WorkloadItem item, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            start.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return errorAttempt(requestIndex, item, "Interrupted before burst start");
        }
        long startNanos = System.nanoTime();
        ReserveExecution execution = executeReserve(eventId, item.guestName(), item.tier());
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        return switch (execution) {
            case ReserveExecution.Succeeded succeeded -> {
                ReservationConfirmation confirmation = succeeded.confirmation();
                yield new SimulationAttempt(
                        requestIndex,
                        confirmation.guestName(),
                        confirmation.tier(),
                        SimulationAttemptOutcome.CONFIRMED,
                        201,
                        null,
                        null,
                        confirmation.id(),
                        confirmation.reservedCount(),
                        confirmation.version(),
                        confirmation.overtakenCount(),
                        confirmation.casRetries(),
                        confirmation.queueWaitMs(),
                        durationMs);
            }
            case ReserveExecution.Failed failed -> {
                DomainException ex = failed.exception();
                yield new SimulationAttempt(
                        requestIndex,
                        item.guestName(),
                        item.tier(),
                        classifyDomainException(ex),
                        ex.getStatus().value(),
                        ex.getErrorCode(),
                        ex.getMessage(),
                        null,
                        null,
                        null,
                        failed.overtakenCount(),
                        failed.casRetries(),
                        failed.queueWaitMs(),
                        durationMs);
            }
        };
    }

    private static SimulationAttemptOutcome classifyDomainException(DomainException ex) {
        if (ex instanceof DuplicateReservationException) {
            return SimulationAttemptOutcome.DUPLICATE;
        }
        if (ex instanceof EventCapacityExceededException) {
            return SimulationAttemptOutcome.FULL;
        }
        if (ex instanceof OptimisticLockConflictException) {
            return SimulationAttemptOutcome.CONFLICT;
        }
        return SimulationAttemptOutcome.ERROR;
    }

    private static SimulationAttempt errorAttempt(int requestIndex, WorkloadItem item, String detail) {
        return new SimulationAttempt(
                requestIndex,
                item.guestName(),
                item.tier(),
                SimulationAttemptOutcome.ERROR,
                500,
                "SIMULATION_ERROR",
                detail,
                null,
                null,
                null,
                0,
                0,
                0L,
                0L);
    }

    private static List<WorkloadItem> buildWorkload(SimulationSpec spec) {
        int totalRequests = spec.totalRequests();
        int premiumCount = spec.premiumRatioPercent() == 0
                ? 0
                : Math.max(1, Math.round(totalRequests * (spec.premiumRatioPercent() / 100.0f)));
        int standardCount = totalRequests - premiumCount;
        int effectiveDuplicatePairs = Math.min(spec.duplicatePairs(), standardCount / 2);
        int uniqueStandardCount = standardCount - (effectiveDuplicatePairs * 2);

        List<WorkloadItem> items = new ArrayList<>(totalRequests);
        for (int i = 1; i <= premiumCount; i++) {
            items.add(new WorkloadItem(String.format("SimGuest-Prem-%03d", i), ApplicantTier.PREMIUM));
        }
        for (int i = 1; i <= effectiveDuplicatePairs; i++) {
            String duplicateGuest = String.format("SimGuest-Dup-%02d", i);
            items.add(new WorkloadItem(duplicateGuest, ApplicantTier.STANDARD));
            items.add(new WorkloadItem(duplicateGuest, ApplicantTier.STANDARD));
        }
        for (int i = 1; i <= uniqueStandardCount; i++) {
            items.add(new WorkloadItem(String.format("SimGuest-Std-%03d", i), ApplicantTier.STANDARD));
        }
        Collections.shuffle(items, new Random(42L));
        return items;
    }

    private static TierSummary summarizeTier(List<SimulationAttempt> attempts, ApplicantTier tier) {
        int total = 0;
        int confirmed = 0;
        int duplicateRejected = 0;
        int capacityRejected = 0;
        int conflictRejected = 0;
        long totalWaitMs = 0L;
        for (SimulationAttempt attempt : attempts) {
            if (attempt.tier() != tier) {
                continue;
            }
            total++;
            totalWaitMs += attempt.queueWaitMs();
            switch (attempt.outcome()) {
                case CONFIRMED -> confirmed++;
                case DUPLICATE -> duplicateRejected++;
                case FULL -> capacityRejected++;
                case CONFLICT -> conflictRejected++;
                case ERROR -> {}
            }
        }
        double avgWaitMs = total == 0 ? 0.0 : Math.round(((double) totalWaitMs / total) * 100.0) / 100.0;
        return new TierSummary(total, confirmed, duplicateRejected, capacityRejected, conflictRejected, avgWaitMs);
    }
}
