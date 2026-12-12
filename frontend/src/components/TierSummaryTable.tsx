import { useId } from 'react';
import {
  roundMs,
  type DoubleSubmitSummary,
  type SimulationResult,
} from '../lib/overbooking';
import { ProblemDetailBox } from './ProblemDetailBox';

export interface TierSummaryTableProps {
  readonly panelLabel: string;
  readonly simulationResult: SimulationResult | null;
  readonly doubleSubmitSummary: DoubleSubmitSummary | null;
  readonly lastExperimentKind: 'simulation' | 'double-submit' | null;
}

function formatWaitMs(value: number): string {
  return `${roundMs(value).toFixed(1)}ms`;
}

export function TierSummaryTable({
  panelLabel,
  simulationResult,
  doubleSubmitSummary,
  lastExperimentKind,
}: TierSummaryTableProps) {
  const captionId = useId();
  const showDoubleSubmitCard =
    doubleSubmitSummary !== null && lastExperimentKind === 'double-submit';

  return (
    <div className="tier-summary-section">
      {showDoubleSubmitCard ? (
        <div
          className={
            doubleSubmitSummary.confirmed > 1
              ? 'double-submit-card double-submit-card--violated'
              : 'double-submit-card'
          }
          role={doubleSubmitSummary.confirmed > 1 ? 'alert' : 'status'}
        >
          <div className="double-submit-card__line numeric">
            <span className="double-submit-card__title">
              同名2並列（{doubleSubmitSummary.guestName} · {doubleSubmitSummary.tier}）
            </span>
            <span className="double-submit-card__stats">
              確定 {doubleSubmitSummary.confirmed} 件 · 重複 409 {doubleSubmitSummary.duplicates} 件
              {doubleSubmitSummary.otherConflicts > 0
                ? ` · 他 409 ${doubleSubmitSummary.otherConflicts} 件`
                : ''}
              {doubleSubmitSummary.errors > 0 ? ` · エラー ${doubleSubmitSummary.errors} 件` : ''}
            </span>
          </div>
          {doubleSubmitSummary.sampleProblem !== null ? (
            <ProblemDetailBox problem={doubleSubmitSummary.sampleProblem} />
          ) : null}
        </div>
      ) : null}

      {simulationResult === null ? (
        !showDoubleSubmitCard ? (
          <p className="tier-summary-placeholder">
            200件バースト (5:95) を実行するとランク別集計が表示されます
          </p>
        ) : null
      ) : (
        <div
          tabIndex={0}
          role="region"
          aria-labelledby={captionId}
          className="table-wrapper table-wrapper--compact"
        >
          <table className="data-table tier-summary-table">
            <caption id={captionId} className="visually-hidden">
              {panelLabel} ランク別集計（200件バースト）
            </caption>
            <thead>
              <tr>
                <th scope="col">ランク</th>
                <th scope="col" className="is-numeric">
                  申込
                </th>
                <th scope="col" className="is-numeric">
                  確定
                </th>
                <th scope="col" className="is-numeric">
                  満席 409
                </th>
                <th scope="col" className="is-numeric">
                  重複 409
                </th>
                <th scope="col" className="is-numeric">
                  平均待機
                </th>
              </tr>
            </thead>
            <tbody>
              <tr>
                <th scope="row">
                  <span className="tier-badge tier-badge--premium">PREMIUM (5%)</span>
                </th>
                <td className="numeric is-numeric">{simulationResult.premiumSummary.total}</td>
                <td className="numeric is-numeric">{simulationResult.premiumSummary.confirmed}</td>
                <td className="numeric is-numeric">
                  {simulationResult.premiumSummary.capacityRejected}
                </td>
                <td className="numeric is-numeric">
                  {simulationResult.premiumSummary.duplicateRejected}
                </td>
                <td className="numeric is-numeric">
                  {formatWaitMs(simulationResult.premiumSummary.avgWaitMs)}
                </td>
              </tr>
              <tr>
                <th scope="row">
                  <span className="tier-badge tier-badge--standard">STANDARD (95%)</span>
                </th>
                <td className="numeric is-numeric">{simulationResult.standardSummary.total}</td>
                <td className="numeric is-numeric">{simulationResult.standardSummary.confirmed}</td>
                <td className="numeric is-numeric">
                  {simulationResult.standardSummary.capacityRejected}
                </td>
                <td className="numeric is-numeric">
                  {simulationResult.standardSummary.duplicateRejected}
                </td>
                <td className="numeric is-numeric">
                  {formatWaitMs(simulationResult.standardSummary.avgWaitMs)}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
