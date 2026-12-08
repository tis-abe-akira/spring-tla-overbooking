package com.example.overbooking.naive;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrencyTest {

    private static final Logger log = LoggerFactory.getLogger(ConcurrencyTest.class);
    private static final int CONCURRENT_REQUESTS = 10;
    private static final int MAX_ALLOWED = 6;

    @LocalServerPort
    private int port;

    private RestClient restClient;

    @BeforeEach
    void setUp() {
        restClient = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .build();
        EventDetailResponse reset = restClient.post()
                .uri("/api/events/1/reset")
                .retrieve()
                .body(EventDetailResponse.class);
        assertThat(reset).isNotNull();
        assertThat(reset.reservedCount()).isZero();
    }

    @Test
    void concurrentReservationsCauseOverbooking() throws Exception {
        CountDownLatch ready = new CountDownLatch(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>(CONCURRENT_REQUESTS);

        try (ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)) {
            for (int i = 1; i <= CONCURRENT_REQUESTS; i++) {
                String guestName = "guest-" + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for start latch");
                    }
                    return restClient.post()
                            .uri("/api/events/1/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(new CreateReservationRequest(guestName))
                            .exchange((request, response) -> response.getStatusCode().value());
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int succeeded = 0;
            int rejected = 0;
            for (Future<Integer> future : futures) {
                int status = future.get(10, TimeUnit.SECONDS);
                if (status == HttpStatus.CREATED.value()) {
                    succeeded++;
                } else if (status == HttpStatus.CONFLICT.value()) {
                    rejected++;
                }
            }

            EventDetailResponse detail = restClient.get()
                    .uri("/api/events/1")
                    .retrieve()
                    .body(EventDetailResponse.class);

            assertThat(detail).isNotNull();
            log.info(
                    "Naive concurrency summary: confirmed={}, rejected={}, reservedCount={}, actualReservationCount={}, maxAllowed={}, overbooked={}",
                    succeeded,
                    rejected,
                    detail.reservedCount(),
                    detail.actualReservationCount(),
                    detail.maxAllowed(),
                    detail.overbooked());

            assertThat(succeeded).isGreaterThan(MAX_ALLOWED);
            assertThat(detail.maxAllowed()).isEqualTo(MAX_ALLOWED);
            assertThat(detail.reservedCount()).isGreaterThan(MAX_ALLOWED);
            assertThat(detail.actualReservationCount()).isGreaterThan(MAX_ALLOWED);
            assertThat(detail.overbooked()).isTrue();
        }
    }

    @Test
    void resetRestoresEventToInitialState() {
        CreateReservationResponse created = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("alice"))
                .retrieve()
                .body(CreateReservationResponse.class);

        assertThat(created).isNotNull();
        assertThat(created.reservedCount()).isEqualTo(1);

        EventDetailResponse afterReset = restClient.post()
                .uri("/api/events/1/reset")
                .retrieve()
                .body(EventDetailResponse.class);

        assertThat(afterReset).isNotNull();
        assertThat(afterReset.reservedCount()).isZero();
        assertThat(afterReset.actualReservationCount()).isZero();
        assertThat(afterReset.version()).isZero();
        assertThat(afterReset.overbooked()).isFalse();
        assertThat(afterReset.countConsistent()).isTrue();
        assertThat(afterReset.reservations()).isEmpty();
    }

    @Test
    void sequentialRequestsRejectOnceMaxAllowedIsReached() {
        for (int i = 1; i <= MAX_ALLOWED; i++) {
            int status = restClient.post()
                    .uri("/api/events/1/reservations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateReservationRequest("seq-guest-" + i))
                    .exchange((request, response) -> response.getStatusCode().value());
            assertThat(status).isEqualTo(HttpStatus.CREATED.value());
        }

        int overflowStatus = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("seq-guest-7"))
                .exchange((request, response) -> response.getStatusCode().value());

        assertThat(overflowStatus).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    void missingEventReturnsNotFound() {
        int status = restClient.get()
                .uri("/api/events/999")
                .exchange((request, response) -> response.getStatusCode().value());

        assertThat(status).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    void listEventsReturnsSeededEventWithCorsHeader() {
        var response = restClient.get()
                .uri("/api/events")
                .header("Origin", "http://localhost:5173")
                .retrieve()
                .toEntity(EventDetailResponse[].class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://localhost:5173");
        assertThat(response.getBody()).hasSize(1);
        assertThat(response.getBody()[0].name()).isEqualTo("Overbooking Policy Workshop");
        assertThat(response.getBody()[0].maxAllowed()).isEqualTo(MAX_ALLOWED);
    }
}
