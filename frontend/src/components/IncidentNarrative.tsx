import type { LabNarrative } from '../lib/narrative';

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
  const { action } = narrative;

  return (
    <aside
      className={`narrative-strip narrative-strip--${narrative.tone}`}
      aria-label="インシデント診断"
    >
      <div className="narrative-strip__content">
        <div className="narrative-strip__meta">
          <span className="narrative-strip__eyebrow">{narrative.eyebrow}</span>
          <div className="narrative-strip__specs">
            {narrative.specs.map((spec) => (
              <span key={spec} className="spec-chip">
                {spec}
              </span>
            ))}
          </div>
        </div>
        <h2 className="narrative-strip__headline">{narrative.headline}</h2>
        <p className="narrative-strip__body">{narrative.diagnosis}</p>
      </div>

      {action.kind === 'retry-guarded' || action.kind === 'probe-full-guarded' ? (
        <div className="narrative-strip__cta">
          <button
            type="button"
            className="button button-dark narrative-strip__button"
            disabled={isBusy}
            onClick={() => onRetryGuarded(action.requestCount)}
          >
            {action.label}
          </button>
        </div>
      ) : action.badgeLabel !== null ? (
        <div className="narrative-strip__cta">
          <span className="narrative-strip__verified-badge" role="status">
            {action.badgeLabel}
          </span>
        </div>
      ) : null}
    </aside>
  );
}
