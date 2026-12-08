package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.controller.CreateReservationRequest;
import com.example.overbooking.guarded.controller.EventDetailResponse;
import com.example.overbooking.guarded.controller.EventSummaryResponse;
import com.example.overbooking.guarded.controller.ReservationResponse;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrencyTest {

    @LocalServerPort
    private int port;

    private RestClient restClient;

    record ReservationCallResult(
            int status, MediaType contentType, ReservationResponse reservation, ProblemDetail problem) {

        String errorCode() {
            if (problem == null || problem.getProperties() == null) {
                return null;
            }
            Object value = problem.getProperties().get("errorCode");
            return value == null ? null : value.toString();
        }
    }

    @BeforeEach
    void setUp() {
        restClient = RestClient.builder().baseUrl("http://localhost:" + port).build();
        resetEvent(1L);
    }

    @Test
    void tenConcurrentRequestsNeverExceedMaxAllowedAndRejectWithProblemDetail409() throws Exception {
        int clientCount = 10;
        CountDownLatch ready = new CountDownLatch(clientCount);
        CountDownLatch start = new CountDownLatch(1);

        List<ReservationCallResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(clientCount)) {
            List<Future<ReservationCallResult>> futures = new ArrayList<>();
            for (int i = 0; i < clientCount; i++) {
                String guestName = "BurstGuest-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return postReservation(1L, guestName);
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<ReservationCallResult> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
        }

        long confirmedCount = results.stream().filter(r -> r.status() == 201).count();
        List<ReservationCallResult> conflicts =
                results.stream().filter(r -> r.status() == 409).toList();
        long otherStatusCount = results.stream()
                .filter(r -> r.status() != 201 && r.status() != 409)
                .count();

        assertThat(confirmedCount).isBetween(1L, 6L);
        assertThat(conflicts).hasSize((int) (clientCount - confirmedCount));
        assertThat(otherStatusCount).isZero();

        for (ReservationCallResult conflict : conflicts) {
            assertThat(conflict.contentType()).isNotNull();
            assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(conflict.contentType()))
                    .isTrue();
            assertThat(conflict.problem()).isNotNull();
            assertThat(conflict.problem().getStatus()).isEqualTo(409);
            assertThat(conflict.problem().getType()).isNotNull();
            assertThat(conflict.problem().getTitle()).isNotBlank();
            assertThat(conflict.problem().getDetail()).isNotBlank();
            assertThat(conflict.errorCode()).isIn("OPTIMISTIC_LOCK_CONFLICT", "EVENT_CAPACITY_EXCEEDED");
        }

        EventDetailResponse detail = getEventDetail(1L);
        assertThat(detail.reservedCount()).isEqualTo((int) confirmedCount);
        assertThat(detail.reservedCount()).isLessThanOrEqualTo(6);
        assertThat(detail.actualReservationCount()).isEqualTo(detail.reservedCount());
        assertThat(detail.overbooked()).isFalse();
        assertThat(detail.countConsistent()).isTrue();
    }

    @Test
    void tenConcurrentClientsWithRetryOnLockConflictFillExactlySixAndRejectFour() throws Exception {
        int clientCount = 10;
        int maxRetries = 15;
        CountDownLatch ready = new CountDownLatch(clientCount);
        CountDownLatch start = new CountDownLatch(1);

        List<ReservationCallResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(clientCount)) {
            List<Future<ReservationCallResult>> futures = new ArrayList<>();
            for (int i = 0; i < clientCount; i++) {
                String guestName = "RetryGuest-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    ReservationCallResult last = null;
                    for (int attempt = 0; attempt <= maxRetries; attempt++) {
                        last = postReservation(1L, guestName);
                        if (last.status() == 201) {
                            return last;
                        }
                        if (last.status() == 409 && "OPTIMISTIC_LOCK_CONFLICT".equals(last.errorCode())) {
                            continue;
                        }
                        return last;
                    }
                    return last;
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<ReservationCallResult> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
        }

        long confirmedCount = results.stream().filter(r -> r.status() == 201).count();
        long capacityExceeded409Count = results.stream()
                .filter(r -> r.status() == 409 && "EVENT_CAPACITY_EXCEEDED".equals(r.errorCode()))
                .count();

        assertThat(confirmedCount).isEqualTo(6L);
        assertThat(capacityExceeded409Count).isEqualTo(4L);

        EventDetailResponse detail = getEventDetail(1L);
        assertThat(detail.reservedCount()).isEqualTo(6);
        assertThat(detail.actualReservationCount()).isEqualTo(6);
        assertThat(detail.version()).isEqualTo(6L);
        assertThat(detail.overbooked()).isFalse();
        assertThat(detail.countConsistent()).isTrue();
    }

    @Test
    void validationErrorAndNotFoundReturnRfc9457ProblemDetail() {
        EventSummaryResponse[] events =
                restClient.get().uri("/api/events").retrieve().body(EventSummaryResponse[].class);
        assertThat(events).isNotNull().hasSize(1);
        assertThat(events[0].id()).isEqualTo(1L);
        assertThat(events[0].maxAllowed()).isEqualTo(6);

        ReservationCallResult invalidResult = postReservation(1L, "   ");
        assertThat(invalidResult.status()).isEqualTo(400);
        assertThat(invalidResult.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(invalidResult.contentType()))
                .isTrue();
        assertThat(invalidResult.problem()).isNotNull();
        assertThat(invalidResult.problem().getStatus()).isEqualTo(400);
        assertThat(invalidResult.problem().getType()).isEqualTo(URI.create("urn:overbooking:validation-error"));
        assertThat(invalidResult.errorCode()).isEqualTo("VALIDATION_ERROR");

        ReservationCallResult missingEventReservation = postReservation(9999L, "GhostGuest");
        assertThat(missingEventReservation.status()).isEqualTo(404);
        assertThat(missingEventReservation.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(missingEventReservation.contentType()))
                .isTrue();
        assertThat(missingEventReservation.problem()).isNotNull();
        assertThat(missingEventReservation.problem().getStatus()).isEqualTo(404);
        assertThat(missingEventReservation.problem().getType())
                .isEqualTo(URI.create("urn:overbooking:event-not-found"));
        assertThat(missingEventReservation.errorCode()).isEqualTo("EVENT_NOT_FOUND");

        ProblemDetail missingEventDetail = restClient
                .get()
                .uri("/api/events/{eventId}", 9999L)
                .exchange((req, res) -> {
                    assertThat(res.getStatusCode().value()).isEqualTo(404);
                    assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(
                                    res.getHeaders().getContentType()))
                            .isTrue();
                    return res.bodyTo(ProblemDetail.class);
                });
        assertThat(missingEventDetail).isNotNull();
        assertThat(missingEventDetail.getStatus()).isEqualTo(404);
        assertThat(missingEventDetail.getType()).isEqualTo(URI.create("urn:overbooking:event-not-found"));
        Map<String, Object> properties = missingEventDetail.getProperties();
        assertThat(properties).isNotNull();
        assertThat(properties.get("errorCode")).isEqualTo("EVENT_NOT_FOUND");
    }

    private ReservationCallResult postReservation(long eventId, String guestName) {
        return restClient
                .post()
                .uri("/api/events/{eventId}/reservations", eventId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest(guestName))
                .exchange((req, res) -> {
                    int status = res.getStatusCode().value();
                    MediaType contentType = res.getHeaders().getContentType();
                    if (status == 201) {
                        return new ReservationCallResult(
                                status, contentType, res.bodyTo(ReservationResponse.class), null);
                    }
                    return new ReservationCallResult(status, contentType, null, res.bodyTo(ProblemDetail.class));
                });
    }

    private EventDetailResponse getEventDetail(long eventId) {
        EventDetailResponse response = restClient
                .get()
                .uri("/api/events/{eventId}", eventId)
                .retrieve()
                .body(EventDetailResponse.class);
        assertThat(response).isNotNull();
        return response;
    }

    private void resetEvent(long eventId) {
        EventDetailResponse response = restClient
                .post()
                .uri("/api/events/{eventId}/reset", eventId)
                .retrieve()
                .body(EventDetailResponse.class);
        assertThat(response).isNotNull();
        assertThat(response.reservedCount()).isZero();
    }
}
