package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import com.example.overbooking.guarded.domain.generated.GeneratedOverbookingPolicy;
import com.example.overbooking.guarded.domain.generated.GeneratedPriorityScheduler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TlaConformanceUnitTest {

    private static final Pattern ROW = Pattern.compile("<<(\\d+), <<(.*)>>, <<(.*)>>, (\\d+)>>");
    private static final Pattern HAS_ROOM_ROW =
            Pattern.compile("<<(\\d+), (\\d+), \"(STANDARD|PREMIUM)\", (\\d+), (TRUE|FALSE)>>");

    record Case(int maxOvertakes, List<QueuedRequest<Integer>> queue, int expectedTlaIndex) {}

    record HasRoomCase(int capacity, int overbookingLimit, ApplicantTier tier, int reservedCount, boolean expected) {}

    @Test
    void generatedNextEligibleIndexMatchesTlcOnEveryTabulatedQueue() throws IOException {
        List<Case> cases = loadCases();

        assertThat(cases).hasSize(6574);
        assertThat(mismatches(cases, c -> GeneratedPriorityScheduler.nextEligibleIndex(c.queue(), c.maxOvertakes())))
                .isEmpty();
    }

    @Test
    void handwrittenNextEligibleIndexMatchesTlcOnEveryTabulatedQueue() throws IOException {
        assertThat(mismatches(loadCases(), c -> PriorityScheduler.nextEligibleIndex(c.queue(), c.maxOvertakes()) + 1))
                .isEmpty();
    }

    @Test
    void generatedHasRoomMatchesTlcOnEveryTabulatedCount() throws IOException {
        List<HasRoomCase> cases = loadHasRoomCases();

        assertThat(cases).hasSize(168);
        assertThat(cases).anyMatch(HasRoomCase::expected).anyMatch(c -> !c.expected());
        assertThat(hasRoomMismatches(
                        cases,
                        c -> GeneratedOverbookingPolicy.hasRoom(
                                c.reservedCount(), c.tier(), c.capacity(), c.overbookingLimit())))
                .isEmpty();
    }

    @Test
    void handwrittenHasCapacityMatchesTlcHasRoomOnEveryTabulatedCount() throws IOException {
        assertThat(hasRoomMismatches(
                        loadHasRoomCases(),
                        c -> OverbookingPolicy.hasCapacity(
                                new EventState(
                                        1L,
                                        "conformance",
                                        c.capacity(),
                                        c.overbookingLimit(),
                                        c.reservedCount(),
                                        c.reservedCount()),
                                c.tier())))
                .isEmpty();
    }

    private static List<String> hasRoomMismatches(List<HasRoomCase> cases, Predicate<HasRoomCase> hasRoom) {
        List<String> result = new ArrayList<>();
        for (HasRoomCase c : cases) {
            boolean actual = hasRoom.test(c);
            if (actual != c.expected()) {
                result.add(c + " -> " + actual);
            }
        }
        return result;
    }

    private static List<HasRoomCase> loadHasRoomCases() throws IOException {
        try (InputStream in = TlaConformanceUnitTest.class.getResourceAsStream("/tla2java/HasRoom.tlc.txt")) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return text.lines()
                    .map(line -> {
                        Matcher m = HAS_ROOM_ROW.matcher(line);
                        if (!m.matches()) {
                            throw new IllegalArgumentException("Unexpected TLC row: " + line);
                        }
                        return new HasRoomCase(
                                Integer.parseInt(m.group(1)),
                                Integer.parseInt(m.group(2)),
                                ApplicantTier.valueOf(m.group(3)),
                                Integer.parseInt(m.group(4)),
                                Boolean.parseBoolean(m.group(5)));
                    })
                    .toList();
        }
    }

    private static List<String> mismatches(List<Case> cases, ToIntFunction<Case> tlaIndexOf) {
        List<String> result = new ArrayList<>();
        for (Case c : cases) {
            int actual = tlaIndexOf.applyAsInt(c);
            if (actual != c.expectedTlaIndex()) {
                result.add(c + " -> " + actual);
            }
        }
        return result;
    }

    private static List<Case> loadCases() throws IOException {
        try (InputStream in = TlaConformanceUnitTest.class.getResourceAsStream("/tla2java/NextEligibleIndex.tlc.txt")) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return text.lines().map(TlaConformanceUnitTest::parse).toList();
        }
    }

    private static Case parse(String line) {
        Matcher m = ROW.matcher(line);
        if (!m.matches()) {
            throw new IllegalArgumentException("Unexpected TLC row: " + line);
        }
        String[] tiers = m.group(2).split(", ");
        int[] overtaken = Arrays.stream(m.group(3).split(", "))
                .mapToInt(Integer::parseInt)
                .toArray();
        List<QueuedRequest<Integer>> queue = new ArrayList<>();
        for (int i = 0; i < tiers.length; i++) {
            ApplicantTier tier = ApplicantTier.valueOf(tiers[i].replace("\"", ""));
            queue.add(new QueuedRequest<>(i + 1, tier, overtaken[i]));
        }
        return new Case(Integer.parseInt(m.group(1)), List.copyOf(queue), Integer.parseInt(m.group(4)));
    }
}
