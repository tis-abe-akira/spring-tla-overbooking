import { BACKENDS, type ViewMode } from '../lib/overbooking';
import { Wordmark } from './Wordmark';

interface TopNavProps {
  readonly viewMode: ViewMode;
  readonly onChangeViewMode: (mode: ViewMode) => void;
}

const MODE_OPTIONS: readonly { readonly mode: ViewMode; readonly label: string }[] = [
  { mode: 'compare', label: '並列比較' },
  { mode: 'naive', label: BACKENDS.naive.shortLabel },
  { mode: 'guarded', label: BACKENDS.guarded.shortLabel },
];

export function TopNav({ viewMode, onChangeViewMode }: TopNavProps) {
  return (
    <header className="top-nav">
      <div className="container top-nav__inner">
        <div className="top-nav__brand-group">
          <a href="/" className="wordmark" aria-label="overbooking-lab ホーム">
            <Wordmark />
          </a>
          <div className="port-pills">
            <span className="port-pill">
              <span className="port-pill__dot port-pill__dot--naive" aria-hidden="true" />
              <span>{BACKENDS.naive.port} naive</span>
            </span>
            <span className="port-pill">
              <span className="port-pill__dot port-pill__dot--guarded" aria-hidden="true" />
              <span>{BACKENDS.guarded.port} guarded</span>
            </span>
          </div>
        </div>

        <div role="group" aria-label="表示モード切替" className="mode-switch">
          {MODE_OPTIONS.map((option) => (
            <button
              key={option.mode}
              type="button"
              className="mode-switch__button"
              aria-pressed={viewMode === option.mode}
              onClick={() => onChangeViewMode(option.mode)}
            >
              {option.label}
            </button>
          ))}
        </div>
      </div>
    </header>
  );
}
