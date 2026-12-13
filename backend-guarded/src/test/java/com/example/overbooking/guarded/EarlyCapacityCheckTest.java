package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.service.EventReservationService;
import com.example.overbooking.guarded.service.PriorityAdmissionQueue;
import com.example.overbooking.guarded.service.ReservationConfirmation;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The early capacity rule of spec/README.md (OverbookingSafe's PreCheck step). The lane allows one commit at a time,
 * and each test holds that slot itself: a request that joins the wait queue then blocks, so a request that returns
 * at once was rejected before queueing.
 */
@SpringBootTest(properties = "lab.guarded.max-concurrent-commits=1")
class EarlyCapacityCheckTest {

    private static final long EVENT_ID = 91L;
    private static final int CAPACITY = 2;
    private static final int OVERBOOKING_LIMIT = 1;
    private static final Duration NO_WAIT = Duration.ofSeconds(5);

    @Autowired
    private EventReservationService service;

    @Autowired
    private PriorityAdmissionQueue admissionQueue;

    @Autowired
    private JdbcClient jdbc;

    private boolean holdingSlot;

    @AfterEach
    void releaseHeldSlot() {
        if (holdingSlot) {
            admissionQueue.release(EVENT_ID);
            holdingSlot = false;
        }
    }

    @Test
    void standardIsRejectedBeforeQueueingOnceBaseCapacityIsReached() throws Exception {
        givenReservedCount(CAPACITY);
        holdOnlyCommitSlot();

        assertTimeoutPreemptively(
                NO_WAIT,
                () -> assertThatThrownBy(() -> service.reserve(EVENT_ID, "std-late", ApplicantTier.STANDARD))
                        .isInstanceOf(EventCapacityExceededException.class));
        assertThat(admissionQueue.waitingCount(EVENT_ID)).isZero();
    }

    @Test
    void premiumAtBaseCapacityStillJoinsTheQueue() throws Exception {
        givenReservedCount(CAPACITY);
        holdOnlyCommitSlot();

        CompletableFuture<ReservationConfirmation> premium = reserveInBackground("vip-late", ApplicantTier.PREMIUM);
        awaitWaiting(1);
        assertThat(premium).isNotDone();

        releaseHeldSlot();
        ReservationConfirmation confirmation = premium.get(10, TimeUnit.SECONDS);
        assertThat(confirmation.reservedCount()).isEqualTo(CAPACITY + 1);
    }

    @Test
    void everyTierIsRejectedBeforeQueueingAtMaxAllowed() throws Exception {
        givenReservedCount(CAPACITY + OVERBOOKING_LIMIT);
        holdOnlyCommitSlot();

        assertTimeoutPreemptively(NO_WAIT, () -> {
            assertThatThrownBy(() -> service.reserve(EVENT_ID, "vip-late", ApplicantTier.PREMIUM))
                    .isInstanceOf(EventCapacityExceededException.class);
            assertThatThrownBy(() -> service.reserve(EVENT_ID, "std-late", ApplicantTier.STANDARD))
                    .isInstanceOf(EventCapacityExceededException.class);
        });
        assertThat(admissionQueue.waitingCount(EVENT_ID)).isZero();
    }

    @Test
    void commitTimeCheckRejectsWhenTheEventFillsWhileTheRequestWaits() throws Exception {
        givenReservedCount(CAPACITY - 1);
        holdOnlyCommitSlot();

        CompletableFuture<ReservationConfirmation> standard =
                reserveInBackground("std-waiting", ApplicantTier.STANDARD);
        awaitWaiting(1);
        givenReservedCount(CAPACITY);
        releaseHeldSlot();

        assertThatThrownBy(() -> standard.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(EventCapacityExceededException.class);
        assertThat(currentReservedCount()).isEqualTo(CAPACITY);
    }

    @Test
    void earlyCheckReportsCapacityBeforeDuplicateOnAFullEvent() {
        givenReservedCount(0);
        service.reserve(EVENT_ID, "alice", ApplicantTier.STANDARD);
        service.reserve(EVENT_ID, "bob", ApplicantTier.STANDARD);

        assertThatThrownBy(() -> service.reserve(EVENT_ID, "alice", ApplicantTier.STANDARD))
                .isInstanceOf(EventCapacityExceededException.class);
    }

    private void givenReservedCount(int reservedCount) {
        jdbc.sql("""
                        MERGE INTO events (id, name, capacity, overbooking_limit, reserved_count, version)
                        KEY (id) VALUES (:id, 'Early capacity check', :capacity, :limit, :count, :count)
                        """)
                .param("id", EVENT_ID)
                .param("capacity", CAPACITY)
                .param("limit", OVERBOOKING_LIMIT)
                .param("count", reservedCount)
                .update();
        jdbc.sql("DELETE FROM reservations WHERE event_id = :id")
                .param("id", EVENT_ID)
                .update();
    }

    private int currentReservedCount() {
        return jdbc.sql("SELECT reserved_count FROM events WHERE id = :id")
                .param("id", EVENT_ID)
                .query(Integer.class)
                .single();
    }

    private void holdOnlyCommitSlot() throws InterruptedException {
        admissionQueue.acquire(EVENT_ID, ApplicantTier.PREMIUM);
        holdingSlot = true;
    }

    private CompletableFuture<ReservationConfirmation> reserveInBackground(String guestName, ApplicantTier tier) {
        CompletableFuture<ReservationConfirmation> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                result.complete(service.reserve(EVENT_ID, guestName, tier));
            } catch (RuntimeException ex) {
                result.completeExceptionally(ex);
            }
        });
        return result;
    }

    private void awaitWaiting(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + NO_WAIT.toNanos();
        while (admissionQueue.waitingCount(EVENT_ID) != expected) {
            assertThat(System.nanoTime())
                    .as("queue never reached %d waiters", expected)
                    .isLessThan(deadline);
            Thread.sleep(5);
        }
    }
}
