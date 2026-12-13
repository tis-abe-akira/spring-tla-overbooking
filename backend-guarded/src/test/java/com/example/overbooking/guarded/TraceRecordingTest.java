package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.EventReservationService;
import com.example.overbooking.guarded.service.StepProbe;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Runs bursts of concurrent reservations against a small event and writes every StepProbe step to
 * build/traces/round-NN.jsonl. tools/tla2java/trace checks each file against spec/OverbookingSafe.tla with TLC.
 */
@SpringBootTest(properties = "lab.guarded.max-overtakes=1")
class TraceRecordingTest {

    private static final long EVENT_ID = 77L;
    private static final int ROUNDS = 30;
    private static final Path OUT = Path.of("build", "traces");

    private static final List<Map.Entry<String, ApplicantTier>> WORKLOAD = List.of(
            Map.entry("alice", ApplicantTier.STANDARD),
            Map.entry("alice", ApplicantTier.STANDARD),
            Map.entry("bob", ApplicantTier.STANDARD),
            Map.entry("carol", ApplicantTier.STANDARD),
            Map.entry("dave", ApplicantTier.STANDARD),
            Map.entry("vip1", ApplicantTier.PREMIUM),
            Map.entry("vip2", ApplicantTier.PREMIUM),
            Map.entry("vip3", ApplicantTier.PREMIUM));

    static final class Recorder implements StepProbe {
        private final AtomicLong seq = new AtomicLong();
        private final List<String> lines = new ArrayList<>();

        @Override
        public synchronized void record(String step, Map<String, Object> fields) {
            Map<String, Object> line = new TreeMap<>(fields);
            line.put("seq", seq.incrementAndGet());
            line.put("thread", Thread.currentThread().threadId());
            line.put("step", step);
            lines.add(line.entrySet().stream()
                    .map(e -> "\"" + e.getKey() + "\":" + json(e.getValue()))
                    .collect(Collectors.joining(",", "{", "}")));
        }

        synchronized List<String> drain() {
            List<String> copy = List.copyOf(lines);
            lines.clear();
            return copy;
        }

        private static String json(Object value) {
            return value instanceof String s ? "\"" + s + "\"" : String.valueOf(value);
        }
    }

    @TestConfiguration
    static class ProbeConfig {
        @Bean
        Recorder stepProbe() {
            return new Recorder();
        }
    }

    @Autowired
    private EventReservationService service;

    @Autowired
    private Recorder recorder;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void recordsConcurrentBurstsAsStepTraces() throws Exception {
        jdbc.sql("""
                        MERGE INTO events (id, name, capacity, overbooking_limit, reserved_count, version)
                        KEY (id) VALUES (:id, 'Trace validation', 2, 1, 0, 0)
                        """).param("id", EVENT_ID).update();
        Files.createDirectories(OUT);

        for (int round = 1; round <= ROUNDS; round++) {
            jdbc.sql("DELETE FROM reservations WHERE event_id = :id")
                    .param("id", EVENT_ID)
                    .update();
            jdbc.sql("UPDATE events SET reserved_count = 0, version = 0 WHERE id = :id")
                    .param("id", EVENT_ID)
                    .update();
            recorder.drain();

            runBurst();
            runLateRequests();

            List<String> lines = recorder.drain();
            assertThat(lines).isNotEmpty();
            write(round, lines);
        }
    }

    private void runBurst() throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (Map.Entry<String, ApplicantTier> request : WORKLOAD) {
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    start.await();
                    service.reserve(EVENT_ID, request.getKey(), request.getValue());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException ignored) {
                    // FULL and DUPLICATE are expected outcomes of the burst
                }
            }));
        }
        start.countDown();
        for (Thread t : threads) {
            t.join();
        }
    }

    /**
     * After the burst the event is at its overall limit, so both tiers take the early rejection path (PreCheck) and
     * never join the queue. Each request runs on its own thread so the trace sees it as a separate worker.
     */
    private void runLateRequests() throws InterruptedException {
        for (Map.Entry<String, ApplicantTier> request :
                List.of(Map.entry("late-std", ApplicantTier.STANDARD), Map.entry("late-vip", ApplicantTier.PREMIUM))) {
            Thread late = Thread.ofVirtual().start(() -> {
                try {
                    service.reserve(EVENT_ID, request.getKey(), request.getValue());
                } catch (RuntimeException ignored) {
                    // FULL is the expected outcome
                }
            });
            late.join();
        }
    }

    private static void write(int round, List<String> lines) throws IOException {
        Files.write(OUT.resolve("round-%02d.jsonl".formatted(round)), lines);
    }
}
