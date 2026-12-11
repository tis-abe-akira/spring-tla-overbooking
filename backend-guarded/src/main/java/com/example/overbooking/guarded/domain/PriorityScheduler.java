package com.example.overbooking.guarded.domain;

import java.util.List;
import java.util.NoSuchElementException;

public final class PriorityScheduler {

    private PriorityScheduler() {}

    public record DequeuedResult<T>(T payload, ApplicantTier tier, int overtakenCount) {}

    public static <T> int nextEligibleIndex(List<QueuedRequest<T>> queue, int maxOvertakes) {
        if (queue.isEmpty()) {
            return -1;
        }
        int earliestPremium = -1;
        int earliestBlockingStandard = -1;
        for (int i = 0; i < queue.size(); i++) {
            QueuedRequest<T> entry = queue.get(i);
            if (earliestPremium == -1 && entry.tier() == ApplicantTier.PREMIUM) {
                earliestPremium = i;
            }
            if (earliestBlockingStandard == -1
                    && entry.tier() == ApplicantTier.STANDARD
                    && entry.overtakenCount() >= maxOvertakes) {
                earliestBlockingStandard = i;
            }
        }
        if (earliestPremium != -1 && (earliestBlockingStandard == -1 || earliestPremium < earliestBlockingStandard)) {
            return earliestPremium;
        }
        return 0;
    }

    public static <T> DequeuedResult<T> dequeueNext(List<QueuedRequest<T>> mutableQueue, int maxOvertakes) {
        int selectedIndex = nextEligibleIndex(mutableQueue, maxOvertakes);
        if (selectedIndex < 0) {
            throw new NoSuchElementException("Cannot dequeue from an empty queue");
        }
        QueuedRequest<T> selected = mutableQueue.remove(selectedIndex);
        for (int i = 0; i < selectedIndex; i++) {
            mutableQueue.set(i, mutableQueue.get(i).withIncrementedOvertaken());
        }
        return new DequeuedResult<>(selected.payload(), selected.tier(), selected.overtakenCount());
    }
}
