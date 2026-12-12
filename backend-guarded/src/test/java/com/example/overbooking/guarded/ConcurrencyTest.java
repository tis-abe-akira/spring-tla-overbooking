package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.controller.CreateReservationRequest;
import com.example.overbooking.guarded.controller.EventDetailResponse;
import com.example.overbooking.guarded.controller.EventSummaryResponse;
import com.example.overbooking.guarded.controller.ReservationResponse;
import com.example.overbooking.guarded.controller.SimulationRequest;
import com.example.overbooking.guarded.controller.SimulationResultResponse;
import com.example.overbooking.guarded.domain.ApplicantTier;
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
import org.springframework.http.HttpHeaders;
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

        String messageKey() {
            if (problem == null || problem.getProperties() == null) {
                return null;
            }
            Object value = problem.getProperties().get("messageKey");
            return value == null ? null : value.toString();
        }
    }

    @BeforeEach
    void setUp() {
        restClient = RestClient.builder().baseUrl("http://localhost:" + port).build();
        resetEvent(1L);
    }

    @Test
    void twoHundredConcurrentBurstEnforcesAllInvariantsAndBoundedOvertakes() {
        SimulationResultResponse sim = restClient
                .post()
                .uri("/api/events/{eventId}/simulate", 1L)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SimulationRequest(200, 5, 10, true))
                .retrieve()
                .body(SimulationResultResponse.class);

        assertThat(sim).isNotNull();
        assertThat(sim.totalRequests()).isEqualTo(200);
        assertThat(sim.premiumRequests()).isEqualTo(10);
        assertThat(sim.standardRequests()).isEqualTo(190);
        assertThat(sim.attempts()).hasSize(200);
        assertThat(sim.attempts().stream().filter(a -> a.httpStatus() >= 500).count())
                .isZero();
        assertThat(sim.premiumSummary().confirmed()).isGreaterThan(0);
        assertThat(sim.standardSummary().duplicateRejected()).isGreaterThan(0);
        assertThat(sim.maxOvertakesObserved()).isLessThanOrEqualTo(3);

        EventDetailResponse detail = sim.event();
        assertThat(detail.reservedCount()).isBetween(100, 110);
        assertThat(detail.overbooked()).isFalse();
        assertThat(detail.countConsistent()).isTrue();
        assertThat(detail.actualReservationCount()).isEqualTo(detail.reservedCount());
        assertThat(detail.duplicateGuestCount()).isZero();
        assertThat(detail.bufferViolationsCount()).isZero();
        assertThat(detail.standardConfirmedCount()).isLessThanOrEqualTo(100);
        assertThat(detail.standardConfirmedCount() + detail.premiumConfirmedCount())
                .isEqualTo(detail.reservedCount());
    }

    @Test
    void concurrentDoubleSubmitRejectsDuplicateWithRfc9457ProblemDetail() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<ReservationCallResult> results = new ArrayList<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ReservationCallResult>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String guestName = i == 0 ? "Alice" : "  Alice  ";
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return postReservation(1L, guestName, ApplicantTier.STANDARD);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<ReservationCallResult> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
        }

        List<ReservationCallResult> created =
                results.stream().filter(r -> r.status() == 201).toList();
        List<ReservationCallResult> conflicts =
                results.stream().filter(r -> r.status() == 409).toList();

        assertThat(created).hasSize(1);
        assertThat(conflicts).hasSize(1);

        ReservationCallResult duplicate = conflicts.getFirst();
        assertThat(duplicate.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(duplicate.contentType()))
                .isTrue();
        assertThat(duplicate.problem()).isNotNull();
        assertThat(duplicate.problem().getStatus()).isEqualTo(409);
        assertThat(duplicate.problem().getType()).isEqualTo(URI.create("urn:overbooking:duplicate-reservation"));
        assertThat(duplicate.errorCode()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(duplicate.messageKey()).isEqualTo("error.overbooking.duplicate_reservation");

        EventDetailResponse detail = getEventDetail(1L);
        assertThat(detail.reservedCount()).isEqualTo(1);
        assertThat(detail.duplicateGuestCount()).isZero();
    }

    @Test
    void standardRejectedAtBaseCapacityWhilePremiumUsesOverbookingBuffer() {
        for (int i = 1; i <= 100; i++) {
            ReservationCallResult result = postReservation(1L, "StdGuest-" + i, ApplicantTier.STANDARD);
            assertThat(result.status()).isEqualTo(201);
        }

        ReservationCallResult rejectedStandard = postReservation(1L, "StdGuest-101", ApplicantTier.STANDARD);
        assertThat(rejectedStandard.status()).isEqualTo(409);
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(rejectedStandard.contentType()))
                .isTrue();
        assertThat(rejectedStandard.errorCode()).isEqualTo("EVENT_CAPACITY_EXCEEDED");
        assertThat(rejectedStandard.messageKey()).isEqualTo("error.overbooking.capacity_exceeded");

        for (int i = 1; i <= 10; i++) {
            ReservationCallResult premiumResult = postReservation(1L, "VipGuest-" + i, ApplicantTier.PREMIUM);
            assertThat(premiumResult.status()).isEqualTo(201);
            assertThat(premiumResult.reservation()).isNotNull();
            assertThat(premiumResult.reservation().tier()).isEqualTo(ApplicantTier.PREMIUM);
        }

        ReservationCallResult rejectedPremium = postReservation(1L, "VipGuest-11", ApplicantTier.PREMIUM);
        assertThat(rejectedPremium.status()).isEqualTo(409);
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(rejectedPremium.contentType()))
                .isTrue();
        assertThat(rejectedPremium.errorCode()).isEqualTo("EVENT_CAPACITY_EXCEEDED");
        assertThat(rejectedPremium.messageKey()).isEqualTo("error.overbooking.capacity_exceeded");

        EventDetailResponse detail = getEventDetail(1L);
        assertThat(detail.reservedCount()).isEqualTo(110);
        assertThat(detail.standardConfirmedCount()).isEqualTo(100);
        assertThat(detail.premiumConfirmedCount()).isEqualTo(10);
        assertThat(detail.bufferViolationsCount()).isZero();
        assertThat(detail.overbooked()).isFalse();
        assertThat(detail.countConsistent()).isTrue();
    }

    @Test
    void validationErrorAndNotFoundReturnRfc9457ProblemDetail() {
        EventSummaryResponse[] events =
                restClient.get().uri("/api/events").retrieve().body(EventSummaryResponse[].class);
        assertThat(events).isNotNull().hasSize(1);
        assertThat(events[0].id()).isEqualTo(1L);
        assertThat(events[0].capacity()).isEqualTo(100);
        assertThat(events[0].overbookingLimit()).isEqualTo(10);
        assertThat(events[0].maxAllowed()).isEqualTo(110);

        ReservationCallResult invalidResult = postReservation(1L, "   ", ApplicantTier.STANDARD);
        assertThat(invalidResult.status()).isEqualTo(400);
        assertThat(invalidResult.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(invalidResult.contentType()))
                .isTrue();
        assertThat(invalidResult.problem()).isNotNull();
        assertThat(invalidResult.problem().getStatus()).isEqualTo(400);
        assertThat(invalidResult.problem().getType()).isEqualTo(URI.create("urn:overbooking:validation-error"));
        assertThat(invalidResult.errorCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(invalidResult.messageKey()).isEqualTo("error.overbooking.validation_error");

        ReservationCallResult missingEventReservation = postReservation(9999L, "GhostGuest", ApplicantTier.STANDARD);
        assertThat(missingEventReservation.status()).isEqualTo(404);
        assertThat(missingEventReservation.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(missingEventReservation.contentType()))
                .isTrue();
        assertThat(missingEventReservation.problem()).isNotNull();
        assertThat(missingEventReservation.problem().getStatus()).isEqualTo(404);
        assertThat(missingEventReservation.problem().getType())
                .isEqualTo(URI.create("urn:overbooking:event-not-found"));
        assertThat(missingEventReservation.errorCode()).isEqualTo("EVENT_NOT_FOUND");
        assertThat(missingEventReservation.messageKey()).isEqualTo("error.overbooking.event_not_found");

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
        assertThat(properties.get("messageKey")).isEqualTo("error.overbooking.event_not_found");
    }

    @Test
    void fullWidthSpacesAndWidthVariantsCountAsTheSameGuest() {
        ReservationCallResult ideographicBlank = postReservation(1L, "\u3000\u3000", ApplicantTier.STANDARD);
        assertThat(ideographicBlank.status()).isEqualTo(400);
        assertThat(ideographicBlank.errorCode()).isEqualTo("VALIDATION_ERROR");

        ReservationCallResult first = postReservation(1L, "\u3000山田太郎\u3000", ApplicantTier.STANDARD);
        assertThat(first.status()).isEqualTo(201);
        assertThat(first.reservation().guestName()).isEqualTo("山田太郎");

        ReservationCallResult repeat = postReservation(1L, "山田太郎", ApplicantTier.STANDARD);
        assertThat(repeat.status()).isEqualTo(409);
        assertThat(repeat.errorCode()).isEqualTo("DUPLICATE_RESERVATION");

        ReservationCallResult latin = postReservation(1L, "Alice", ApplicantTier.STANDARD);
        assertThat(latin.status()).isEqualTo(201);
        ReservationCallResult fullWidthLatin =
                postReservation(1L, "\uFF21\uFF4C\uFF49\uFF43\uFF45", ApplicantTier.STANDARD);
        assertThat(fullWidthLatin.status()).isEqualTo(409);
        assertThat(fullWidthLatin.errorCode()).isEqualTo("DUPLICATE_RESERVATION");
    }

    @Test
    void problemDetailTitleAndDetailFollowAcceptLanguageWhileKeepingStableErrorMetadata() {
        ReservationCallResult created = postReservation(1L, "Alice", ApplicantTier.STANDARD);
        assertThat(created.status()).isEqualTo(201);

        ReservationCallResult jaDuplicate = postReservation(1L, "Alice", ApplicantTier.STANDARD, "ja");
        ReservationCallResult enDuplicate = postReservation(1L, "Alice", ApplicantTier.STANDARD, "en");

        assertThat(jaDuplicate.status()).isEqualTo(409);
        assertThat(enDuplicate.status()).isEqualTo(409);
        assertThat(jaDuplicate.errorCode()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(enDuplicate.errorCode()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(jaDuplicate.messageKey()).isEqualTo("error.overbooking.duplicate_reservation");
        assertThat(enDuplicate.messageKey()).isEqualTo("error.overbooking.duplicate_reservation");

        assertThat(jaDuplicate.problem()).isNotNull();
        assertThat(enDuplicate.problem()).isNotNull();
        assertThat(jaDuplicate.problem().getTitle()).isEqualTo("重複予約です");
        assertThat(jaDuplicate.problem().getDetail()).contains("「Alice」").contains("1");
        assertThat(enDuplicate.problem().getTitle()).isEqualTo("Duplicate reservation");
        assertThat(enDuplicate.problem().getDetail()).contains("'Alice'").contains("1");
        assertThat(jaDuplicate.problem().getTitle())
                .isNotEqualTo(enDuplicate.problem().getTitle());
        assertThat(jaDuplicate.problem().getDetail())
                .isNotEqualTo(enDuplicate.problem().getDetail());
    }

    private ReservationCallResult postReservation(long eventId, String guestName, ApplicantTier tier) {
        return postReservation(eventId, guestName, tier, null);
    }

    private ReservationCallResult postReservation(
            long eventId, String guestName, ApplicantTier tier, String acceptLanguage) {
        RestClient.RequestBodySpec request = restClient
                .post()
                .uri("/api/events/{eventId}/reservations", eventId)
                .contentType(MediaType.APPLICATION_JSON);
        if (acceptLanguage != null) {
            request = request.header(HttpHeaders.ACCEPT_LANGUAGE, acceptLanguage);
        }
        return request.body(new CreateReservationRequest(guestName, tier)).exchange((req, res) -> {
            int status = res.getStatusCode().value();
            MediaType contentType = res.getHeaders().getContentType();
            if (status == 201) {
                return new ReservationCallResult(status, contentType, res.bodyTo(ReservationResponse.class), null);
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
