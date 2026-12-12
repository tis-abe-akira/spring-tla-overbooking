package com.example.overbooking.api;

import com.example.overbooking.service.EventService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class OverbookingApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EventService eventService;

    @BeforeEach
    void setUp() {
        eventService.resetEvent(1L);
    }

    @Test
    void listsAndGetsSeededEvent() throws Exception {
        mockMvc.perform(get("/api/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].name").value("Overbooking Policy Workshop"))
                .andExpect(jsonPath("$[0].capacity").value(100))
                .andExpect(jsonPath("$[0].overbookingLimit").value(10))
                .andExpect(jsonPath("$[0].maxAllowed").value(110))
                .andExpect(jsonPath("$[0].reservedCount").value(0))
                .andExpect(jsonPath("$[0].overbooked").value(false));

        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.actualReservationCount").value(0))
                .andExpect(jsonPath("$.countConsistent").value(true))
                .andExpect(jsonPath("$.duplicateGuestCount").value(0))
                .andExpect(jsonPath("$.bufferViolationsCount").value(0))
                .andExpect(jsonPath("$.reservations", hasSize(0)));
    }

    @Test
    void createsReservationWithDefaultStandardTierAndTrimmedGuestName() throws Exception {
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "  Alice  " }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/events/1/reservations/")))
                .andExpect(jsonPath("$.eventId").value(1))
                .andExpect(jsonPath("$.guestName").value("Alice"))
                .andExpect(jsonPath("$.tier").value("STANDARD"))
                .andExpect(jsonPath("$.slotNumber").value(1));
    }

    @Test
    void rejectsInvalidInputsWithRfc9457ProblemDetail() throws Exception {
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "   ", "tier": "STANDARD" }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.title").value("Validation Failed"))
                .andExpect(jsonPath("$.type").value("https://example.com/problems/validation-error"))
                .andExpect(jsonPath("$.detail").isNotEmpty());

        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "Bob", "tier": "VIP" }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

        mockMvc.perform(get("/api/events/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void returnsNotFoundForMissingEvent() throws Exception {
        mockMvc.perform(get("/api/events/999"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("EVENT_NOT_FOUND"));

        mockMvc.perform(post("/api/events/999/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "Alice", "tier": "STANDARD" }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EVENT_NOT_FOUND"));

        mockMvc.perform(post("/api/events/999/reset"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EVENT_NOT_FOUND"));

        mockMvc.perform(post("/api/events/999/simulate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EVENT_NOT_FOUND"));
    }

    @Test
    void rejectsSequentialDuplicateGuestAfterTrimming() throws Exception {
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "Alice", "tier": "STANDARD" }
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "  Alice ", "tier": "PREMIUM" }
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_RESERVATION"));

        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedCount").value(1))
                .andExpect(jsonPath("$.actualReservationCount").value(1))
                .andExpect(jsonPath("$.duplicateGuestCount").value(0));
    }

    @Test
    void enforcesBaseCapacityForStandardAndOverbookingBufferForPremiumOnly() throws Exception {
        for (int i = 1; i <= 100; i++) {
            mockMvc.perform(post("/api/events/1/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    { "guestName": "std-%03d", "tier": "STANDARD" }
                                    """.formatted(i)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.slotNumber").value(i));
        }

        // 101st STANDARD must be rejected with EVENT_CAPACITY_EXCEEDED
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "std-101", "tier": "STANDARD" }
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("EVENT_CAPACITY_EXCEEDED"));

        // 10 PREMIUM requests fill slots 101..110
        for (int i = 1; i <= 10; i++) {
            mockMvc.perform(post("/api/events/1/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    { "guestName": "prm-%02d", "tier": "PREMIUM" }
                                    """.formatted(i)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.slotNumber").value(100 + i));
        }

        // 11th PREMIUM exceeds maxAllowed (110)
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "prm-11", "tier": "PREMIUM" }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("EVENT_CAPACITY_EXCEEDED"));

        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedCount").value(110))
                .andExpect(jsonPath("$.actualReservationCount").value(110))
                .andExpect(jsonPath("$.overbooked").value(true))
                .andExpect(jsonPath("$.countConsistent").value(true))
                .andExpect(jsonPath("$.standardConfirmedCount").value(100))
                .andExpect(jsonPath("$.premiumConfirmedCount").value(10))
                .andExpect(jsonPath("$.duplicateGuestCount").value(0))
                .andExpect(jsonPath("$.bufferViolationsCount").value(0));
    }

    @Test
    void resetsEventAndAllowsRebookingSameGuest() throws Exception {
        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "Alice", "tier": "STANDARD" }
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/events/1/reset"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedCount").value(0))
                .andExpect(jsonPath("$.actualReservationCount").value(0))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.reservations", hasSize(0)));

        mockMvc.perform(post("/api/events/1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "guestName": "Alice", "tier": "STANDARD" }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.slotNumber").value(1));
    }
}
