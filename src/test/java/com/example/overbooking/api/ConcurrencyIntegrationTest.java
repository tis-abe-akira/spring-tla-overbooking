package com.example.overbooking.api;

import com.example.overbooking.domain.CapacityExceededException;
import com.example.overbooking.domain.DuplicateReservationException;
import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationAlreadyCancelledException;
import com.example.overbooking.domain.ReservationStatus;
import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.service.EventService;
import com.example.overbooking.service.ReservationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ConcurrencyIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EventService eventService;

    @Autowired
    private ReservationService reservationService;

    @BeforeEach
    void setUp() {
        eventService.resetEvent(1L);
    }

    @Test
    void concurrentDoubleSubmitAllowsExactlyOneConfirmation() throws Exception {
        int threads = 50;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger confirmed = new AtomicInteger();
        AtomicInteger duplicates = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                String paddedName = (i % 2 == 0) ? "ConcurrentAlice" : "  ConcurrentAlice  ";
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, paddedName, ReservationTier.STANDARD);
                        confirmed.incrementAndGet();
                    } catch (DuplicateReservationException ex) {
                        duplicates.incrementAndGet();
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(confirmed.get()).isEqualTo(1);
        assertThat(duplicates.get()).isEqualTo(threads - 1);
        assertThat(unexpected.get()).isZero();

        EventService.EventDetailSnapshot detail = eventService.getEventDetail(1L);
        assertThat(detail.actualReservationCount()).isEqualTo(1);
        assertThat(detail.countConsistent()).isTrue();
        assertThat(detail.duplicateGuestCount()).isZero();
    }

    @Test
    void retriesOptimisticConflictsCleanlyWhenCapacityRemains() throws Exception {
        int threads = 40;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger confirmed = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                String guestName = "distinct-guest-" + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, guestName, ReservationTier.STANDARD);
                        confirmed.incrementAndGet();
                    } catch (RuntimeException ex) {
                        errors.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(confirmed.get()).isEqualTo(threads);
        assertThat(errors.get()).isZero();

        EventService.EventDetailSnapshot detail = eventService.getEventDetail(1L);
        assertThat(detail.event().reservedCount()).isEqualTo(threads);
        assertThat(detail.actualReservationCount()).isEqualTo(threads);
        assertThat(detail.countConsistent()).isTrue();
    }

    @Test
    void enforcesBufferBoundaryUnderConcurrentStandardAndPremiumContention() throws Exception {
        for (int i = 1; i <= 99; i++) {
            reservationService.reserve(1L, "prefill-" + i, ReservationTier.STANDARD);
        }

        int standardContenders = 15;
        int premiumContenders = 5;
        int totalContenders = standardContenders + premiumContenders;
        CountDownLatch ready = new CountDownLatch(totalContenders);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger standardRejected = new AtomicInteger();
        AtomicInteger premiumConfirmed = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(totalContenders);
            for (int i = 0; i < standardContenders; i++) {
                String guestName = "race-std-" + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, guestName, ReservationTier.STANDARD);
                    } catch (CapacityExceededException ex) {
                        standardRejected.incrementAndGet();
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }
            for (int i = 0; i < premiumContenders; i++) {
                String guestName = "race-prm-" + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, guestName, ReservationTier.PREMIUM);
                        premiumConfirmed.incrementAndGet();
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(unexpected.get()).isZero();
        assertThat(premiumConfirmed.get()).isEqualTo(premiumContenders);
        assertThat(standardRejected.get()).isGreaterThanOrEqualTo(standardContenders - 1);

        EventService.EventDetailSnapshot detail = eventService.getEventDetail(1L);
        assertThat(detail.standardConfirmedCount()).isLessThanOrEqualTo(100);
        assertThat(detail.premiumConfirmedCount()).isEqualTo(premiumContenders);
        assertThat(detail.bufferViolationsCount()).isZero();
        assertThat(detail.duplicateGuestCount()).isZero();
        assertThat(detail.countConsistent()).isTrue();
    }

    @Test
    void executesVirtualThreadBurstSimulationAndPreservesAllInvariants() throws Exception {
        String responseJson = mockMvc.perform(post("/api/events/1/simulate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "totalRequests": 200,
                                  "premiumRatioPercent": 5,
                                  "duplicatePairs": 10,
                                  "resetBeforeRun": true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").value(1))
                .andExpect(jsonPath("$.totalRequests").value(200))
                .andExpect(jsonPath("$.premiumRequests").value(10))
                .andExpect(jsonPath("$.standardRequests").value(190))
                .andExpect(jsonPath("$.duplicatePairs").value(10))
                .andExpect(jsonPath("$.otherErrorCount").value(0))
                .andExpect(jsonPath("$.confirmedCount", lessThanOrEqualTo(110)))
                .andExpect(jsonPath("$.attempts", hasSize(200)))
                .andExpect(jsonPath("$.eventDetail.countConsistent").value(true))
                .andExpect(jsonPath("$.eventDetail.duplicateGuestCount").value(0))
                .andExpect(jsonPath("$.eventDetail.bufferViolationsCount").value(0))
                .andExpect(jsonPath("$.eventDetail.standardConfirmedCount", lessThanOrEqualTo(100)))
                .andExpect(jsonPath("$.eventDetail.premiumConfirmedCount", lessThanOrEqualTo(10)))
                .andReturn()
                .getResponse()
                .getContentAsString();

        var mapper = new tools.jackson.databind.ObjectMapper();
        var root = mapper.readTree(responseJson);
        int sumOutcomes = root.get("confirmedCount").asInt()
                + root.get("rejectedCapacityCount").asInt()
                + root.get("rejectedDuplicateCount").asInt();
        assertThat(sumOutcomes).isEqualTo(200);

        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.countConsistent").value(true))
                .andExpect(jsonPath("$.duplicateGuestCount").value(0))
                .andExpect(jsonPath("$.bufferViolationsCount").value(0));

        // Omitted JSON body uses default simulation parameters (200, 5%, 10, resetBeforeRun=true)
        mockMvc.perform(post("/api/events/1/simulate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRequests").value(200))
                .andExpect(jsonPath("$.premiumRequests").value(10))
                .andExpect(jsonPath("$.standardRequests").value(190))
                .andExpect(jsonPath("$.otherErrorCount").value(0))
                .andExpect(jsonPath("$.eventDetail.countConsistent").value(true));
    }

    @Test
    void rejectsSimulationWhenDuplicatePairsExceedTotalRequests() throws Exception {
        mockMvc.perform(post("/api/events/1/simulate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "totalRequests": 10,
                                  "premiumRatioPercent": 5,
                                  "duplicatePairs": 6,
                                  "resetBeforeRun": true
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void concurrentDoubleCancelAllowsExactlyOneCancellation() throws Exception {
        Reservation target = reservationService.reserve(1L, "DoubleCancelTarget", ReservationTier.STANDARD);
        reservationService.reserve(1L, "RemainingGuest", ReservationTier.STANDARD);

        int threads = 30;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger cancelled = new AtomicInteger();
        AtomicInteger alreadyCancelled = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        Reservation result = reservationService.cancel(1L, target.id());
                        if (result.status() == ReservationStatus.CANCELLED && result.cancelledAt() != null) {
                            cancelled.incrementAndGet();
                        } else {
                            unexpected.incrementAndGet();
                        }
                    } catch (ReservationAlreadyCancelledException ex) {
                        alreadyCancelled.incrementAndGet();
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(cancelled.get()).isEqualTo(1);
        assertThat(alreadyCancelled.get()).isEqualTo(threads - 1);
        assertThat(unexpected.get()).isZero();

        EventService.EventDetailSnapshot detail = eventService.getEventDetail(1L);
        assertThat(detail.event().reservedCount()).isEqualTo(1);
        assertThat(detail.actualReservationCount()).isEqualTo(1);
        assertThat(detail.countConsistent()).isTrue();
        assertThat(detail.duplicateGuestCount()).isZero();
        assertThat(detail.bufferViolationsCount()).isZero();
    }

    @Test
    void preservesAllInvariantsUnderMixed200BurstWithConcurrentCancellationsAndRebookings() throws Exception {
        int prefilledCount = 40;
        List<Reservation> prefilled = new ArrayList<>(prefilledCount);
        for (int i = 0; i < prefilledCount; i++) {
            prefilled.add(reservationService.reserve(1L, "prefill-guest-" + i, ReservationTier.STANDARD));
        }

        int cancelTasks = 40;
        int doubleCancelTasks = 10;
        int rebookSameGuestTasks = 20;
        int newBurstTasks = 130; // Total = 200 concurrent tasks
        int totalTasks = cancelTasks + doubleCancelTasks + rebookSameGuestTasks + newBurstTasks;

        CountDownLatch ready = new CountDownLatch(totalTasks);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger unexpected = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(totalTasks);

            for (int i = 0; i < cancelTasks; i++) {
                long reservationId = prefilled.get(i).id();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.cancel(1L, reservationId);
                    } catch (ReservationAlreadyCancelledException ex) {
                        // Allowed when competing with doubleCancelTasks
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }

            for (int i = 0; i < doubleCancelTasks; i++) {
                long reservationId = prefilled.get(i).id();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.cancel(1L, reservationId);
                    } catch (ReservationAlreadyCancelledException ex) {
                        // Expected for second cancel
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }

            for (int i = 0; i < rebookSameGuestTasks; i++) {
                String guestName = "prefill-guest-" + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, guestName, ReservationTier.STANDARD);
                    } catch (DuplicateReservationException | CapacityExceededException ex) {
                        // Allowed depending on linearization with cancel or capacity
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }

            for (int i = 0; i < newBurstTasks; i++) {
                // Include duplicate names and ~15% PREMIUM requests to exercise buffer + deduplication.
                String guestName = (i < 20) ? "burst-dup-" + (i % 10) : "burst-guest-" + i;
                ReservationTier tier = (i % 7 == 0) ? ReservationTier.PREMIUM : ReservationTier.STANDARD;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        reservationService.reserve(1L, guestName, tier);
                    } catch (DuplicateReservationException | CapacityExceededException ex) {
                        // Expected business rejections
                    } catch (RuntimeException ex) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
            }

            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(unexpected.get()).isZero();

        EventService.EventDetailSnapshot detail = eventService.getEventDetail(1L);
        assertThat(detail.event().reservedCount()).isBetween(0, detail.event().maxAllowed());
        assertThat(detail.countConsistent()).isTrue();
        assertThat(detail.actualReservationCount()).isEqualTo(detail.event().reservedCount());
        assertThat(detail.duplicateGuestCount()).isZero();
        assertThat(detail.bufferViolationsCount()).isZero();
        assertThat(detail.standardConfirmedCount()).isLessThanOrEqualTo(detail.event().capacity());
        assertThat(detail.standardConfirmedCount() + detail.premiumConfirmedCount())
                .isEqualTo(detail.actualReservationCount());
    }
}
