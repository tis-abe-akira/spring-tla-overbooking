import {
  computeOverflowCount,
  deriveEventStatus,
  type BackendTarget,
  type BurstSummary,
  type EventDetail,
  type ViewMode,
} from './overbooking';

export type SpecFilename = 'OverbookingBug.tla' | 'OverbookingSafe.tla';

export type NarrativeAction =
  | {
      readonly kind: 'retry-guarded';
      readonly label: string;
      readonly requestCount: number;
    }
  | {
      readonly kind: 'probe-full-guarded';
      readonly label: string;
      readonly requestCount: number;
    }
  | {
      readonly kind: 'none';
      readonly badgeLabel: string | null;
    };

export type LabNarrative =
  | {
      readonly phase: 'idle';
      readonly tone: 'neutral';
      readonly eyebrow: string;
      readonly headline: string;
      readonly diagnosis: string;
      readonly specs: readonly SpecFilename[];
      readonly action: NarrativeAction;
    }
  | {
      readonly phase: 'diverged';
      readonly tone: 'diverged';
      readonly eyebrow: string;
      readonly headline: string;
      readonly diagnosis: string;
      readonly specs: readonly SpecFilename[];
      readonly action: NarrativeAction;
    }
  | {
      readonly phase: 'single';
      readonly target: BackendTarget;
      readonly tone: 'danger' | 'safe' | 'neutral';
      readonly eyebrow: string;
      readonly headline: string;
      readonly diagnosis: string;
      readonly specs: readonly SpecFilename[];
      readonly action: NarrativeAction;
    };

export interface LabNarrativeInput {
  readonly viewMode: ViewMode;
  readonly naiveEvent: EventDetail | null;
  readonly guardedEvent: EventDetail | null;
  readonly naiveBurst: BurstSummary | null;
  readonly guardedBurst: BurstSummary | null;
  readonly guardedObservedCapacityConflict?: boolean;
}

function formatDurationMs(durationMs: number): string {
  return `${Math.round(durationMs)}ms`;
}

function isExercised(event: EventDetail | null, burst: BurstSummary | null): boolean {
  if (burst !== null) {
    return true;
  }
  return event !== null && Math.max(event.reservedCount, event.actualReservationCount) > 0;
}

function buildGuardedAction(
  guardedEvent: EventDetail,
  guardedBurst: BurstSummary | null,
  observedCapacityConflict: boolean,
): NarrativeAction {
  const occupied = Math.max(guardedEvent.reservedCount, guardedEvent.actualReservationCount);
  const remaining = Math.max(guardedEvent.maxAllowed - occupied, 0);

  if (remaining > 0) {
    return {
      kind: 'retry-guarded',
      label: '8082 をリトライで埋める',
      requestCount: Math.max(remaining + 3, 4),
    };
  }

  const sawCapacityConflict =
    observedCapacityConflict || (guardedBurst !== null && guardedBurst.capacityConflicts > 0);
  if (sawCapacityConflict) {
    return {
      kind: 'none',
      badgeLabel: '2 種の 409 ガード確認済み',
    };
  }

  return {
    kind: 'probe-full-guarded',
    label: '満席 409 を確認',
    requestCount: 3,
  };
}

function buildIdleNarrative(viewMode: ViewMode): LabNarrative {
  switch (viewMode) {
    case 'naive':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · OverbookingBug',
        headline: '50ms の TOCTOU 窓が上限チェックを無力化する',
        diagnosis:
          'OverbookingBug.tla では CheckCapacity と CommitReservation が別アクションに分離されており、同時到着した要求が同じ残枠を参照して上限 6 を突き抜けます。同時10件アタックで不変条件 WithinAllowedLimit の破綻を再現できます。',
        specs: ['OverbookingBug.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    case 'guarded':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · OverbookingSafe',
        headline: 'ReadEvent → CheckAndCommit の CAS 更新で上限を死守する',
        diagnosis:
          'OverbookingSafe.tla では version と reserved_count < maxAllowed を 1 つの条件付き UPDATE に閉じ込め、競合した要求を OPTIMISTIC_LOCK_CONFLICT (409) または EVENT_CAPACITY_EXCEEDED (409) で拒否します。',
        specs: ['OverbookingSafe.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    case 'compare':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · 並列比較',
        headline: 'CheckCapacity ≠ CommitReservation と CAS 原子更新の分岐を比較する',
        diagnosis:
          'OverbookingBug.tla（8081）は参照と更新の 50ms 窓で同時要求が上限 6 をすり抜ける一方、OverbookingSafe.tla（8082）は ReadEvent → CheckAndCommit の CAS で WithinAllowedLimit を維持します。',
        specs: ['OverbookingBug.tla', 'OverbookingSafe.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    default: {
      const _exhaustive: never = viewMode;
      return _exhaustive;
    }
  }
}

function buildSingleTargetNarrative(
  target: BackendTarget,
  event: EventDetail,
  burst: BurstSummary | null,
  observedCapacityConflict: boolean,
): LabNarrative {
  const status = deriveEventStatus(event);
  const occupied = Math.max(event.reservedCount, event.actualReservationCount);
  const overflow = computeOverflowCount(event);

  if (target === 'naive') {
    if (status === 'overbooked') {
      const spanText = burst !== null ? `（所要 ${formatDurationMs(burst.totalDurationMs)}）` : '';
      const confirmedCount = burst?.confirmed ?? occupied;
      return {
        phase: 'single',
        target: 'naive',
        tone: 'danger',
        eyebrow: 'インシデント診断 · 8081 ガードなし',
        headline: `8081 は上限 ${event.maxAllowed} を +${overflow} 件超過`,
        diagnosis:
          `直近の実行${spanText}で ${confirmedCount} 件が確定し、DB実件数 ${event.actualReservationCount} 件・v${event.version} のまま上限 ${event.maxAllowed} を突破しました。OverbookingBug.tla の反例と同じく、CheckCapacity と CommitReservation の 50ms 窓で同時要求が同じ空き枠を参照しています。`,
        specs: ['OverbookingBug.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    }

    const conflictText =
      burst !== null && burst.conflicts > 0
        ? `（409 拒否 ${burst.conflicts} 件）`
        : '';
    return {
      phase: 'single',
      target: 'naive',
      tone: 'neutral',
      eyebrow: '実行サマリー · 8081 ガードなし',
      headline: `8081 は現在 ${occupied} / ${event.maxAllowed}（逐次実行では上限内）`,
      diagnosis:
        `逐次リクエスト${conflictText}では上限チェックが順に働くため超過しませんが、ロックを持たないため同時到着には無防備です。同時10件アタックを送ると 50ms の TOCTOU 窓による上限超過を確認できます。`,
      specs: ['OverbookingBug.tla'],
      action: { kind: 'none', badgeLabel: null },
    };
  }

  const lockConflicts = burst?.lockConflicts ?? 0;
  const capacityConflicts = burst?.capacityConflicts ?? 0;
  const spanText = burst !== null ? `（所要 ${formatDurationMs(burst.totalDurationMs)}）` : '';
  const action = buildGuardedAction(event, burst, observedCapacityConflict);

  if (status === 'full') {
    return {
      phase: 'single',
      target: 'guarded',
      tone: 'safe',
      eyebrow: '不変条件検証 · 8082 ガードあり',
      headline: `8082 は上限 ${event.maxAllowed} で停止（v0 → v${event.version}・超過ゼロ）`,
      diagnosis:
        `CAS 更新により ${occupied} / ${event.maxAllowed} 件（v0 → v${event.version}）で確定し${spanText}、OPTIMISTIC_LOCK_CONFLICT ${lockConflicts} 件・EVENT_CAPACITY_EXCEEDED ${capacityConflicts} 件を RFC 9457 (409) で拒否しました。OverbookingSafe.tla の WithinAllowedLimit を維持しています。`,
      specs: ['OverbookingSafe.tla'],
      action,
    };
  }

  return {
    phase: 'single',
    target: 'guarded',
    tone: 'safe',
    eyebrow: '不変条件検証 · 8082 ガードあり',
    headline: `8082 は ${occupied} / ${event.maxAllowed} で上限維持（v0 → v${event.version}）`,
    diagnosis:
      `同時要求の衝突で OPTIMISTIC_LOCK_CONFLICT が ${lockConflicts} 件、EVENT_CAPACITY_EXCEEDED が ${capacityConflicts} 件発生し${spanText}、Version は v0 → v${event.version} へ進みました。残り ${event.maxAllowed - occupied} 枠を埋めるリトライ波を送ると、満席ガード（EVENT_CAPACITY_EXCEEDED）の発動まで確認できます。`,
    specs: ['OverbookingSafe.tla'],
    action,
  };
}

export function buildLabNarrative(input: LabNarrativeInput): LabNarrative {
  const observedCapacityConflict = input.guardedObservedCapacityConflict ?? false;

  if (input.viewMode === 'naive') {
    if (input.naiveEvent === null || !isExercised(input.naiveEvent, input.naiveBurst)) {
      return buildIdleNarrative('naive');
    }
    return buildSingleTargetNarrative('naive', input.naiveEvent, input.naiveBurst, false);
  }

  if (input.viewMode === 'guarded') {
    if (input.guardedEvent === null || !isExercised(input.guardedEvent, input.guardedBurst)) {
      return buildIdleNarrative('guarded');
    }
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedBurst,
      observedCapacityConflict,
    );
  }

  const naiveExercised = isExercised(input.naiveEvent, input.naiveBurst);
  const guardedExercised = isExercised(input.guardedEvent, input.guardedBurst);

  if (!naiveExercised && !guardedExercised) {
    return buildIdleNarrative('compare');
  }

  if (naiveExercised && !guardedExercised && input.naiveEvent !== null) {
    return buildSingleTargetNarrative('naive', input.naiveEvent, input.naiveBurst, false);
  }

  if (!naiveExercised && guardedExercised && input.guardedEvent !== null) {
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedBurst,
      observedCapacityConflict,
    );
  }

  if (input.naiveEvent !== null && input.guardedEvent !== null) {
    const naiveStatus = deriveEventStatus(input.naiveEvent);
    const guardedStatus = deriveEventStatus(input.guardedEvent);

    if (naiveStatus === 'overbooked' && guardedStatus !== 'overbooked') {
      const overflow = computeOverflowCount(input.naiveEvent);
      const naiveConfirmed = input.naiveBurst?.confirmed ?? input.naiveEvent.reservedCount;
      const naiveSpan =
        input.naiveBurst !== null
          ? `${formatDurationMs(input.naiveBurst.totalDurationMs)} 以内に `
          : '';
      const guardedClause =
        input.guardedBurst !== null
          ? `CAS で v0 → v${input.guardedEvent.version} と更新しつつ OPTIMISTIC_LOCK_CONFLICT ${input.guardedBurst.lockConflicts} 件・EVENT_CAPACITY_EXCEEDED ${input.guardedBurst.capacityConflicts} 件を 409 で遮断し、上限内に抑えています。`
          : `CAS で v0 → v${input.guardedEvent.version} と更新し、上限内に抑えています。`;
      const guardedOccupied = Math.max(
        input.guardedEvent.reservedCount,
        input.guardedEvent.actualReservationCount,
      );

      return {
        phase: 'diverged',
        tone: 'diverged',
        eyebrow: '並列比較診断 · 分岐を確認',
        headline: `8081 は +${overflow} 件超過 · 8082 は ${guardedOccupied} / ${input.guardedEvent.maxAllowed} で上限維持`,
        diagnosis:
          `ガードなし（8081）は ${naiveSpan}${naiveConfirmed} 件すべてを確定し上限 ${input.naiveEvent.maxAllowed} 件を ${overflow} 件超過しました。ガードあり（8082）は ${guardedClause}`,
        specs: ['OverbookingBug.tla', 'OverbookingSafe.tla'],
        action: buildGuardedAction(
          input.guardedEvent,
          input.guardedBurst,
          observedCapacityConflict,
        ),
      };
    }

    if (input.guardedBurst !== null) {
      return buildSingleTargetNarrative(
        'guarded',
        input.guardedEvent,
        input.guardedBurst,
        observedCapacityConflict,
      );
    }

    return buildSingleTargetNarrative('naive', input.naiveEvent, input.naiveBurst, false);
  }

  if (input.naiveEvent !== null) {
    return buildSingleTargetNarrative('naive', input.naiveEvent, input.naiveBurst, false);
  }

  if (input.guardedEvent !== null) {
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedBurst,
      observedCapacityConflict,
    );
  }

  return buildIdleNarrative('compare');
}
