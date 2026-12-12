package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.AdmissionDecisionSnapshot;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.exception.DomainException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OptimisticLockConflictException;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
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
        ReserveExecution execution = executeReserve(eventId, guestName, tier, true);
        return switch (execution) {
            case ReserveExecution.Succeeded succeeded -> succeeded.confirmation();
            case ReserveExecution.Failed failed -> throw failed.exception();
        };
    }

    public CancelConfirmation cancel(long eventId, long reservationId) {
        int casRetries = 0;
        while (true) {
            ReservationCommitter.CancelAttempt attempt;
            try {
                attempt = reservationCommitter.tryCancel(eventId, reservationId);
            } catch (DomainException ex) {
                logReservationCancelRejected(eventId, reservationId, ex, casRetries);
                throw ex;
            }

            switch (attempt) {
                case ReservationCommitter.CancelAttempt.Cancelled cancelled -> {
                    ReservationRecord record = cancelled.reservation();
                    log.atInfo()
                            .addKeyValue("event", OverbookingLogEvent.RESERVATION_CANCELLED.eventName())
                            .addKeyValue("eventId", eventId)
                            .addKeyValue("reservationId", record.id())
                            .addKeyValue("guestName", record.guestName())
                            .addKeyValue("tier", record.tier().name())
                            .addKeyValue("outcome", "CANCELLED")
                            .addKeyValue("reservedCount", cancelled.reservedCount())
                            .addKeyValue("version", cancelled.version())
                            .addKeyValue("casRetries", casRetries)
                            .log("Reservation cancelled");
                    return new CancelConfirmation(
                            record.id(),
                            record.eventId(),
                            record.guestName(),
                            record.tier(),
                            record.status(),
                            record.createdAt(),
                            record.cancelledAt(),
                            cancelled.reservedCount(),
                            cancelled.version(),
                            casRetries);
                }
                case ReservationCommitter.CancelAttempt.CasConflict conflict -> {
                    casRetries++;
                    if (casRetries > maxCasRetries) {
                        DomainException ex = new OptimisticLockConflictException(eventId, conflict.expectedVersion());
                        logReservationCancelRejected(eventId, reservationId, ex, casRetries);
                        throw ex;
                    }
                }
            }
        }
    }

    public SimulationResult simulateBurst(long eventId, SimulationSpec spec) {
        if (spec.resetBeforeRun()) {
            resetEvent(eventId);
        } else {
            eventRepository.findById(eventId).orElseThrow(() -> new EventNotFoundException(eventId));
        }

        List<WorkloadItem> workload = buildWorkload(spec);
        int totalRequests = workload.size();
        Map<String, String> parentMdc = MDC.getCopyOfContextMap();
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        long burstStartNanos = System.nanoTime();

        List<SimulationAttempt> attempts = new ArrayList<>(totalRequests);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<SimulationAttempt>> futures = new ArrayList<>(totalRequests);
            for (int i = 0; i < totalRequests; i++) {
                int requestIndex = i + 1;
                WorkloadItem item = workload.get(i);
                futures.add(executor.submit(
                        () -> executeSimulatedRequest(eventId, requestIndex, item, ready, start, parentMdc)));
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

        log.atInfo()
                .addKeyValue("event", OverbookingLogEvent.SIMULATION_COMPLETED.eventName())
                .addKeyValue("eventId", eventId)
                .addKeyValue("totalRequests", totalRequests)
                .addKeyValue("premiumRequests", premiumSummary.total())
                .addKeyValue("standardRequests", standardSummary.total())
                .addKeyValue("confirmed", confirmedCount)
                .addKeyValue("full", capacityRejectedCount)
                .addKeyValue("duplicate", duplicateRejectedCount)
                .addKeyValue("conflict", conflictRejectedCount)
                .addKeyValue("maxOvertakes", maxOvertakesObserved)
                .addKeyValue("totalCasRetries", totalCasRetries)
                .addKeyValue("totalDurationMs", totalDurationMs)
                .addKeyValue("overbooked", eventAfter.event().isOverbooked())
                .addKeyValue("duplicateGuests", OverbookingPolicy.countDuplicateGuests(eventAfter.reservations()))
                .addKeyValue(
                        "bufferViolations",
                        OverbookingPolicy.countBufferViolations(
                                eventAfter.event().capacity(), eventAfter.reservations()))
                .log("Burst simulation completed");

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
        log.atInfo()
                .addKeyValue("event", OverbookingLogEvent.EVENT_RESET.eventName())
                .addKeyValue("eventId", eventId)
                .log("Event reset");
        return new EventDetail(resetState, List.of());
    }

    private ReserveExecution executeReserve(
            long eventId, String guestName, ApplicantTier tier, boolean perRequestInfo) {
        String normalizedGuestName = OverbookingPolicy.normalizeGuestName(guestName);
        int overtakenCount = 0;
        long totalWaitMs = 0L;
        int casRetries = 0;

        PriorityAdmissionQueue.AdmissionPermit permit;
        try {
            permit = acquirePermit(eventId, normalizedGuestName, tier, 0, false);
        } catch (DomainException ex) {
            logReservationRejected(
                    perRequestInfo, eventId, normalizedGuestName, tier, ex, overtakenCount, casRetries, totalWaitMs);
            return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
        }
        overtakenCount = permit.overtakenCount();
        totalWaitMs = permit.waitMs();

        while (true) {
            ReservationCommitter.CommitAttempt attempt;
            try {
                attempt = reservationCommitter.tryCommit(eventId, normalizedGuestName, tier);
            } catch (DomainException ex) {
                logReservationRejected(
                        perRequestInfo,
                        eventId,
                        normalizedGuestName,
                        tier,
                        ex,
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
                    logReservationConfirmed(
                            perRequestInfo,
                            eventId,
                            saved,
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
                        DomainException ex = new OptimisticLockConflictException(eventId, conflict.expectedVersion());
                        logReservationRejected(
                                perRequestInfo,
                                eventId,
                                normalizedGuestName,
                                tier,
                                ex,
                                overtakenCount,
                                casRetries,
                                totalWaitMs);
                        return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
                    }
                    try {
                        PriorityAdmissionQueue.AdmissionPermit retryPermit =
                                acquirePermit(eventId, normalizedGuestName, tier, overtakenCount, true);
                        overtakenCount = retryPermit.overtakenCount();
                        totalWaitMs += retryPermit.waitMs();
                    } catch (DomainException ex) {
                        logReservationRejected(
                                perRequestInfo,
                                eventId,
                                normalizedGuestName,
                                tier,
                                ex,
                                overtakenCount,
                                casRetries,
                                totalWaitMs);
                        return new ReserveExecution.Failed(ex, overtakenCount, casRetries, totalWaitMs);
                    }
                }
            }
        }
    }

    private void logReservationConfirmed(
            boolean perRequestInfo,
            long eventId,
            ReservationRecord saved,
            int reservedCount,
            long version,
            int overtakenCount,
            int casRetries,
            long queueWaitMs) {
        log.atLevel(perRequestInfo ? Level.INFO : Level.DEBUG)
                .addKeyValue("event", OverbookingLogEvent.RESERVATION_CONFIRMED.eventName())
                .addKeyValue("eventId", eventId)
                .addKeyValue("reservationId", saved.id())
                .addKeyValue("guestName", saved.guestName())
                .addKeyValue("tier", saved.tier().name())
                .addKeyValue("outcome", SimulationAttemptOutcome.CONFIRMED.name())
                .addKeyValue("reservedCount", reservedCount)
                .addKeyValue("version", version)
                .addKeyValue("overtakenCount", overtakenCount)
                .addKeyValue("casRetries", casRetries)
                .addKeyValue("queueWaitMs", queueWaitMs)
                .log("Reservation confirmed");
    }

    private void logReservationRejected(
            boolean perRequestInfo,
            long eventId,
            String normalizedGuestName,
            ApplicantTier tier,
            DomainException ex,
            int overtakenCount,
            int casRetries,
            long queueWaitMs) {
        Level level = perRequestInfo ? ex.getErrorCode().logLevel() : Level.DEBUG;
        log.atLevel(level)
                .addKeyValue("event", OverbookingLogEvent.RESERVATION_REJECTED.eventName())
                .addKeyValue("eventId", eventId)
                .addKeyValue("guestName", normalizedGuestName)
                .addKeyValue("tier", tier.name())
                .addKeyValue("outcome", classifyDomainException(ex).name())
                .addKeyValue("errorCode", ex.getErrorCode().code())
                .addKeyValue("messageKey", ex.getErrorCode().messageKey())
                .addKeyValue("httpStatus", ex.getErrorCode().httpStatus().value())
                .addKeyValue("overtakenCount", overtakenCount)
                .addKeyValue("casRetries", casRetries)
                .addKeyValue("queueWaitMs", queueWaitMs)
                .log("Reservation rejected");
    }

    private PriorityAdmissionQueue.AdmissionPermit acquirePermit(
            long eventId, String normalizedGuestName, ApplicantTier tier, int previousOvertakenCount, boolean requeue) {
        try {
            PriorityAdmissionQueue.AdmissionPermit permit = requeue
                    ? admissionQueue.requeueAndAcquire(tier, previousOvertakenCount)
                    : admissionQueue.acquire(tier);
            logAdmissionDecision(eventId, normalizedGuestName, permit);
            return permit;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OptimisticLockConflictException(eventId, -1L);
        }
    }

    private void logAdmissionDecision(
            long eventId, String normalizedGuestName, PriorityAdmissionQueue.AdmissionPermit permit) {
        if (!log.isDebugEnabled()) {
            return;
        }
        AdmissionDecisionSnapshot decision = permit.decision();
        log.atDebug()
                .addKeyValue("event", OverbookingLogEvent.ADMISSION_DECISION_TRACE.eventName())
                .addKeyValue("eventId", eventId)
                .addKeyValue("guestName", normalizedGuestName)
                .addKeyValue("tier", decision.tier().name())
                .addKeyValue("admissionReason", decision.reason().name())
                .addKeyValue("requeued", permit.requeued())
                .addKeyValue("selectedIndex", decision.selectedIndex())
                .addKeyValue("queueDepthBefore", decision.queueDepthBefore())
                .addKeyValue("waitingPremiumBefore", decision.waitingPremiumBefore())
                .addKeyValue("waitingStandardBefore", decision.waitingStandardBefore())
                .addKeyValue("blockingStandardWaiting", decision.blockingStandardWaiting())
                .addKeyValue("overtakenCount", decision.overtakenCount())
                .addKeyValue("overtakenByThisAdmission", decision.overtakenByThisAdmission())
                .addKeyValue("maxOvertakes", decision.maxOvertakes())
                .addKeyValue("activeCommitsAfter", permit.activeCommitsAfter())
                .addKeyValue("maxConcurrentCommits", permit.maxConcurrentCommits())
                .addKeyValue("queueWaitMs", permit.waitMs())
                .log("Admission decision snapshot");
    }

    private SimulationAttempt executeSimulatedRequest(
            long eventId,
            int requestIndex,
            WorkloadItem item,
            CountDownLatch ready,
            CountDownLatch start,
            Map<String, String> parentMdc) {
        Map<String, String> previousMdc = MDC.getCopyOfContextMap();
        Map<String, String> childMdc = parentMdc == null ? new HashMap<>() : new HashMap<>(parentMdc);
        childMdc.put("simulationIndex", String.valueOf(requestIndex));
        MDC.setContextMap(childMdc);
        try {
            ready.countDown();
            try {
                start.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return errorAttempt(requestIndex, item, "Interrupted before burst start");
            }
            long startNanos = System.nanoTime();
            ReserveExecution execution = executeReserve(eventId, item.guestName(), item.tier(), false);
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
                            ex.getErrorCode().httpStatus().value(),
                            ex.getErrorCode().code(),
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
        } finally {
            if (previousMdc == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousMdc);
            }
        }
    }

    private void logReservationCancelRejected(long eventId, long reservationId, DomainException ex, int casRetries) {
        log.atLevel(ex.getErrorCode().logLevel())
                .addKeyValue("event", OverbookingLogEvent.RESERVATION_CANCEL_REJECTED.eventName())
                .addKeyValue("eventId", eventId)
                .addKeyValue("reservationId", reservationId)
                .addKeyValue("outcome", classifyCancelException(ex))
                .addKeyValue("errorCode", ex.getErrorCode().code())
                .addKeyValue("messageKey", ex.getErrorCode().messageKey())
                .addKeyValue("httpStatus", ex.getErrorCode().httpStatus().value())
                .addKeyValue("casRetries", casRetries)
                .log("Reservation cancellation rejected");
    }

    private static String classifyCancelException(DomainException ex) {
        return switch (ex.getErrorCode()) {
            case RESERVATION_ALREADY_CANCELLED -> "ALREADY_CANCELLED";
            case RESERVATION_NOT_FOUND, EVENT_NOT_FOUND -> "NOT_FOUND";
            case OPTIMISTIC_LOCK_CONFLICT -> "CONFLICT";
            case DUPLICATE_RESERVATION, EVENT_CAPACITY_EXCEEDED, VALIDATION_ERROR -> "ERROR";
        };
    }

    private static SimulationAttemptOutcome classifyDomainException(DomainException ex) {
        return switch (ex.getErrorCode()) {
            case DUPLICATE_RESERVATION -> SimulationAttemptOutcome.DUPLICATE;
            case EVENT_CAPACITY_EXCEEDED -> SimulationAttemptOutcome.FULL;
            case OPTIMISTIC_LOCK_CONFLICT -> SimulationAttemptOutcome.CONFLICT;
            case EVENT_NOT_FOUND, VALIDATION_ERROR, RESERVATION_NOT_FOUND, RESERVATION_ALREADY_CANCELLED ->
                SimulationAttemptOutcome.ERROR;
        };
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
