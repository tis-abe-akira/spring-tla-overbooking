package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.example.overbooking.guarded.controller.CreateReservationRequest;
import com.example.overbooking.guarded.controller.EventDetailResponse;
import com.example.overbooking.guarded.controller.RequestTraceFilter;
import com.example.overbooking.guarded.controller.SimulationRequest;
import com.example.overbooking.guarded.controller.SimulationResultResponse;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.EventReservationService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

        List<JsonNode> confirmedLogs = findLogs(output, "reservation_confirmed", "trace-confirm-001");
        assertThat(confirmedLogs).hasSize(1);

        JsonNode entry = confirmedLogs.getFirst();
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

        List<JsonNode> rejectedLogs = findLogs(output, "reservation_rejected", "trace-dup-002");
        assertThat(rejectedLogs).hasSize(1);
        JsonNode rejected = rejectedLogs.getFirst();
        assertThat(rejected.path("level").asString()).isEqualTo("WARN");
        assertThat(rejected.path("errorCode").asString()).isEqualTo("DUPLICATE_RESERVATION");
        assertThat(rejected.path("messageKey").asString()).isEqualTo("error.overbooking.duplicate_reservation");
        assertThat(rejected.path("httpStatus").asInt()).isEqualTo(409);
        assertThat(rejected.path("outcome").asString()).isEqualTo("DUPLICATE");
        assertThat(rejected.path("requestId").asString()).isEqualTo("trace-dup-002");
        assertThat(rejected.path("httpMethod").asString()).isEqualTo("POST");
        assertThat(rejected.path("httpPath").asString()).isEqualTo("/api/events/1/reservations");

        List<JsonNode> problemLogs = findLogs(output, "problem_detail_returned", "trace-dup-002");
        assertThat(problemLogs).hasSize(1);
        JsonNode problem = problemLogs.getFirst();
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

        List<JsonNode> simLogs = findLogs(output, "simulation_completed", "trace-sim-003");
        assertThat(simLogs).hasSize(1);
        JsonNode entry = simLogs.getFirst();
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

        List<JsonNode> resetLogs = findLogs(output, "event_reset", "trace-sim-003");
        assertThat(resetLogs).hasSize(1);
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

        List<JsonNode> childLogs = findLogs(output, "reservation_confirmed", "trace-sim-vt-debug");
        assertThat(childLogs).hasSize(5);
        assertThat(childLogs).allSatisfy(child -> {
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

        List<JsonNode> confirmedLogs = findLogs(output, "reservation_confirmed", outcome.requestIdHeader());
        assertThat(confirmedLogs).hasSize(1);
        assertThat(confirmedLogs.getFirst().path("guestName").asString()).isEqualTo("TraceNoHeader");
        assertThat(confirmedLogs.getFirst().path("requestId").asString()).isEqualTo(outcome.requestIdHeader());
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
        List<JsonNode> matches = new ArrayList<>();
        for (String line : output.getOut().split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("{")) {
                continue;
            }
            try {
                JsonNode node = JSON_MAPPER.readTree(trimmed);
                if (eventName.equals(node.path("event").asString())
                        && requestId.equals(node.path("requestId").asString())) {
                    matches.add(node);
                }
            } catch (RuntimeException ignored) {
            }
        }
        return matches;
    }
}
