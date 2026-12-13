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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The early capacity check (OverbookingSafe's PreCheck step): a request whose tier limit is already reached gets 409
 * without joining the admission queue, and a request that passes it still queues and is checked again at commit.
 *
 * <p>Each test holds every commit slot of the event's lane first, so a request that joined the queue would block.
 * Returning within the timeout therefore proves the request never waited.
 */
@SpringBootTest
class EarlyCapacityRejectionTest {

    private static final long EVENT_ID = 88L;
    private static final int CAPACITY = 2;
    private static final int OVERBOOKING_LIMIT = 1;
    private static final Duration NO_WAIT = Duration.ofSeconds(5);

    @Autowired
    private EventReservationService service;

    @Autowired
    private PriorityAdmissionQueue admissionQueue;

    @Autowired
    private JdbcClient jdbc;

    @Value("${lab.guarded.max-concurrent-commits}")
    private int maxConcurrentCommits;

    private int heldSlots;

    @BeforeEach
    void setUp() {
        jdbc.sql("""
                        MERGE INTO events (id, name, capacity, overbooking_limit, reserved_count, version)
                        KEY (id) VALUES (:id, 'Early capacity check', :capacity, :limit, 0, 0)
                        """)
                .param("id", EVENT_ID)
                .param("capacity", CAPACITY)
                .param("limit", OVERBOOKING_LIMIT)
                .update();
        jdbc.sql("DELETE FROM reservations WHERE event_id = :id")
                .param("id", EVENT_ID)
                .update();
        heldSlots = 0;
    }

    @AfterEach
    void releaseHeldSlots() {
        releaseAllSlots();
    }

    @Test
    void standardAtBaseCapacityIsRejectedWithoutJoiningTheQueue() throws Exception {
        setReservedCount(CAPACITY);
        holdAllSlots();

        assertTimeoutPreemptively(
                NO_WAIT,
                () -> assertThatThrownBy(() -> service.reserve(EVENT_ID, "late-std", ApplicantTier.STANDARD))
                        .isInstanceOf(EventCapacityExceededException.class));
        assertThat(admissionQueue.waitingCount(EVENT_ID)).isZero();
        assertThat(admissionQueue.activeCommits(EVENT_ID)).isEqualTo(maxConcurrentCommits);
    }

    @Test
    void premiumAtMaxAllowedIsRejectedWithoutJoiningTheQueue() throws Exception {
        setReservedCount(CAPACITY + OVERBOOKING_LIMIT);
        holdAllSlots();

        assertTimeoutPreemptively(
                NO_WAIT,
                () -> assertThatThrownBy(() -> service.reserve(EVENT_ID, "late-vip", ApplicantTier.PREMIUM))
                        .isInstanceOf(EventCapacityExceededException.class));
        assertThat(admissionQueue.waitingCount(EVENT_ID)).isZero();
    }

    @Test
    void premiumAtBaseCapacityStillQueuesAndIsConfirmed() throws Exception {
        setReservedCount(CAPACITY);
        holdAllSlots();

        AtomicReference<Object> result = new AtomicReference<>();
        Thread waiter = Thread.ofVirtual().start(() -> {
            try {
                result.set(service.reserve(EVENT_ID, "buffer-vip", ApplicantTier.PREMIUM));
            } catch (RuntimeException ex) {
                result.set(ex);
            }
        });
        awaitWaiting(1);
        assertThat(result.get()).isNull();

        releaseAllSlots();
        waiter.join(NO_WAIT);

        assertThat(result.get()).isInstanceOf(ReservationConfirmation.class);
        assertThat(((ReservationConfirmation) result.get()).reservedCount()).isEqualTo(CAPACITY + 1);
    }

    @Test
    void requestThatPassedTheEarlyCheckIsStillRejectedAtCommitIfTheEventFilledWhileItWaited() throws Exception {
        setReservedCount(CAPACITY - 1);
        holdAllSlots();

        AtomicReference<Object> result = new AtomicReference<>();
        Thread waiter = Thread.ofVirtual().start(() -> {
            try {
                result.set(service.reserve(EVENT_ID, "queued-std", ApplicantTier.STANDARD));
            } catch (RuntimeException ex) {
                result.set(ex);
            }
        });
        awaitWaiting(1);

        setReservedCount(CAPACITY);
        releaseAllSlots();
        waiter.join(NO_WAIT);

        assertThat(result.get()).isInstanceOf(EventCapacityExceededException.class);
        assertThat(countReservations()).isZero();
    }

    private void setReservedCount(int reservedCount) {
        jdbc.sql("UPDATE events SET reserved_count = :count, version = version + 1 WHERE id = :id")
                .param("count", reservedCount)
                .param("id", EVENT_ID)
                .update();
    }

    private void holdAllSlots() throws InterruptedException {
        for (int i = 0; i < maxConcurrentCommits; i++) {
            admissionQueue.acquire(EVENT_ID, ApplicantTier.PREMIUM);
            heldSlots++;
        }
    }

    private void releaseAllSlots() {
        while (heldSlots > 0) {
            admissionQueue.release(EVENT_ID);
            heldSlots--;
        }
    }

    private void awaitWaiting(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + NO_WAIT.toNanos();
        while (admissionQueue.waitingCount(EVENT_ID) < expected) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("request did not join the admission queue");
            }
            Thread.sleep(10);
        }
    }

    private long countReservations() {
        return jdbc.sql("SELECT COUNT(*) FROM reservations WHERE event_id = :id")
                .param("id", EVENT_ID)
                .query(Long.class)
                .single();
    }
}
