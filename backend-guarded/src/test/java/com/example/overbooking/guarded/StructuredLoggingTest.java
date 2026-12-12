package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.example.overbooking.guarded.controller.CreateReservationRequest;
import com.example.overbooking.guarded.controller.EventDetailResponse;
import com.example.overbooking.guarded.controller.RequestTraceFilter;
import com.example.overbooking.guarded.controller.ReservationResponse;
import com.example.overbooking.guarded.controller.SimulationRequest;
import com.example.overbooking.guarded.controller.SimulationResultResponse;
import com.example.overbooking.guarded.domain.AdmissionReason;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.exception.OverbookingErrorCode;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import com.example.overbooking.guarded.service.EventReservationService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingTest {

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final Map<String, OverbookingLogEvent> EVENT_CATALOG = Arrays.stream(OverbookingLogEvent.values())
            .collect(Collectors.toUnmodifiableMap(OverbookingLogEvent::eventName, Function.identity()));

    @LocalServerPort
    private int port;

    private RestClient restClient;

    record HttpCallOutcome(int status, String requestIdHeader) {}

    @BeforeEach
    void setUp() {
        restClient = RestClient.builder().baseUrl("http://localhost:" + port).build();
        EventDetailResponse reset = restClient
                .post()
                .uri("/api/events/{eventId}/reset", 1L)
                .retrieve()
                .body(EventDetailResponse.class);
        assertThat(reset).isNotNull();
        assertThat(reset.reservedCount()).isZero();
    }

    @Test
    void directReservationEmitsStructuredJsonConfirmedLogWithRequestTrace(CapturedOutput output) {
        HttpCallOutcome outcome = postReservation(1L, "TraceAlice", ApplicantTier.PREMIUM, "trace-confirm-001");

        assertThat(outcome.status()).isEqualTo(201);
        assertThat(outcome.requestIdHeader()).isEqualTo("trace-confirm-001");

        List<JsonNode> confirmedLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_CONFIRMED.eventName(), "trace-confirm-001");
        assertThat(confirmedLogs).hasSize(1);

        JsonNode entry = confirmedLogs.getFirst();
        assertSchemaCompliance(entry, OverbookingLogEvent.RESERVATION_CONFIRMED);
        assertThat(entry.path("level").asString()).isEqualTo("INFO");
        assertThat(entry.path("requestId").asString()).isEqualTo("trace-confirm-001");
        assertThat(entry.path("httpMethod").asString()).isEqualTo("POST");
        assertThat(entry.path("httpPath").asString()).isEqualTo("/api/events/1/reservations");
        assertThat(entry.path("eventId").asLong()).isEqualTo(1L);
        assertThat(entry.path("reservationId").asLong()).isPositive();
        assertThat(entry.path("guestName").asString()).isEqualTo("TraceAlice");
        assertThat(entry.path("tier").asString()).isEqualTo("PREMIUM");
        assertThat(entry.path("outcome").asString()).isEqualTo("CONFIRMED");
        assertThat(entry.path("reservedCount").asInt()).isEqualTo(1);
        assertThat(entry.path("version").asLong()).isEqualTo(1L);
        assertThat(entry.path("overtakenCount").asInt()).isZero();
        assertThat(entry.path("casRetries").asInt()).isZero();
        assertThat(entry.has("queueWaitMs")).isTrue();
    }

    @Test
    void duplicateReservationEmitsBothRejectedAndProblemDetailStructuredJsonLogs(CapturedOutput output) {
        HttpCallOutcome first = postReservation(1L, "TraceBob", ApplicantTier.STANDARD, "trace-setup-bob");
        assertThat(first.status()).isEqualTo(201);

        HttpCallOutcome duplicate = postReservation(1L, "TraceBob", ApplicantTier.STANDARD, "trace-dup-002");
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.requestIdHeader()).isEqualTo("trace-dup-002");

        List<JsonNode> rejectedLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_REJECTED.eventName(), "trace-dup-002");
        assertThat(rejectedLogs).hasSize(1);
        JsonNode rejected = rejectedLogs.getFirst();
        assertSchemaCompliance(rejected, OverbookingLogEvent.RESERVATION_REJECTED);
        assertThat(rejected.path("level").asString()).isEqualTo("WARN");
        assertThat(rejected.path("errorCode").asString()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(rejected.path("messageKey").asString()).isEqualTo("error.overbooking.duplicate_reservation");
        assertThat(rejected.path("httpStatus").asInt()).isEqualTo(409);
        assertThat(rejected.path("outcome").asString()).isEqualTo("DUPLICATE");
        assertThat(rejected.path("requestId").asString()).isEqualTo("trace-dup-002");
        assertThat(rejected.path("httpMethod").asString()).isEqualTo("POST");
        assertThat(rejected.path("httpPath").asString()).isEqualTo("/api/events/1/reservations");

        List<JsonNode> problemLogs =
                findLogs(output, OverbookingLogEvent.PROBLEM_DETAIL_RETURNED.eventName(), "trace-dup-002");
        assertThat(problemLogs).hasSize(1);
        JsonNode problem = problemLogs.getFirst();
        assertSchemaCompliance(problem, OverbookingLogEvent.PROBLEM_DETAIL_RETURNED);
        assertThat(problem.path("level").asString()).isEqualTo("WARN");
        assertThat(problem.path("errorCode").asString()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(problem.path("messageKey").asString()).isEqualTo("error.overbooking.duplicate_reservation");
        assertThat(problem.path("httpStatus").asInt()).isEqualTo(409);
        assertThat(problem.path("problemType").asString()).isEqualTo("urn:overbooking:duplicate-reservation");
        assertThat(problem.path("requestId").asString()).isEqualTo("trace-dup-002");
    }

    @Test
    void simulationBurstEmitsSummaryJsonLogAndPropagatesMdcAcrossVirtualThreads(CapturedOutput output) {
        SimulationResultResponse result = restClient
                .post()
                .uri("/api/events/{eventId}/simulate", 1L)
                .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-sim-003")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SimulationRequest(200, 5, 10, true))
                .exchange((req, res) -> {
                    assertThat(res.getStatusCode().value()).isEqualTo(200);
                    assertThat(res.getHeaders().getFirst(RequestTraceFilter.HEADER_REQUEST_ID))
                            .isEqualTo("trace-sim-003");
                    return res.bodyTo(SimulationResultResponse.class);
                });

        assertThat(result).isNotNull();

        List<JsonNode> simLogs =
                findLogs(output, OverbookingLogEvent.SIMULATION_COMPLETED.eventName(), "trace-sim-003");
        assertThat(simLogs).hasSize(1);
        JsonNode entry = simLogs.getFirst();
        assertSchemaCompliance(entry, OverbookingLogEvent.SIMULATION_COMPLETED);
        assertThat(entry.path("level").asString()).isEqualTo("INFO");
        assertThat(entry.path("requestId").asString()).isEqualTo("trace-sim-003");
        assertThat(entry.path("httpMethod").asString()).isEqualTo("POST");
        assertThat(entry.path("httpPath").asString()).isEqualTo("/api/events/1/simulate");
        assertThat(entry.path("eventId").asLong()).isEqualTo(1L);
        assertThat(entry.path("totalRequests").asInt()).isEqualTo(200);
        assertThat(entry.path("overbooked").asBoolean()).isFalse();
        assertThat(entry.path("duplicateGuests").asInt()).isZero();
        assertThat(entry.path("bufferViolations").asInt()).isZero();
        assertThat(entry.path("maxOvertakes").asInt()).isLessThanOrEqualTo(3);

        List<JsonNode> resetLogs = findLogs(output, OverbookingLogEvent.EVENT_RESET.eventName(), "trace-sim-003");
        assertThat(resetLogs).hasSize(1);
        assertSchemaCompliance(resetLogs.getFirst(), OverbookingLogEvent.EVENT_RESET);
        assertThat(resetLogs.getFirst().path("eventId").asLong()).isEqualTo(1L);

        Logger serviceLogger = (Logger) LoggerFactory.getLogger(EventReservationService.class);
        Level previousLevel = serviceLogger.getLevel();
        serviceLogger.setLevel(Level.DEBUG);
        try {
            restClient
                    .post()
                    .uri("/api/events/{eventId}/simulate", 1L)
                    .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-sim-vt-debug")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SimulationRequest(5, 20, 0, true))
                    .retrieve()
                    .body(SimulationResultResponse.class);
        } finally {
            serviceLogger.setLevel(previousLevel);
        }

        List<JsonNode> childLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_CONFIRMED.eventName(), "trace-sim-vt-debug");
        assertThat(childLogs).hasSize(5);
        assertThat(childLogs).allSatisfy(child -> {
            assertSchemaCompliance(child, OverbookingLogEvent.RESERVATION_CONFIRMED);
            assertThat(child.path("level").asString()).isEqualTo("DEBUG");
            assertThat(child.path("requestId").asString()).isEqualTo("trace-sim-vt-debug");
            assertThat(child.path("httpMethod").asString()).isEqualTo("POST");
            assertThat(child.path("httpPath").asString()).isEqualTo("/api/events/1/simulate");
            assertThat(child.path("simulationIndex").asString()).matches("^[1-5]$");
        });
    }

    @Test
    void requestWithoutHeaderGeneratesUuidMatchingStructuredLogRequestId(CapturedOutput output) {
        HttpCallOutcome outcome = postReservation(1L, "TraceNoHeader", ApplicantTier.STANDARD, null);

        assertThat(outcome.status()).isEqualTo(201);
        assertThat(outcome.requestIdHeader()).isNotBlank();
        assertThat(UUID.fromString(outcome.requestIdHeader())).isNotNull();

        List<JsonNode> confirmedLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_CONFIRMED.eventName(), outcome.requestIdHeader());
        assertThat(confirmedLogs).hasSize(1);
        assertSchemaCompliance(confirmedLogs.getFirst(), OverbookingLogEvent.RESERVATION_CONFIRMED);
        assertThat(confirmedLogs.getFirst().path("guestName").asString()).isEqualTo("TraceNoHeader");
        assertThat(confirmedLogs.getFirst().path("requestId").asString()).isEqualTo(outcome.requestIdHeader());
    }

    @Test
    void productionInfoLevelEmitsZeroDiagnosticDecisionSnapshots(CapturedOutput output) {
        assertThat(postReservation(1L, "ProdGuest", ApplicantTier.STANDARD, "trace-prod-direct")
                        .status())
                .isEqualTo(201);
        assertThat(postReservation(1L, "ProdGuest", ApplicantTier.STANDARD, "trace-prod-dup")
                        .status())
                .isEqualTo(409);

        SimulationResultResponse burst = restClient
                .post()
                .uri("/api/events/{eventId}/simulate", 1L)
                .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-prod-burst")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SimulationRequest(200, 5, 10, true))
                .retrieve()
                .body(SimulationResultResponse.class);
        assertThat(burst).isNotNull();

        List<JsonNode> allLogs = parseAllJsonLogs(output);
        assertAllCatalogEventsConformToSchema(allLogs);

        List<JsonNode> diagnosticLogs = allLogs.stream()
                .filter(node -> {
                    String eventName = node.path("event").asString("");
                    return OverbookingLogEvent.ADMISSION_DECISION_TRACE
                                    .eventName()
                                    .equals(eventName)
                            || OverbookingLogEvent.COMMIT_DECISION_TRACE
                                    .eventName()
                                    .equals(eventName)
                            || OverbookingLogEvent.CANCEL_DECISION_TRACE
                                    .eventName()
                                    .equals(eventName);
                })
                .toList();
        assertThat(diagnosticLogs).isEmpty();

        assertThat(findLogs(output, OverbookingLogEvent.RESERVATION_CONFIRMED.eventName(), "trace-prod-direct"))
                .hasSize(1);
        assertThat(findLogs(output, OverbookingLogEvent.RESERVATION_REJECTED.eventName(), "trace-prod-dup"))
                .hasSize(1);
        assertThat(findLogs(output, OverbookingLogEvent.PROBLEM_DETAIL_RETURNED.eventName(), "trace-prod-dup"))
                .hasSize(1);
        assertThat(findLogs(output, OverbookingLogEvent.SIMULATION_COMPLETED.eventName(), "trace-prod-burst"))
                .hasSize(1);
    }

    @Test
    void cancellationEmitsProductionAndDebugDecisionTracesWithoutDiagnosticLeakAtInfo(CapturedOutput output) {
        ReservationResponse created = restClient
                .post()
                .uri("/api/events/{eventId}/reservations", 1L)
                .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-cancel-create")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateReservationRequest("CancelTraceGuest", ApplicantTier.STANDARD))
                .retrieve()
                .body(ReservationResponse.class);
        assertThat(created).isNotNull();

        HttpCallOutcome cancelOk = postCancel(1L, created.id(), "trace-cancel-info-ok");
        assertThat(cancelOk.status()).isEqualTo(200);
        List<JsonNode> cancelledLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_CANCELLED.eventName(), "trace-cancel-info-ok");
        assertThat(cancelledLogs).hasSize(1);
        assertSchemaCompliance(cancelledLogs.getFirst(), OverbookingLogEvent.RESERVATION_CANCELLED);
        assertThat(cancelledLogs.getFirst().path("reservedCount").asInt()).isZero();
        assertThat(cancelledLogs.getFirst().path("version").asLong()).isEqualTo(2L);
        assertThat(findLogs(output, OverbookingLogEvent.CANCEL_DECISION_TRACE.eventName(), "trace-cancel-info-ok"))
                .isEmpty();

        HttpCallOutcome cancelAlready = postCancel(1L, created.id(), "trace-cancel-info-dup");
        assertThat(cancelAlready.status()).isEqualTo(409);
        List<JsonNode> rejectedLogs =
                findLogs(output, OverbookingLogEvent.RESERVATION_CANCEL_REJECTED.eventName(), "trace-cancel-info-dup");
        assertThat(rejectedLogs).hasSize(1);
        assertSchemaCompliance(rejectedLogs.getFirst(), OverbookingLogEvent.RESERVATION_CANCEL_REJECTED);
        assertThat(rejectedLogs.getFirst().path("errorCode").asString()).isEqualTo("RESERVATION_ALREADY_CANCELLED");

        Logger packageLogger = (Logger) LoggerFactory.getLogger("com.example.overbooking.guarded");
        Level previousLevel = packageLogger.getLevel();
        packageLogger.setLevel(Level.DEBUG);
        try {
            ReservationResponse rebooked = restClient
                    .post()
                    .uri("/api/events/{eventId}/reservations", 1L)
                    .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-cancel-debug-rebook")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateReservationRequest("CancelTraceGuest", ApplicantTier.STANDARD))
                    .retrieve()
                    .body(ReservationResponse.class);
            assertThat(rebooked).isNotNull();
            assertThat(postCancel(1L, rebooked.id(), "trace-cancel-debug-ok").status())
                    .isEqualTo(200);
            assertThat(postCancel(1L, rebooked.id(), "trace-cancel-debug-already")
                            .status())
                    .isEqualTo(409);
            assertThat(postCancel(1L, 999999L, "trace-cancel-debug-notfound").status())
                    .isEqualTo(404);
        } finally {
            packageLogger.setLevel(previousLevel);
        }

        List<JsonNode> okTraces =
                findLogs(output, OverbookingLogEvent.CANCEL_DECISION_TRACE.eventName(), "trace-cancel-debug-ok");
        assertThat(okTraces).hasSize(1);
        assertSchemaCompliance(okTraces.getFirst(), OverbookingLogEvent.CANCEL_DECISION_TRACE);
        assertThat(okTraces.getFirst().path("outcome").asString()).isEqualTo("CANCELLED");
        assertThat(okTraces.getFirst().path("reservedCountBefore").asInt()).isEqualTo(1);
        assertThat(okTraces.getFirst().path("reservedCountAfter").asInt()).isZero();
        assertThat(okTraces.getFirst().path("versionAfter").asLong())
                .isEqualTo(okTraces.getFirst().path("versionBefore").asLong() + 1L);

        List<JsonNode> alreadyTraces =
                findLogs(output, OverbookingLogEvent.CANCEL_DECISION_TRACE.eventName(), "trace-cancel-debug-already");
        assertThat(alreadyTraces).hasSize(1);
        assertThat(alreadyTraces.getFirst().path("outcome").asString()).isEqualTo("ALREADY_CANCELLED");
        assertThat(alreadyTraces.getFirst().path("errorCode").asString()).isEqualTo("RESERVATION_ALREADY_CANCELLED");

        List<JsonNode> notFoundTraces =
                findLogs(output, OverbookingLogEvent.CANCEL_DECISION_TRACE.eventName(), "trace-cancel-debug-notfound");
        assertThat(notFoundTraces).hasSize(1);
        assertThat(notFoundTraces.getFirst().path("outcome").asString()).isEqualTo("NOT_FOUND");
        assertThat(notFoundTraces.getFirst().path("errorCode").asString()).isEqualTo("RESERVATION_NOT_FOUND");
    }

    @Test
    void debugDecisionSnapshotsSatisfyAllDomainInvariantsOffline(CapturedOutput output) {
        Logger packageLogger = (Logger) LoggerFactory.getLogger("com.example.overbooking.guarded");
        Level previousLevel = packageLogger.getLevel();
        packageLogger.setLevel(Level.DEBUG);
        SimulationResultResponse burst;
        try {
            burst = restClient
                    .post()
                    .uri("/api/events/{eventId}/simulate", 1L)
                    .header(RequestTraceFilter.HEADER_REQUEST_ID, "trace-debug-burst")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SimulationRequest(200, 5, 10, true))
                    .retrieve()
                    .body(SimulationResultResponse.class);
            assertThat(burst).isNotNull();

            if (burst.event().reservedCount() < burst.event().maxAllowed()) {
                HttpCallOutcome bufferPremium =
                        postReservation(1L, "TraceDebugPremBuffer", ApplicantTier.PREMIUM, "trace-debug-prem-buffer");
                assertThat(bufferPremium.status()).isEqualTo(201);
            }
            HttpCallOutcome rejectedStandard =
                    postReservation(1L, "TraceDebugStdFull", ApplicantTier.STANDARD, "trace-debug-std-full");
            assertThat(rejectedStandard.status()).isEqualTo(409);
        } finally {
            packageLogger.setLevel(previousLevel);
        }

        Set<String> debugRequestIds = Set.of("trace-debug-burst", "trace-debug-prem-buffer", "trace-debug-std-full");
        List<JsonNode> scopedLogs = parseAllJsonLogs(output).stream()
                .filter(node -> debugRequestIds.contains(node.path("requestId").asString("")))
                .toList();
        assertAllCatalogEventsConformToSchema(scopedLogs);

        List<JsonNode> admissionTraces = scopedLogs.stream()
                .filter(node -> OverbookingLogEvent.ADMISSION_DECISION_TRACE
                        .eventName()
                        .equals(node.path("event").asString("")))
                .toList();
        List<JsonNode> commitTraces = scopedLogs.stream()
                .filter(node -> OverbookingLogEvent.COMMIT_DECISION_TRACE
                        .eventName()
                        .equals(node.path("event").asString("")))
                .toList();

        assertThat(admissionTraces.size()).isGreaterThanOrEqualTo(200);
        assertThat(commitTraces.size()).isGreaterThanOrEqualTo(200);

        Set<AdmissionReason> observedReasons = EnumSet.noneOf(AdmissionReason.class);
        for (JsonNode entry : admissionTraces) {
            assertSchemaCompliance(entry, OverbookingLogEvent.ADMISSION_DECISION_TRACE);
            assertThat(entry.path("level").asString()).isEqualTo("DEBUG");

            ApplicantTier tier = ApplicantTier.valueOf(entry.path("tier").asString());
            AdmissionReason reason =
                    AdmissionReason.valueOf(entry.path("admissionReason").asString());
            observedReasons.add(reason);

            int selectedIndex = entry.path("selectedIndex").asInt();
            int queueDepthBefore = entry.path("queueDepthBefore").asInt();
            int waitingPremiumBefore = entry.path("waitingPremiumBefore").asInt();
            int waitingStandardBefore = entry.path("waitingStandardBefore").asInt();
            boolean blockingStandardWaiting =
                    entry.path("blockingStandardWaiting").asBoolean();
            int overtakenCount = entry.path("overtakenCount").asInt();
            int overtakenByThisAdmission =
                    entry.path("overtakenByThisAdmission").asInt();
            int maxOvertakes = entry.path("maxOvertakes").asInt();
            int activeCommitsAfter = entry.path("activeCommitsAfter").asInt();
            int maxConcurrentCommits = entry.path("maxConcurrentCommits").asInt();

            assertThat(overtakenCount).isBetween(0, maxOvertakes);
            assertThat(activeCommitsAfter).isBetween(1, maxConcurrentCommits);
            assertThat(waitingPremiumBefore + waitingStandardBefore).isEqualTo(queueDepthBefore);

            switch (reason) {
                case PREMIUM_AT_HEAD -> {
                    assertThat(tier).isEqualTo(ApplicantTier.PREMIUM);
                    assertThat(selectedIndex).isZero();
                    assertThat(overtakenByThisAdmission).isZero();
                    assertThat(waitingPremiumBefore).isGreaterThanOrEqualTo(1);
                }
                case PREMIUM_OVERTAKE -> {
                    assertThat(tier).isEqualTo(ApplicantTier.PREMIUM);
                    assertThat(selectedIndex).isPositive();
                    assertThat(overtakenByThisAdmission).isEqualTo(selectedIndex);
                    assertThat(waitingStandardBefore).isGreaterThanOrEqualTo(selectedIndex);
                }
                case STANDARD_NO_PREMIUM_WAITING -> {
                    assertThat(tier).isEqualTo(ApplicantTier.STANDARD);
                    assertThat(selectedIndex).isZero();
                    assertThat(waitingPremiumBefore).isZero();
                    assertThat(overtakenByThisAdmission).isZero();
                }
                case STANDARD_OVERTAKE_LIMIT_REACHED -> {
                    assertThat(tier).isEqualTo(ApplicantTier.STANDARD);
                    assertThat(selectedIndex).isZero();
                    assertThat(waitingPremiumBefore).isPositive();
                    assertThat(overtakenCount).isGreaterThanOrEqualTo(maxOvertakes);
                    assertThat(blockingStandardWaiting).isTrue();
                }
                case STANDARD_AHEAD_OF_BLOCKING_STANDARD -> {
                    assertThat(tier).isEqualTo(ApplicantTier.STANDARD);
                    assertThat(selectedIndex).isZero();
                    assertThat(waitingPremiumBefore).isPositive();
                    assertThat(overtakenCount).isLessThan(maxOvertakes);
                    assertThat(blockingStandardWaiting).isTrue();
                }
            }
        }

        int baseCapacityCount = 0;
        int premiumBufferCount = 0;
        int fullCount = 0;
        int duplicateCount = 0;

        for (JsonNode entry : commitTraces) {
            assertSchemaCompliance(entry, OverbookingLogEvent.COMMIT_DECISION_TRACE);
            assertThat(entry.path("level").asString()).isEqualTo("DEBUG");

            ApplicantTier tier = ApplicantTier.valueOf(entry.path("tier").asString());
            String outcome = entry.path("outcome").asString();
            String slotZone = entry.path("slotZone").asString();
            int capacity = entry.path("capacity").asInt();
            int overbookingLimit = entry.path("overbookingLimit").asInt();
            int tierLimit = entry.path("tierLimit").asInt();
            int reservedCountBefore = entry.path("reservedCountBefore").asInt();
            int reservedCountAfter = entry.path("reservedCountAfter").asInt();
            long versionBefore = entry.path("versionBefore").asLong();
            long versionAfter = entry.path("versionAfter").asLong();
            String errorCode = entry.path("errorCode").asString();

            switch (outcome) {
                case "CONFIRMED" -> {
                    assertThat(reservedCountBefore).isLessThan(tierLimit);
                    assertThat(reservedCountAfter).isEqualTo(reservedCountBefore + 1);
                    assertThat(versionAfter).isEqualTo(versionBefore + 1);
                    assertThat(errorCode).isEqualTo("NONE");
                    if (reservedCountBefore < capacity) {
                        assertThat(slotZone).isEqualTo("BASE_CAPACITY");
                        baseCapacityCount++;
                    } else {
                        assertThat(slotZone).isEqualTo("PREMIUM_BUFFER");
                        assertThat(tier).isEqualTo(ApplicantTier.PREMIUM);
                        assertThat(reservedCountBefore).isLessThan(capacity + overbookingLimit);
                        premiumBufferCount++;
                    }
                }
                case "FULL" -> {
                    assertThat(reservedCountBefore).isGreaterThanOrEqualTo(tierLimit);
                    assertThat(reservedCountAfter).isEqualTo(reservedCountBefore);
                    assertThat(versionAfter).isEqualTo(versionBefore);
                    assertThat(slotZone).isEqualTo("NONE");
                    assertThat(errorCode).isEqualTo(OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED.code());
                    fullCount++;
                }
                case "DUPLICATE" -> {
                    assertThat(reservedCountAfter).isEqualTo(reservedCountBefore);
                    assertThat(versionAfter).isEqualTo(versionBefore);
                    assertThat(slotZone).isEqualTo("NONE");
                    assertThat(errorCode).isEqualTo(OverbookingErrorCode.DUPLICATE_RESERVATION.code());
                    duplicateCount++;
                }
                case "CAS_CONFLICT" -> {
                    assertThat(reservedCountAfter).isEqualTo(reservedCountBefore);
                    assertThat(versionAfter).isEqualTo(versionBefore);
                    assertThat(slotZone).isEqualTo("NONE");
                    assertThat(errorCode).isEqualTo("NONE");
                }
                default -> fail("Unexpected commit decision outcome: " + outcome);
            }
        }

        assertThat(baseCapacityCount).isPositive();
        assertThat(premiumBufferCount).isPositive();
        assertThat(fullCount).isPositive();
        assertThat(duplicateCount).isPositive();
        assertThat(observedReasons)
                .containsAnyOf(
                        AdmissionReason.STANDARD_NO_PREMIUM_WAITING,
                        AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED,
                        AdmissionReason.PREMIUM_OVERTAKE);
    }

    private HttpCallOutcome postCancel(long eventId, long reservationId, String requestId) {
        RestClient.RequestHeadersSpec<?> request = restClient
                .post()
                .uri("/api/events/{eventId}/reservations/{reservationId}/cancel", eventId, reservationId);
        if (requestId != null) {
            request = request.header(RequestTraceFilter.HEADER_REQUEST_ID, requestId);
        }
        return request.exchange((req, res) -> new HttpCallOutcome(
                res.getStatusCode().value(), res.getHeaders().getFirst(RequestTraceFilter.HEADER_REQUEST_ID)));
    }

    private HttpCallOutcome postReservation(long eventId, String guestName, ApplicantTier tier, String requestId) {
        RestClient.RequestBodySpec request = restClient
                .post()
                .uri("/api/events/{eventId}/reservations", eventId)
                .contentType(MediaType.APPLICATION_JSON);
        if (requestId != null) {
            request = request.header(RequestTraceFilter.HEADER_REQUEST_ID, requestId);
        }
        return request.body(new CreateReservationRequest(guestName, tier))
                .exchange((req, res) -> new HttpCallOutcome(
                        res.getStatusCode().value(), res.getHeaders().getFirst(RequestTraceFilter.HEADER_REQUEST_ID)));
    }

    private static List<JsonNode> findLogs(CapturedOutput output, String eventName, String requestId) {
        return parseAllJsonLogs(output).stream()
                .filter(node -> eventName.equals(node.path("event").asString(""))
                        && requestId.equals(node.path("requestId").asString("")))
                .toList();
    }

    private static List<JsonNode> parseAllJsonLogs(CapturedOutput output) {
        List<JsonNode> entries = new ArrayList<>();
        for (String line : output.getOut().split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("{")) {
                continue;
            }
            try {
                entries.add(JSON_MAPPER.readTree(trimmed));
            } catch (RuntimeException ignored) {
            }
        }
        return entries;
    }

    private static void assertAllCatalogEventsConformToSchema(List<JsonNode> logs) {
        for (JsonNode entry : logs) {
            OverbookingLogEvent catalogEvent =
                    EVENT_CATALOG.get(entry.path("event").asString(""));
            if (catalogEvent != null) {
                assertSchemaCompliance(entry, catalogEvent);
            }
        }
    }

    private static void assertSchemaCompliance(JsonNode entry, OverbookingLogEvent expectedEvent) {
        assertThat(entry.path("event").asString()).isEqualTo(expectedEvent.eventName());
        for (String field : expectedEvent.requiredFields()) {
            assertThat(entry.has(field))
                    .as("Log event %s must contain required field %s: %s", expectedEvent.eventName(), field, entry)
                    .isTrue();
        }
    }
}
