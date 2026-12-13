package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.PriorityAdmissionQueue;
import com.example.overbooking.guarded.service.StepProbe;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.extension.ExtendWith;
import org.pastalab.fray.junit.junit5.FrayTestExtension;
import org.pastalab.fray.junit.junit5.annotations.FrayTest;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * Explores thread interleavings of the admission queue with Fray, without TLA+.
 *
 * <p>Each client follows the service's call sequence: acquire, then on a CAS conflict {@code releaseAndRequeue}, then
 * release. The oracle states the overtake bound from the client's point of view: while a STANDARD is waiting for a
 * commit slot, at most K PREMIUMs that arrived after it may be admitted.
 */
@ExtendWith(FrayTestExtension.class)
class AdmissionInterleavingFrayTest {

    private static final long EVENT = 1L;
    private static final int MAX_OVERTAKES = 1;
    private static final int MAX_CONCURRENT_COMMITS = 1;

    private record Step(String client, String name) {}

    private record Client(String name, ApplicantTier tier, int casConflicts) {}

    @FrayTest(iterations = 2000)
    void aStandardIsNeverOvertakenMoreThanKTimesWhileWaiting() throws InterruptedException {
        List<Step> log = Collections.synchronizedList(new ArrayList<>());
        StepProbe probe =
                (step, fields) -> log.add(new Step(Thread.currentThread().getName(), step));
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(
                MAX_OVERTAKES,
                MAX_CONCURRENT_COMMITS,
                new StaticListableBeanFactory(Map.of("probe", probe)).getBeanProvider(StepProbe.class));

        List<Client> clients = List.of(
                new Client("std-1", ApplicantTier.STANDARD, 1),
                new Client("std-2", ApplicantTier.STANDARD, 0),
                new Client("prem-1", ApplicantTier.PREMIUM, 0),
                new Client("prem-2", ApplicantTier.PREMIUM, 0));

        List<Thread> threads = new ArrayList<>();
        for (Client client : clients) {
            Thread thread = new Thread(() -> run(queue, client), client.name());
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        List<Step> steps = List.copyOf(log);
        for (Client client : clients) {
            if (client.tier() == ApplicantTier.STANDARD) {
                assertThat(overtakesWhileWaiting(steps, client.name(), clients))
                        .as("PREMIUMs admitted ahead of %s while it waited, in %s", client.name(), steps)
                        .isLessThanOrEqualTo(MAX_OVERTAKES);
            }
        }
    }

    private static void run(PriorityAdmissionQueue queue, Client client) {
        try {
            PriorityAdmissionQueue.AdmissionPermit permit = queue.acquire(EVENT, client.tier());
            for (int i = 0; i < client.casConflicts(); i++) {
                permit = queue.releaseAndRequeue(EVENT, client.tier(), permit.overtakenCount());
            }
            queue.release(EVENT);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static int overtakesWhileWaiting(List<Step> steps, String standard, List<Client> clients) {
        int arrival = firstIndex(steps, standard, "lane.enqueue");
        int finalAdmit = lastIndex(steps, standard, "lane.admit");
        boolean waiting = true;
        int overtakes = 0;
        for (int i = arrival + 1; i < finalAdmit; i++) {
            Step step = steps.get(i);
            if (step.client().equals(standard)) {
                if (step.name().equals("lane.admit")) {
                    waiting = false;
                } else if (step.name().equals("lane.release")) {
                    waiting = true;
                }
            } else if (waiting
                    && step.name().equals("lane.admit")
                    && isPremium(step.client(), clients)
                    && firstIndex(steps, step.client(), "lane.enqueue") > arrival) {
                overtakes++;
            }
        }
        return overtakes;
    }

    private static boolean isPremium(String name, List<Client> clients) {
        return clients.stream().anyMatch(c -> c.name().equals(name) && c.tier() == ApplicantTier.PREMIUM);
    }

    private static int firstIndex(List<Step> steps, String client, String name) {
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).client().equals(client) && steps.get(i).name().equals(name)) {
                return i;
            }
        }
        throw new AssertionError(client + " never recorded " + name);
    }

    private static int lastIndex(List<Step> steps, String client, String name) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i).client().equals(client) && steps.get(i).name().equals(name)) {
                return i;
            }
        }
        throw new AssertionError(client + " never recorded " + name);
    }
}
