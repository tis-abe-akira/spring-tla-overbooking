package com.example.overbooking.guarded.domain;

import java.util.List;
import java.util.NoSuchElementException;

public final class PriorityScheduler {

    private PriorityScheduler() {}

    public record DequeuedResult<T>(
            T payload, ApplicantTier tier, int overtakenCount, AdmissionDecisionSnapshot decision) {}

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
        int queueDepthBefore = mutableQueue.size();
        int waitingPremiumBefore = 0;
        int waitingStandardBefore = 0;
        boolean blockingStandardWaiting = false;
        for (QueuedRequest<T> entry : mutableQueue) {
            if (entry.tier() == ApplicantTier.PREMIUM) {
                waitingPremiumBefore++;
            } else {
                waitingStandardBefore++;
                if (entry.overtakenCount() >= maxOvertakes) {
                    blockingStandardWaiting = true;
                }
            }
        }
        QueuedRequest<T> selected = mutableQueue.remove(selectedIndex);
        for (int i = 0; i < selectedIndex; i++) {
            mutableQueue.set(i, mutableQueue.get(i).withIncrementedOvertaken());
        }
        AdmissionReason reason = classifyReason(selected, selectedIndex, waitingPremiumBefore, maxOvertakes);
        AdmissionDecisionSnapshot snapshot = new AdmissionDecisionSnapshot(
                selected.tier(),
                reason,
                selectedIndex,
                queueDepthBefore,
                waitingPremiumBefore,
                waitingStandardBefore,
                blockingStandardWaiting,
                selected.overtakenCount(),
                selectedIndex,
                maxOvertakes);
        return new DequeuedResult<>(selected.payload(), selected.tier(), selected.overtakenCount(), snapshot);
    }

    private static <T> AdmissionReason classifyReason(
            QueuedRequest<T> selected, int selectedIndex, int waitingPremiumBefore, int maxOvertakes) {
        if (selected.tier() == ApplicantTier.PREMIUM) {
            return selectedIndex == 0 ? AdmissionReason.PREMIUM_AT_HEAD : AdmissionReason.PREMIUM_OVERTAKE;
        }
        if (waitingPremiumBefore == 0) {
            return AdmissionReason.STANDARD_NO_PREMIUM_WAITING;
        }
        if (selected.overtakenCount() >= maxOvertakes) {
            return AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED;
        }
        return AdmissionReason.STANDARD_AHEAD_OF_BLOCKING_STANDARD;
    }
}
