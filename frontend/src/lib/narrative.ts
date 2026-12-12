import {
  MAX_OVERTAKES_LIMIT,
  computeOverflowCount,
  hasInvariantViolation,
  hasRemainingPremiumBuffer,
  type BackendTarget,
  type DoubleSubmitSummary,
  type EventDetail,
  type SimulationResult,
  type ViewMode,
} from './overbooking';

export type SpecFilename = 'OverbookingBug.tla' | 'OverbookingSafe.tla';

export type NarrativeAction =
  | {
      readonly kind: 'book-premium-buffer';
      readonly label: string;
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
  readonly naiveSimulation: SimulationResult | null;
  readonly guardedSimulation: SimulationResult | null;
  readonly naiveDoubleSubmit: DoubleSubmitSummary | null;
  readonly guardedDoubleSubmit: DoubleSubmitSummary | null;
}

function formatDurationMs(durationMs: number): string {
  return `${Math.round(durationMs)}ms`;
}

function isExercised(
  event: EventDetail | null,
  simulation: SimulationResult | null,
  doubleSubmit: DoubleSubmitSummary | null,
): boolean {
  if (simulation !== null || doubleSubmit !== null) {
    return true;
  }
  return event !== null && Math.max(event.reservedCount, event.actualReservationCount) > 0;
}

function formatNaiveViolations(event: EventDetail): readonly string[] {
  const parts: string[] = [];
  const overflow = computeOverflowCount(event);
  if (overflow > 0) {
    parts.push(`+${overflow} 件超過`);
  }
  if (event.duplicateGuestCount > 0) {
    parts.push(`重複 ${event.duplicateGuestCount} 名`);
  }
  if (event.bufferViolationsCount > 0) {
    parts.push(`予備枠侵入 ${event.bufferViolationsCount} 件`);
  }
  return parts;
}

function buildGuardedAction(guardedEvent: EventDetail): NarrativeAction {
  if (hasRemainingPremiumBuffer(guardedEvent)) {
    return {
      kind: 'book-premium-buffer',
      label: '予備枠へ PREMIUM 1件',
    };
  }

  const occupied = Math.max(guardedEvent.reservedCount, guardedEvent.actualReservationCount);
  if (occupied >= guardedEvent.maxAllowed && !hasInvariantViolation(guardedEvent)) {
    return {
      kind: 'none',
      badgeLabel: `上限 ${guardedEvent.maxAllowed} 到達 · 全不変条件を維持`,
    };
  }

  return {
    kind: 'none',
    badgeLabel: null,
  };
}

function buildIdleNarrative(viewMode: ViewMode): LabNarrative {
  switch (viewMode) {
    case 'naive':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · OverbookingBug',
        headline: 'TOCTOU と UNIQUE 欠落が上限・予備枠・重複不変条件を破壊する',
        diagnosis:
          'OverbookingBug.tla では参照と更新が分離され、正式枠 100 + PREMIUM 予備枠 10 = 上限 110 の制約も UNIQUE(event_id, guest_name) も持たないため、200 並列バーストや同名2並列で全不変条件が破綻します。',
        specs: ['OverbookingBug.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    case 'guarded':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · OverbookingSafe',
        headline: 'K=3 優先ゲートと CAS・UNIQUE 制約で全不変条件を死守する',
        diagnosis:
          'OverbookingSafe.tla では STANDARD を正式枠 100 までに制限し、PREMIUM のみ +10 予備枠へ通しつつ、追い越し上限 K=3・楽観ロック CAS・UNIQUE(event_id, guest_name) で 409 拒否を返します。',
        specs: ['OverbookingSafe.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    case 'compare':
      return {
        phase: 'idle',
        tone: 'neutral',
        eyebrow: 'TLA+ 検証仮説 · 並列比較',
        headline: '100+10 予備枠・K=3 優先制御・同名重複ガードの分岐を比較する',
        diagnosis:
          '200件バースト (5:95) または同名2並列を実行すると、8081 (OverbookingBug.tla) の不変条件破綻と 8082 (OverbookingSafe.tla) の厳密ガードを並べて確認できます。',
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
  simulation: SimulationResult | null,
  doubleSubmit: DoubleSubmitSummary | null,
): LabNarrative {
  const occupied = Math.max(event.reservedCount, event.actualReservationCount);

  if (target === 'naive') {
    const violationParts = formatNaiveViolations(event);
    if (violationParts.length > 0) {
      const spanText =
        simulation !== null ? `（所要 ${formatDurationMs(simulation.totalDurationMs)}）` : '';
      return {
        phase: 'single',
        target: 'naive',
        tone: 'danger',
        eyebrow: 'インシデント診断 · 8081 ガードなし',
        headline: `8081 は ${violationParts.join('・')}（${occupied} / ${event.maxAllowed}）`,
        diagnosis:
          `ガードなし（8081）は直近の実行${spanText}で ${violationParts.join('、')} を発生させました。OverbookingBug.tla の反例と同じく、ロックなしの TOCTOU 更新と UNIQUE 制約欠落により正式枠 ${event.capacity}・上限 ${event.maxAllowed}・同名重複禁止が破綻しています。`,
        specs: ['OverbookingBug.tla'],
        action: { kind: 'none', badgeLabel: null },
      };
    }

    return {
      phase: 'single',
      target: 'naive',
      tone: 'neutral',
      eyebrow: '実行サマリー · 8081 ガードなし',
      headline: `8081 は現在 ${occupied} / ${event.maxAllowed}（逐次実行では上限内）`,
      diagnosis:
        '逐次リクエストでは破綻しませんが、ロックも UNIQUE 制約も持たないため 200件バースト (5:95) や同名2並列で不変条件違反が露呈します。',
      specs: ['OverbookingBug.tla'],
      action: { kind: 'none', badgeLabel: null },
    };
  }

  const action = buildGuardedAction(event);
  if (simulation !== null) {
    const totalRejected =
      simulation.premiumSummary.capacityRejected +
      simulation.premiumSummary.duplicateRejected +
      simulation.premiumSummary.conflictRejected +
      simulation.standardSummary.capacityRejected +
      simulation.standardSummary.duplicateRejected +
      simulation.standardSummary.conflictRejected;

    return {
      phase: 'single',
      target: 'guarded',
      tone: 'safe',
      eyebrow: '不変条件検証 · 8082 ガードあり',
      headline: `8082 は ${occupied} / ${event.maxAllowed} で全不変条件を維持（最大追い越し ${simulation.maxOvertakesObserved} / ${MAX_OVERTAKES_LIMIT}）`,
      diagnosis:
        `所要 ${formatDurationMs(simulation.totalDurationMs)}・CAS リトライ ${simulation.totalCasRetries} 回で PREMIUM ${event.premiumConfirmedCount} 件・STANDARD ${event.standardConfirmedCount} 件を確定し、${totalRejected} 件を 409 で遮断しました。OverbookingSafe.tla の全不変条件（上限・予備枠・重複禁止・K=${MAX_OVERTAKES_LIMIT}）を維持しています。`,
      specs: ['OverbookingSafe.tla'],
      action,
    };
  }

  if (doubleSubmit !== null) {
    return {
      phase: 'single',
      target: 'guarded',
      tone: 'safe',
      eyebrow: '重複ガード検証 · 8082 ガードあり',
      headline: `8082 は同名2並列を ${doubleSubmit.confirmed} 件確定・重複 409 ${doubleSubmit.duplicates} 件で遮断`,
      diagnosis:
        `UNIQUE(event_id, guest_name) と前後空白の正規化により、${doubleSubmit.guestName} の同時二重送信を 1 件に抑え、2 件目を DUPLICATE_RESERVATION (409) で拒否しました。`,
      specs: ['OverbookingSafe.tla'],
      action,
    };
  }

  return {
    phase: 'single',
    target: 'guarded',
    tone: 'safe',
    eyebrow: '不変条件検証 · 8082 ガードあり',
    headline: `8082 は ${occupied} / ${event.maxAllowed} で全不変条件を維持（v${event.version}）`,
    diagnosis:
      `PREMIUM ${event.premiumConfirmedCount} 件・STANDARD ${event.standardConfirmedCount} 件が確定し、重複 0 名・予備枠侵入 0 件を維持しています。`,
    specs: ['OverbookingSafe.tla'],
    action,
  };
}

export function buildLabNarrative(input: LabNarrativeInput): LabNarrative {
  if (input.viewMode === 'naive') {
    if (
      input.naiveEvent === null ||
      !isExercised(input.naiveEvent, input.naiveSimulation, input.naiveDoubleSubmit)
    ) {
      return buildIdleNarrative('naive');
    }
    return buildSingleTargetNarrative(
      'naive',
      input.naiveEvent,
      input.naiveSimulation,
      input.naiveDoubleSubmit,
    );
  }

  if (input.viewMode === 'guarded') {
    if (
      input.guardedEvent === null ||
      !isExercised(input.guardedEvent, input.guardedSimulation, input.guardedDoubleSubmit)
    ) {
      return buildIdleNarrative('guarded');
    }
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedSimulation,
      input.guardedDoubleSubmit,
    );
  }

  const naiveExercised = isExercised(
    input.naiveEvent,
    input.naiveSimulation,
    input.naiveDoubleSubmit,
  );
  const guardedExercised = isExercised(
    input.guardedEvent,
    input.guardedSimulation,
    input.guardedDoubleSubmit,
  );

  if (!naiveExercised && !guardedExercised) {
    return buildIdleNarrative('compare');
  }

  if (naiveExercised && !guardedExercised && input.naiveEvent !== null) {
    return buildSingleTargetNarrative(
      'naive',
      input.naiveEvent,
      input.naiveSimulation,
      input.naiveDoubleSubmit,
    );
  }

  if (!naiveExercised && guardedExercised && input.guardedEvent !== null) {
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedSimulation,
      input.guardedDoubleSubmit,
    );
  }

  if (input.naiveEvent !== null && input.guardedEvent !== null) {
    const naiveViolations = formatNaiveViolations(input.naiveEvent);
    const guardedViolated = hasInvariantViolation(input.guardedEvent);
    const guardedOccupied = Math.max(
      input.guardedEvent.reservedCount,
      input.guardedEvent.actualReservationCount,
    );

    if (naiveViolations.length > 0 && !guardedViolated) {
      const headline = `8081 は ${naiveViolations.join('・')} · 8082 は ${guardedOccupied} / ${input.guardedEvent.maxAllowed} で全不変条件を維持`;
      const naiveSpan =
        input.naiveSimulation !== null
          ? `（所要 ${formatDurationMs(input.naiveSimulation.totalDurationMs)}）`
          : '';
      const guardedDetail =
        input.guardedSimulation !== null
          ? `所要 ${formatDurationMs(input.guardedSimulation.totalDurationMs)}・最大追い越し ${input.guardedSimulation.maxOvertakesObserved} / ${MAX_OVERTAKES_LIMIT}・CAS リトライ ${input.guardedSimulation.totalCasRetries} 回で PREMIUM ${input.guardedEvent.premiumConfirmedCount} 件・STANDARD ${input.guardedEvent.standardConfirmedCount} 件を安全に確定しました。`
          : input.guardedDoubleSubmit !== null
            ? `同名2並列を ${input.guardedDoubleSubmit.confirmed} 件確定・重複 409 ${input.guardedDoubleSubmit.duplicates} 件で遮断しました。`
            : `重複 0 名・予備枠侵入 0 件のまま v${input.guardedEvent.version} を維持しています。`;

      return {
        phase: 'diverged',
        tone: 'diverged',
        eyebrow: '並列比較診断 · 分岐を確認',
        headline,
        diagnosis: `ガードなし（8081）は${naiveSpan} ${naiveViolations.join('、')} を発生させた一方、ガードあり（8082）は ${guardedDetail}`,
        specs: ['OverbookingBug.tla', 'OverbookingSafe.tla'],
        action: buildGuardedAction(input.guardedEvent),
      };
    }

    if (input.guardedSimulation !== null || input.guardedDoubleSubmit !== null) {
      return buildSingleTargetNarrative(
        'guarded',
        input.guardedEvent,
        input.guardedSimulation,
        input.guardedDoubleSubmit,
      );
    }

    return buildSingleTargetNarrative(
      'naive',
      input.naiveEvent,
      input.naiveSimulation,
      input.naiveDoubleSubmit,
    );
  }

  if (input.naiveEvent !== null) {
    return buildSingleTargetNarrative(
      'naive',
      input.naiveEvent,
      input.naiveSimulation,
      input.naiveDoubleSubmit,
    );
  }

  if (input.guardedEvent !== null) {
    return buildSingleTargetNarrative(
      'guarded',
      input.guardedEvent,
      input.guardedSimulation,
      input.guardedDoubleSubmit,
    );
  }

  return buildIdleNarrative('compare');
}
