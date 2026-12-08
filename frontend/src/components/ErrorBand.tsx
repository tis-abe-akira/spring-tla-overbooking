import type { BackendMeta } from '../lib/overbooking';

interface ErrorBandProps {
  readonly meta: BackendMeta;
  readonly message: string;
  readonly onRetry: () => void;
}

export function ErrorBand({ meta, message, onRetry }: ErrorBandProps) {
  return (
    <article className="error-band" role="alert">
      <h2 className="error-band__title">
        {meta.label}（:{meta.port}）に接続できません
      </h2>
      <p>{message}</p>
      <p>
        バックエンドが起動しているか確認してください。起動コマンド:
      </p>
      <div>
        <code className="error-band__cmd">{meta.startCommand}</code>
      </div>
      <div>
        <button type="button" className="button button-secondary" onClick={onRetry}>
          再接続を試す
          <span className="visually-hidden">（{meta.shortLabel}）</span>
        </button>
      </div>
    </article>
  );
}
