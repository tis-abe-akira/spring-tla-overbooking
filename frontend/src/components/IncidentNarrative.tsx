import type { LabNarrative } from '../lib/narrative';
import { HelpPopover } from './HelpPopover';

export interface IncidentNarrativeProps {
  readonly narrative: LabNarrative;
  readonly isBusy: boolean;
  readonly onRetryGuarded: (requestCount: number) => void;
}

export function IncidentNarrative({
  narrative,
  isBusy,
  onRetryGuarded,
}: IncidentNarrativeProps) {
  if (narrative.phase === 'idle') {
    return null;
  }

  const { action } = narrative;

  return (
    <aside
      className={`summary-strip summary-strip--${narrative.tone}`}
      aria-label="インシデント診断"
    >
      <div className="summary-strip__main">
        <span className={`summary-strip__dot summary-strip__dot--${narrative.tone}`} aria-hidden="true" />
        <p className="summary-strip__headline">{narrative.headline}</p>
        <HelpPopover label="診断の詳細を表示" title="何が起きたか">
          <p>{narrative.diagnosis}</p>
          <div className="help-popover__chips">
            {narrative.specs.map((spec) => (
              <span key={spec} className="spec-chip">
                {spec}
              </span>
            ))}
          </div>
        </HelpPopover>
      </div>

      {action.kind === 'retry-guarded' || action.kind === 'probe-full-guarded' ? (
        <div className="summary-strip__cta">
          <button
            type="button"
            className="button button-secondary summary-strip__button"
            disabled={isBusy}
            onClick={() => onRetryGuarded(action.requestCount)}
          >
            {action.label}
          </button>
        </div>
      ) : action.badgeLabel !== null ? (
        <div className="summary-strip__cta">
          <span className="summary-strip__verified" role="status">
            {action.badgeLabel}
          </span>
        </div>
      ) : null}
    </aside>
  );
}
