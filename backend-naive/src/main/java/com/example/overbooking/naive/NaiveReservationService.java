package com.example.overbooking.naive;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NaiveReservationService {

    private static final Logger log = LoggerFactory.getLogger(NaiveReservationService.class);

    private static final int DEFAULT_TOTAL_REQUESTS = 200;
    private static final int DEFAULT_PREMIUM_RATIO_PERCENT = 5;
    private static final int DEFAULT_DUPLICATE_PAIRS = 10;

    private final JdbcClient jdbcClient;
    private final long toctouDelayMs;

    public NaiveReservationService(
            JdbcClient jdbcClient,
            @Value("${lab.naive.toctou-delay-ms:40}") long toctouDelayMs) {
        this.jdbcClient = jdbcClient;
        this.toctouDelayMs = toctouDelayMs;
    }

    public List<EventDetailResponse> listEvents() {
        List<EventRecord> events = jdbcClient
                .sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        ORDER BY id ASC
                        """)
                .query(NaiveReservationService::mapEvent)
                .list();

        return events.stream()
                .map(event -> EventDetailResponse.from(event, findReservations(event.id())))
                .toList();
    }

    public EventDetailResponse getEvent(long eventId) {
        EventRecord event = findEvent(eventId);
        return EventDetailResponse.from(event, findReservations(eventId));
    }

    public CreateReservationResponse createReservation(long eventId, String guestName, ApplicantTier tier) {
        String trimmedGuestName =
                guestName == null ? "" : Normalizer.normalize(guestName, Normalizer.Form.NFKC).strip();
        if (trimmedGuestName.isEmpty()) {
            throw new NaiveApiException(
                    HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "ERROR", "guestName must not be blank");
        }
        ApplicantTier resolvedTier = tier == null ? ApplicantTier.STANDARD : tier;

        EventRecord event = findEvent(eventId);

        long existingCount = jdbcClient
                .sql("""
                        SELECT COUNT(*)
                        FROM reservations
                        WHERE event_id = :eventId AND guest_name = :guestName
                        """)
                .param("eventId", eventId)
                .param("guestName", trimmedGuestName)
                .query(Long.class)
                .single();
        if (existingCount > 0) {
            throw new NaiveApiException(
                    HttpStatus.CONFLICT, "DUPLICATE_RESERVATION", "DUPLICATE", "Duplicate reservation");
        }

        int tierLimit = resolvedTier == ApplicantTier.PREMIUM ? event.maxAllowed() : event.capacity();
        if (event.reservedCount() >= tierLimit) {
            throw new NaiveApiException(
                    HttpStatus.CONFLICT, "EVENT_CAPACITY_EXCEEDED", "FULL", "Capacity exceeded");
        }

        sleepToctouDelay();

        jdbcClient.sql("UPDATE events SET reserved_count = reserved_count + 1 WHERE id = :id")
                .param("id", eventId)
                .update();

        Instant createdAt = Instant.now();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient
                .sql("""
                        INSERT INTO reservations (event_id, guest_name, tier, created_at)
                        VALUES (:eventId, :guestName, :tier, :createdAt)
                        """)
                .param("eventId", eventId)
                .param("guestName", trimmedGuestName)
                .param("tier", resolvedTier.name())
                .param("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .update(keyHolder, "id");

        long reservationId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        EventRecord updated = findEvent(eventId);

        return new CreateReservationResponse(
                reservationId,
                eventId,
                trimmedGuestName,
                resolvedTier,
                createdAt,
                updated.reservedCount(),
                updated.version(),
                0,
                0,
                0.0);
    }

    public SimulationResultResponse simulate(long eventId, SimulationRequest request) {
        int totalRequests = request == null || request.totalRequests() == null
                ? DEFAULT_TOTAL_REQUESTS
                : request.totalRequests();
        int premiumRatioPercent = request == null || request.premiumRatioPercent() == null
                ? DEFAULT_PREMIUM_RATIO_PERCENT
                : request.premiumRatioPercent();
        int requestedDuplicatePairs = request == null || request.duplicatePairs() == null
                ? DEFAULT_DUPLICATE_PAIRS
                : request.duplicatePairs();
        boolean resetBeforeRun = request == null || request.resetBeforeRun() == null || request.resetBeforeRun();

        if (totalRequests < 1) {
            throw new NaiveApiException(
                    HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "ERROR", "totalRequests must be at least 1");
        }
        if (premiumRatioPercent < 0 || premiumRatioPercent > 100) {
            throw new NaiveApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "ERROR",
                    "premiumRatioPercent must be between 0 and 100");
        }
        if (requestedDuplicatePairs < 0) {
            throw new NaiveApiException(
                    HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "ERROR", "duplicatePairs must not be negative");
        }

        if (resetBeforeRun) {
            resetEvent(eventId);
        } else {
            findEvent(eventId);
        }

        WorkloadPlan plan = buildWorkload(totalRequests, premiumRatioPercent, requestedDuplicatePairs);
        CountDownLatch ready = new CountDownLatch(plan.requests().size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SimulationAttemptResult>> futures = new ArrayList<>(plan.requests().size());
        long burstStartNanos;

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (PlannedRequest planned : plan.requests()) {
                futures.add(executor.submit(() -> runSimulationAttempt(eventId, planned, ready, start)));
            }

            if (!ready.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for virtual threads to reach start barrier");
            }
            burstStartNanos = System.nanoTime();
            start.countDown();

            List<SimulationAttemptResult> attempts = new ArrayList<>(plan.requests().size());
            for (Future<SimulationAttemptResult> future : futures) {
                attempts.add(future.get());
            }

            double totalDurationMs = toMillis(System.nanoTime() - burstStartNanos);
            EventDetailResponse event = getEvent(eventId);
            TierSummary premiumSummary = summarizeTier(attempts, ApplicantTier.PREMIUM);
            TierSummary standardSummary = summarizeTier(attempts, ApplicantTier.STANDARD);

            log.info(
                    "Naive simulation complete: eventId={}, total={}, premium={}, standard={}, duplicatePairs={}, reservedCount={}, maxAllowed={}, overbooked={}, duplicateGuestCount={}, bufferViolationsCount={}, durationMs={}",
                    eventId,
                    totalRequests,
                    plan.premiumCount(),
                    plan.standardCount(),
                    plan.effectiveDuplicatePairs(),
                    event.reservedCount(),
                    event.maxAllowed(),
                    event.overbooked(),
                    event.duplicateGuestCount(),
                    event.bufferViolationsCount(),
                    totalDurationMs);

            return new SimulationResultResponse(
                    eventId,
                    totalRequests,
                    plan.premiumCount(),
                    plan.standardCount(),
                    plan.effectiveDuplicatePairs(),
                    totalDurationMs,
                    0,
                    0,
                    premiumSummary,
                    standardSummary,
                    event,
                    attempts);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Simulation interrupted", ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException("Simulation worker failed", ex.getCause());
        }
    }

    @Transactional
    public EventDetailResponse resetEvent(long eventId) {
        findEvent(eventId);
        jdbcClient.sql("DELETE FROM reservations WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
        jdbcClient.sql("UPDATE events SET reserved_count = 0, version = 0 WHERE id = :eventId")
                .param("eventId", eventId)
                .update();
        return getEvent(eventId);
    }

    private SimulationAttemptResult runSimulationAttempt(
            long eventId, PlannedRequest planned, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(15, TimeUnit.SECONDS)) {
                return new SimulationAttemptResult(
                        planned.requestIndex(),
                        planned.guestName(),
                        planned.tier(),
                        "ERROR",
                        HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        "BARRIER_TIMEOUT",
                        null,
                        0,
                        0,
                        0.0,
                        0.0,
                        "Timed out waiting for simulation start barrier");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new SimulationAttemptResult(
                    planned.requestIndex(),
                    planned.guestName(),
                    planned.tier(),
                    "ERROR",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    "INTERRUPTED",
                    null,
                    0,
                    0,
                    0.0,
                    0.0,
                    "Interrupted waiting for simulation start barrier");
        }

        long attemptStartNanos = System.nanoTime();
        try {
            CreateReservationResponse created = createReservation(eventId, planned.guestName(), planned.tier());
            double durationMs = toMillis(System.nanoTime() - attemptStartNanos);
            return new SimulationAttemptResult(
                    planned.requestIndex(),
                    planned.guestName(),
                    planned.tier(),
                    "CONFIRMED",
                    HttpStatus.CREATED.value(),
                    null,
                    created.id(),
                    created.overtakenCount(),
                    created.casRetries(),
                    created.queueWaitMs(),
                    durationMs,
                    null);
        } catch (NaiveApiException ex) {
            double durationMs = toMillis(System.nanoTime() - attemptStartNanos);
            return new SimulationAttemptResult(
                    planned.requestIndex(),
                    planned.guestName(),
                    planned.tier(),
                    ex.outcome(),
                    ex.getStatusCode().value(),
                    ex.errorCode(),
                    null,
                    0,
                    0,
                    0.0,
                    durationMs,
                    ex.getReason());
        } catch (Exception ex) {
            double durationMs = toMillis(System.nanoTime() - attemptStartNanos);
            return new SimulationAttemptResult(
                    planned.requestIndex(),
                    planned.guestName(),
                    planned.tier(),
                    "ERROR",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(),
                    "INTERNAL_ERROR",
                    null,
                    0,
                    0,
                    0.0,
                    durationMs,
                    ex.getMessage());
        }
    }

    private static WorkloadPlan buildWorkload(
            int totalRequests, int premiumRatioPercent, int requestedDuplicatePairs) {
        int premiumCount = premiumRatioPercent == 0
                ? 0
                : Math.min(totalRequests, Math.max(1, (int) Math.round(totalRequests * (premiumRatioPercent / 100.0))));
        int standardCount = totalRequests - premiumCount;

        int maxPairs = (premiumCount / 2) + (standardCount / 2);
        int effectiveDuplicatePairs = Math.min(requestedDuplicatePairs, maxPairs);

        int premiumDuplicatePairs = 0;
        if (effectiveDuplicatePairs > 0 && premiumCount >= 2) {
            int proportional =
                    Math.max(1, (int) Math.round(effectiveDuplicatePairs * (premiumCount / (double) totalRequests)));
            premiumDuplicatePairs = Math.min(effectiveDuplicatePairs, Math.min(premiumCount / 2, proportional));
        }
        int standardDuplicatePairs = effectiveDuplicatePairs - premiumDuplicatePairs;
        if (standardDuplicatePairs > standardCount / 2) {
            int overflow = standardDuplicatePairs - (standardCount / 2);
            standardDuplicatePairs = standardCount / 2;
            premiumDuplicatePairs = Math.min(premiumCount / 2, premiumDuplicatePairs + overflow);
        }

        List<String> premiumGuests = new ArrayList<>(premiumCount);
        for (int pair = 1; pair <= premiumDuplicatePairs; pair++) {
            String duplicateName = "vip-dup-%02d".formatted(pair);
            premiumGuests.add(duplicateName);
            premiumGuests.add(duplicateName);
        }
        int uniquePremiumCount = premiumCount - (premiumDuplicatePairs * 2);
        for (int i = 1; i <= uniquePremiumCount; i++) {
            premiumGuests.add("vip-%03d".formatted(i));
        }

        List<String> standardGuests = new ArrayList<>(standardCount);
        for (int pair = 1; pair <= standardDuplicatePairs; pair++) {
            String duplicateName = "std-dup-%02d".formatted(pair);
            standardGuests.add(duplicateName);
            standardGuests.add(duplicateName);
        }
        int uniqueStandardCount = standardCount - (standardDuplicatePairs * 2);
        for (int i = 1; i <= uniqueStandardCount; i++) {
            standardGuests.add("std-%03d".formatted(i));
        }

        boolean[] isPremiumSlot = new boolean[totalRequests];
        for (int k = 0; k < premiumCount; k++) {
            int slotIndex = (int) (((long) (k + 1) * totalRequests) / premiumCount) - 1;
            isPremiumSlot[slotIndex] = true;
        }

        List<PlannedRequest> requests = new ArrayList<>(totalRequests);
        int premiumCursor = 0;
        int standardCursor = 0;
        for (int index = 0; index < totalRequests; index++) {
            if (isPremiumSlot[index]) {
                requests.add(new PlannedRequest(index, premiumGuests.get(premiumCursor++), ApplicantTier.PREMIUM));
            } else {
                requests.add(new PlannedRequest(index, standardGuests.get(standardCursor++), ApplicantTier.STANDARD));
            }
        }

        return new WorkloadPlan(premiumCount, standardCount, effectiveDuplicatePairs, requests);
    }

    private static TierSummary summarizeTier(List<SimulationAttemptResult> attempts, ApplicantTier tier) {
        int total = 0;
        int confirmed = 0;
        int duplicateRejected = 0;
        int capacityRejected = 0;
        int conflictRejected = 0;
        double waitSum = 0.0;

        for (SimulationAttemptResult attempt : attempts) {
            if (attempt.tier() != tier) {
                continue;
            }
            total++;
            waitSum += attempt.queueWaitMs();
            switch (attempt.outcome()) {
                case "CONFIRMED" -> confirmed++;
                case "DUPLICATE" -> duplicateRejected++;
                case "FULL" -> capacityRejected++;
                case "CONFLICT" -> conflictRejected++;
                default -> {}
            }
        }

        double avgWaitMs = total == 0 ? 0.0 : round2(waitSum / total);
        return new TierSummary(total, confirmed, duplicateRejected, capacityRejected, conflictRejected, avgWaitMs);
    }

    private static double toMillis(long nanos) {
        return round2(nanos / 1_000_000.0);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private EventRecord findEvent(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        WHERE id = :id
                        """)
                .param("id", eventId)
                .query(NaiveReservationService::mapEvent)
                .optional()
                .orElseThrow(() -> new NaiveApiException(
                        HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "ERROR", "Event not found: " + eventId));
    }

    private List<ReservationResponse> findReservations(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, event_id, guest_name, tier, created_at
                        FROM reservations
                        WHERE event_id = :eventId
                        ORDER BY id ASC
                        """)
                .param("eventId", eventId)
                .query(NaiveReservationService::mapReservation)
                .list();
    }

    private void sleepToctouDelay() {
        if (toctouDelayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(toctouDelayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during TOCTOU delay", ex);
        }
    }

    private static EventRecord mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new EventRecord(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("capacity"),
                rs.getInt("overbooking_limit"),
                rs.getInt("reserved_count"),
                rs.getLong("version"));
    }

    private static ReservationResponse mapReservation(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new ReservationResponse(
                rs.getLong("id"),
                rs.getLong("event_id"),
                rs.getString("guest_name"),
                ApplicantTier.valueOf(rs.getString("tier")),
                createdAt.toInstant());
    }

    private record PlannedRequest(int requestIndex, String guestName, ApplicantTier tier) {}

    private record WorkloadPlan(
            int premiumCount, int standardCount, int effectiveDuplicatePairs, List<PlannedRequest> requests) {}
}
