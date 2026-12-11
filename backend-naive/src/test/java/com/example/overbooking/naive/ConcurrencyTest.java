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
    private static final int CAPACITY = 100;
    private static final int OVERBOOKING_LIMIT = 10;
    private static final int MAX_ALLOWED = CAPACITY + OVERBOOKING_LIMIT;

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
    void twoHundredConcurrentBurstCausesOverbookingDuplicatesAndBufferViolations() {
        SimulationResultResponse simulation = restClient.post()
                .uri("/api/events/1/simulate")
                .retrieve()
                .body(SimulationResultResponse.class);

        assertThat(simulation).isNotNull();
        EventDetailResponse detail = simulation.event();
        assertThat(detail).isNotNull();

        log.info(
                "Naive 200-burst violations: reservedCount={}, actualReservationCount={}, maxAllowed={}, overbooked={}, duplicateGuestCount={}, bufferViolationsCount={}, standardConfirmed={}, premiumConfirmed={}, durationMs={}",
                detail.reservedCount(),
                detail.actualReservationCount(),
                detail.maxAllowed(),
                detail.overbooked(),
                detail.duplicateGuestCount(),
                detail.bufferViolationsCount(),
                detail.standardConfirmedCount(),
                detail.premiumConfirmedCount(),
                simulation.totalDurationMs());

        assertThat(simulation.eventId()).isEqualTo(1L);
        assertThat(simulation.totalRequests()).isEqualTo(200);
        assertThat(simulation.premiumRequests()).isEqualTo(10);
        assertThat(simulation.standardRequests()).isEqualTo(190);
        assertThat(simulation.duplicatePairs()).isEqualTo(10);
        assertThat(simulation.maxOvertakesObserved()).isZero();
        assertThat(simulation.totalCasRetries()).isZero();
        assertThat(simulation.attempts()).hasSize(200);
        assertThat(simulation.premiumSummary().total()).isEqualTo(10);
        assertThat(simulation.standardSummary().total()).isEqualTo(190);

        assertThat(detail.capacity()).isEqualTo(CAPACITY);
        assertThat(detail.overbookingLimit()).isEqualTo(OVERBOOKING_LIMIT);
        assertThat(detail.maxAllowed()).isEqualTo(MAX_ALLOWED);
        assertThat(detail.reservedCount()).isGreaterThan(MAX_ALLOWED);
        assertThat(detail.actualReservationCount()).isGreaterThan(MAX_ALLOWED);
        assertThat(detail.overbooked()).isTrue();
        assertThat(detail.duplicateGuestCount()).isGreaterThan(0);
        assertThat(detail.bufferViolationsCount()).isGreaterThan(0);
    }

    @Test
    void concurrentDoubleSubmitAllowsDuplicateGuest() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>(2);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for start latch");
                    }
                    return restClient.post()
                            .uri("/api/events/1/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(new CreateReservationRequest("Alice", ApplicantTier.STANDARD))
                            .exchange((request, response) -> response.getStatusCode().value());
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<Integer> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(HttpStatus.CREATED.value());
            }
        }

        EventDetailResponse detail = restClient.get()
                .uri("/api/events/1")
                .retrieve()
                .body(EventDetailResponse.class);

        assertThat(detail).isNotNull();
        assertThat(detail.reservedCount()).isEqualTo(2);
        assertThat(detail.actualReservationCount()).isEqualTo(2);
        assertThat(detail.duplicateGuestCount()).isEqualTo(1);
        assertThat(detail.reservations())
                .extracting(ReservationResponse::guestName)
                .containsExactly("Alice", "Alice");
    }

    @Test
    void sequentialRequestsRespectTierLimitAndDuplicateCheck() {
        CreateReservationResponse first = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("Alice", null))
                .retrieve()
                .body(CreateReservationResponse.class);

        assertThat(first).isNotNull();
        assertThat(first.tier()).isEqualTo(ApplicantTier.STANDARD);
        assertThat(first.overtakenCount()).isZero();
        assertThat(first.casRetries()).isZero();
        assertThat(first.queueWaitMs()).isZero();

        int duplicateStatus = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest(" Alice ", ApplicantTier.STANDARD))
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(duplicateStatus).isEqualTo(HttpStatus.CONFLICT.value());

        for (int i = 2; i <= CAPACITY; i++) {
            int status = restClient.post()
                    .uri("/api/events/1/reservations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateReservationRequest("std-seq-" + i, ApplicantTier.STANDARD))
                    .exchange((request, response) -> response.getStatusCode().value());
            assertThat(status).isEqualTo(HttpStatus.CREATED.value());
        }

        int standardAtBufferStatus = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("std-seq-101", ApplicantTier.STANDARD))
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(standardAtBufferStatus).isEqualTo(HttpStatus.CONFLICT.value());

        for (int i = 1; i <= OVERBOOKING_LIMIT; i++) {
            int status = restClient.post()
                    .uri("/api/events/1/reservations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateReservationRequest("vip-seq-" + i, ApplicantTier.PREMIUM))
                    .exchange((request, response) -> response.getStatusCode().value());
            assertThat(status).isEqualTo(HttpStatus.CREATED.value());
        }

        int premiumOverflowStatus = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("vip-seq-11", ApplicantTier.PREMIUM))
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(premiumOverflowStatus).isEqualTo(HttpStatus.CONFLICT.value());

        EventDetailResponse detail = restClient.get()
                .uri("/api/events/1")
                .retrieve()
                .body(EventDetailResponse.class);

        assertThat(detail).isNotNull();
        assertThat(detail.reservedCount()).isEqualTo(MAX_ALLOWED);
        assertThat(detail.actualReservationCount()).isEqualTo(MAX_ALLOWED);
        assertThat(detail.standardConfirmedCount()).isEqualTo(CAPACITY);
        assertThat(detail.premiumConfirmedCount()).isEqualTo(OVERBOOKING_LIMIT);
        assertThat(detail.overbooked()).isFalse();
        assertThat(detail.countConsistent()).isTrue();
        assertThat(detail.duplicateGuestCount()).isZero();
        assertThat(detail.bufferViolationsCount()).isZero();
    }

    @Test
    void resetRestoresEventToInitialState() {
        CreateReservationResponse created = restClient.post()
                .uri("/api/events/1/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("alice", ApplicantTier.PREMIUM))
                .retrieve()
                .body(CreateReservationResponse.class);

        assertThat(created).isNotNull();
        assertThat(created.reservedCount()).isEqualTo(1);
        assertThat(created.tier()).isEqualTo(ApplicantTier.PREMIUM);

        EventDetailResponse afterReset = restClient.post()
                .uri("/api/events/1/reset")
                .retrieve()
                .body(EventDetailResponse.class);

        assertThat(afterReset).isNotNull();
        assertThat(afterReset.reservedCount()).isZero();
        assertThat(afterReset.actualReservationCount()).isZero();
        assertThat(afterReset.standardConfirmedCount()).isZero();
        assertThat(afterReset.premiumConfirmedCount()).isZero();
        assertThat(afterReset.duplicateGuestCount()).isZero();
        assertThat(afterReset.bufferViolationsCount()).isZero();
        assertThat(afterReset.version()).isZero();
        assertThat(afterReset.overbooked()).isFalse();
        assertThat(afterReset.countConsistent()).isTrue();
        assertThat(afterReset.reservations()).isEmpty();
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
        assertThat(response.getBody()[0].capacity()).isEqualTo(CAPACITY);
        assertThat(response.getBody()[0].overbookingLimit()).isEqualTo(OVERBOOKING_LIMIT);
        assertThat(response.getBody()[0].maxAllowed()).isEqualTo(MAX_ALLOWED);
    }
}
