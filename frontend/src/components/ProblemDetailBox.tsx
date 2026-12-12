import type { ProblemDetailInfo } from '../lib/overbooking';

export interface ProblemDetailBoxProps {
  readonly problem: ProblemDetailInfo;
}

export function ProblemDetailBox({ problem }: ProblemDetailBoxProps) {
  return (
    <div className="problem-box">
      <div className="problem-box__header">
        <span>RFC 9457 ProblemDetail</span>
        <span className="numeric">HTTP {problem.status}</span>
      </div>
      <dl className="problem-box__meta">
        <div className="problem-box__row">
          <dt className="problem-box__key">errorCode</dt>
          <dd className="problem-box__value">{problem.errorCode ?? '—'}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">messageKey</dt>
          <dd className="problem-box__value">{problem.messageKey ?? '—'}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">type</dt>
          <dd className="problem-box__value">{problem.type}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">title</dt>
          <dd className="problem-box__value">{problem.title}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">detail</dt>
          <dd className="problem-box__value">{problem.detail}</dd>
        </div>
      </dl>
    </div>
  );
}
