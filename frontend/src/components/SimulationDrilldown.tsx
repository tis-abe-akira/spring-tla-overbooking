import { useId, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import {
  computeOverflowCount,
  findBufferViolatingReservations,
  findDuplicateGuests,
  formatTimestamp,
  groupRejectionBreakdown,
  roundMs,
  type ApplicantTier,
  type EventDetail,
  type SimulationResult,
} from '../lib/overbooking';

export interface SimulationDrilldownProps {
  readonly panelLabel: string;
  readonly event: EventDetail;
  readonly simulationResult: SimulationResult | null;
}

type DrilldownTabId = 'violations' | 'overtakes' | 'rejections' | 'search';
type TierFilter = 'ALL' | ApplicantTier;

const TABS: readonly { readonly id: DrilldownTabId; readonly label: string }[] = [
  { id: 'violations', label: '違反ケース' },
  { id: 'overtakes', label: '優先追い越し' },
  { id: 'rejections', label: '409 拒否内訳' },
  { id: 'search', label: '全件検索' },
];

const MAX_OVERTAKE_ROWS = 30;
const MAX_SEARCH_ROWS = 50;

export function SimulationDrilldown({
  panelLabel,
  event,
  simulationResult,
}: SimulationDrilldownProps) {
  const [activeTab, setActiveTab] = useState<DrilldownTabId>('violations');
  const [searchQuery, setSearchQuery] = useState('');
  const [tierFilter, setTierFilter] = useState<TierFilter>('ALL');

  const idPrefix = useId();
  const tabRefs = useRef<Partial<Record<DrilldownTabId, HTMLButtonElement | null>>>({});

  const overflowCount = computeOverflowCount(event);
  const duplicateGuests = useMemo(
    () => findDuplicateGuests(event.reservations),
    [event.reservations],
  );
  const bufferViolations = useMemo(() => findBufferViolatingReservations(event), [event]);
  const totalViolationBadge =
    overflowCount + event.duplicateGuestCount + event.bufferViolationsCount;

  const overtakeRows = useMemo(() => {
    if (simulationResult === null) {
      return [];
    }
    return simulationResult.attempts
      .filter((attempt) => attempt.overtakenCount > 0 || attempt.casRetries > 0)
      .sort(
        (a, b) =>
          b.overtakenCount - a.overtakenCount ||
          b.casRetries - a.casRetries ||
          a.requestIndex - b.requestIndex,
      );
  }, [simulationResult]);

  const rejectionRows = useMemo(() => {
    if (simulationResult === null) {
      return [];
    }
    return groupRejectionBreakdown(simulationResult.attempts);
  }, [simulationResult]);

  const searchResults = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    if (simulationResult !== null) {
      const filtered = simulationResult.attempts.filter((attempt) => {
        if (tierFilter !== 'ALL' && attempt.tier !== tierFilter) {
          return false;
        }
        if (query.length > 0 && !attempt.guestName.toLowerCase().includes(query)) {
          return false;
        }
        return true;
      });
      return {
        source: 'attempts' as const,
        totalCount: filtered.length,
        rows: filtered.slice(0, MAX_SEARCH_ROWS),
      };
    }

    const filtered = event.reservations.filter((reservation) => {
      if (tierFilter !== 'ALL' && reservation.tier !== tierFilter) {
        return false;
      }
      if (query.length > 0 && !reservation.guestName.toLowerCase().includes(query)) {
        return false;
      }
      return true;
    });
    return {
      source: 'reservations' as const,
      totalCount: filtered.length,
      rows: filtered.slice(0, MAX_SEARCH_ROWS),
    };
  }, [event.reservations, searchQuery, simulationResult, tierFilter]);

  function handleTabKeyDown(eventKey: KeyboardEvent<HTMLDivElement>) {
    const currentIndex = TABS.findIndex((tab) => tab.id === activeTab);
    if (currentIndex < 0) {
      return;
    }

    let nextIndex = currentIndex;
    switch (eventKey.key) {
      case 'ArrowRight':
        nextIndex = (currentIndex + 1) % TABS.length;
        break;
      case 'ArrowLeft':
        nextIndex = (currentIndex - 1 + TABS.length) % TABS.length;
        break;
      case 'Home':
        nextIndex = 0;
        break;
      case 'End':
        nextIndex = TABS.length - 1;
        break;
      default:
        return;
    }

    eventKey.preventDefault();
    const nextTab = TABS[nextIndex];
    if (nextTab !== undefined) {
      setActiveTab(nextTab.id);
      tabRefs.current[nextTab.id]?.focus();
    }
  }

  const tabId = (id: DrilldownTabId) => `${idPrefix}-tab-${id}`;
  const searchInputId = `${idPrefix}-search-input`;
  const overtakeCaptionId = `${idPrefix}-overtake-caption`;
  const rejectionCaptionId = `${idPrefix}-rejection-caption`;
  const searchCaptionId = `${idPrefix}-search-caption`;

  return (
    <details className="panel-drawer">
      <summary className="panel-drawer__summary">
        <span className="panel-drawer__label-group">
          <span className="panel-drawer__label">
            詳細ドリルダウン（違反・追い越し・409 内訳・全件検索）
          </span>
          {totalViolationBadge > 0 ? (
            <span className="panel-drawer__badge numeric">違反 {totalViolationBadge}</span>
          ) : null}
        </span>
        <span className="panel-drawer__chevron" aria-hidden="true">
          ▾
        </span>
      </summary>

      <div className="panel-drawer__body">
        <div
          className="drilldown-tablist"
          role="tablist"
          aria-label={`${panelLabel} 詳細ドリルダウンタブ`}
          onKeyDown={handleTabKeyDown}
        >
          {TABS.map((tab) => {
            const isSelected = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                ref={(node) => {
                  tabRefs.current[tab.id] = node;
                }}
                id={tabId(tab.id)}
                type="button"
                role="tab"
                className="drilldown-tab"
                aria-selected={isSelected}
                tabIndex={isSelected ? 0 : -1}
                onClick={() => setActiveTab(tab.id)}
              >
                {tab.label}
              </button>
            );
          })}
        </div>

        <div
          role="tabpanel"
          aria-labelledby={tabId('violations')}
          hidden={activeTab !== 'violations'}
          tabIndex={activeTab === 'violations' ? 0 : undefined}
          className="drilldown-panel"
        >
          {activeTab === 'violations' ? (
            <div className="drilldown-panel__content">
              {totalViolationBadge === 0 &&
              duplicateGuests.length === 0 &&
              bufferViolations.length === 0 ? (
                <p className="empty-state">不変条件違反は 0 件です</p>
              ) : (
                <div className="violation-groups">
                  {overflowCount > 0 ? (
                    <div className="violation-callout numeric">
                      上限超過: 上限 {event.maxAllowed} 件に対し +{overflowCount} 件オーバーブッキング
                    </div>
                  ) : null}

                  {event.duplicateGuestCount > 0 && duplicateGuests.length === 0 ? (
                    <div className="violation-callout numeric">
                      同名重複: {event.duplicateGuestCount} 名の重複が検出されています
                    </div>
                  ) : null}

                  {duplicateGuests.length > 0 ? (
                    <section className="violation-block" aria-label="重複ゲスト一覧">
                      <h3 className="violation-block__title numeric">
                        同名重複（{duplicateGuests.length} 名）
                      </h3>
                      <ul className="violation-list">
                        {duplicateGuests.slice(0, 20).map((group) => (
                          <li key={group.guestName} className="violation-list__item">
                            <span className="violation-list__name">{group.guestName}</span>
                            <span className="violation-list__meta numeric">
                              {group.count} 件確定（{group.tiers.join(' / ')}）
                            </span>
                          </li>
                        ))}
                      </ul>
                    </section>
                  ) : null}

                  {event.bufferViolationsCount > 0 && bufferViolations.length === 0 ? (
                    <div className="violation-callout numeric">
                      予備枠侵入: STANDARD が {event.bufferViolationsCount} 件予備枠へ確定しています
                    </div>
                  ) : null}

                  {bufferViolations.length > 0 ? (
                    <section className="violation-block" aria-label="予備枠侵入一覧">
                      <h3 className="violation-block__title numeric">
                        STANDARD の予備枠侵入（{bufferViolations.length} 件）
                      </h3>
                      <ul className="violation-list">
                        {bufferViolations.slice(0, 20).map((entry) => (
                          <li key={entry.reservation.id} className="violation-list__item">
                            <span className="violation-list__name">
                              <span className="numeric">#{entry.slotIndex}</span>{' '}
                              {entry.reservation.guestName}
                            </span>
                            <span className="tier-badge tier-badge--standard">STANDARD</span>
                          </li>
                        ))}
                      </ul>
                      {bufferViolations.length > 20 ? (
                        <p className="drilldown-note numeric">
                          先頭 20 件を表示 / 全 {bufferViolations.length} 件
                        </p>
                      ) : null}
                    </section>
                  ) : null}
                </div>
              )}
            </div>
          ) : null}
        </div>

        <div
          role="tabpanel"
          aria-labelledby={tabId('overtakes')}
          hidden={activeTab !== 'overtakes'}
          tabIndex={activeTab === 'overtakes' ? 0 : undefined}
          className="drilldown-panel"
        >
          {activeTab === 'overtakes' ? (
            <div className="drilldown-panel__content">
              {overtakeRows.length === 0 ? (
                <p className="empty-state">追い越し・CAS再試行の記録はありません</p>
              ) : (
                <>
                  <div
                    tabIndex={0}
                    role="region"
                    aria-labelledby={overtakeCaptionId}
                    className="table-wrapper"
                  >
                    <table className="data-table">
                      <caption id={overtakeCaptionId}>
                        優先追い越し・CAS再試行一覧（上位{' '}
                        {Math.min(overtakeRows.length, MAX_OVERTAKE_ROWS)} / 全{' '}
                        {overtakeRows.length} 件）
                      </caption>
                      <thead>
                        <tr>
                          <th scope="col">#</th>
                          <th scope="col">ゲスト名</th>
                          <th scope="col">ランク</th>
                          <th scope="col">結果</th>
                          <th scope="col" className="is-numeric">
                            追い越し
                          </th>
                          <th scope="col" className="is-numeric">
                            CAS再試行
                          </th>
                          <th scope="col" className="is-numeric">
                            待機ms
                          </th>
                        </tr>
                      </thead>
                      <tbody>
                        {overtakeRows.slice(0, MAX_OVERTAKE_ROWS).map((attempt) => (
                          <tr key={attempt.requestIndex}>
                            <td className="numeric">#{attempt.requestIndex}</td>
                            <td>{attempt.guestName}</td>
                            <td>
                              <span
                                className={
                                  attempt.tier === 'PREMIUM'
                                    ? 'tier-badge tier-badge--premium'
                                    : 'tier-badge tier-badge--standard'
                                }
                              >
                                {attempt.tier}
                              </span>
                            </td>
                            <td>
                              <span className={`outcome-badge outcome-badge--${attempt.outcome.toLowerCase()}`}>
                                {attempt.outcome}
                              </span>
                            </td>
                            <td className="numeric is-numeric">{attempt.overtakenCount}</td>
                            <td className="numeric is-numeric">{attempt.casRetries}</td>
                            <td className="numeric is-numeric">{roundMs(attempt.queueWaitMs)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  {overtakeRows.length > MAX_OVERTAKE_ROWS ? (
                    <p className="drilldown-note numeric">
                      上位 {MAX_OVERTAKE_ROWS} 件を表示 / 全 {overtakeRows.length} 件
                    </p>
                  ) : null}
                </>
              )}
            </div>
          ) : null}
        </div>

        <div
          role="tabpanel"
          aria-labelledby={tabId('rejections')}
          hidden={activeTab !== 'rejections'}
          tabIndex={activeTab === 'rejections' ? 0 : undefined}
          className="drilldown-panel"
        >
          {activeTab === 'rejections' ? (
            <div className="drilldown-panel__content">
              {rejectionRows.length === 0 ? (
                <p className="empty-state">409 拒否は 0 件です</p>
              ) : (
                <div
                  tabIndex={0}
                  role="region"
                  aria-labelledby={rejectionCaptionId}
                  className="table-wrapper"
                >
                  <table className="data-table">
                    <caption id={rejectionCaptionId}>409 拒否内訳（errorCode 別）</caption>
                    <thead>
                      <tr>
                        <th scope="col">errorCode</th>
                        <th scope="col" className="is-numeric">
                          件数
                        </th>
                        <th scope="col">詳細サンプル</th>
                      </tr>
                    </thead>
                    <tbody>
                      {rejectionRows.map((row) => (
                        <tr key={row.code}>
                          <td className="numeric">{row.code}</td>
                          <td className="numeric is-numeric">{row.count}</td>
                          <td className="table-cell--wrap">{row.sampleDetail ?? '—'}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          ) : null}
        </div>

        <div
          role="tabpanel"
          aria-labelledby={tabId('search')}
          hidden={activeTab !== 'search'}
          tabIndex={activeTab === 'search' ? 0 : undefined}
          className="drilldown-panel"
        >
          {activeTab === 'search' ? (
            <div className="drilldown-panel__content">
              <div className="drilldown-controls">
                <label htmlFor={searchInputId} className="visually-hidden">
                  ゲスト名で検索（{panelLabel}）
                </label>
                <input
                  id={searchInputId}
                  type="search"
                  className="text-input drilldown-search-input"
                  value={searchQuery}
                  onChange={(changeEvent) => setSearchQuery(changeEvent.target.value)}
                  placeholder="ゲスト名で検索…"
                />
                <div role="group" aria-label="ランク絞り込み" className="tier-filter-group">
                  {(
                    [
                      { value: 'ALL', label: 'すべて' },
                      { value: 'PREMIUM', label: 'PREMIUM' },
                      { value: 'STANDARD', label: 'STANDARD' },
                    ] as const
                  ).map((option) => (
                    <button
                      key={option.value}
                      type="button"
                      className="filter-pill"
                      aria-pressed={tierFilter === option.value}
                      onClick={() => setTierFilter(option.value)}
                    >
                      {option.label}
                    </button>
                  ))}
                </div>
              </div>

              <p className="drilldown-note numeric">
                表示 {searchResults.rows.length} / 全 {searchResults.totalCount} 件
              </p>

              <div
                tabIndex={0}
                role="region"
                aria-labelledby={searchCaptionId}
                className="table-wrapper"
              >
                {searchResults.source === 'attempts' ? (
                  <table className="data-table">
                    <caption id={searchCaptionId} className="visually-hidden">
                      全件検索結果（{panelLabel}）
                    </caption>
                    <thead>
                      <tr>
                        <th scope="col">#</th>
                        <th scope="col">ゲスト名</th>
                        <th scope="col">ランク</th>
                        <th scope="col">結果</th>
                        <th scope="col" className="is-numeric">
                          HTTP
                        </th>
                        <th scope="col" className="is-numeric">
                          所要ms
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {searchResults.rows.length === 0 ? (
                        <tr>
                          <td colSpan={6} className="empty-state">
                            一致するレコードはありません
                          </td>
                        </tr>
                      ) : (
                        searchResults.rows.map((attempt) => (
                          <tr key={attempt.requestIndex}>
                            <td className="numeric">#{attempt.requestIndex}</td>
                            <td>{attempt.guestName}</td>
                            <td>
                              <span
                                className={
                                  attempt.tier === 'PREMIUM'
                                    ? 'tier-badge tier-badge--premium'
                                    : 'tier-badge tier-badge--standard'
                                }
                              >
                                {attempt.tier}
                              </span>
                            </td>
                            <td>
                              <span
                                className={`outcome-badge outcome-badge--${attempt.outcome.toLowerCase()}`}
                              >
                                {attempt.outcome}
                              </span>
                            </td>
                            <td className="numeric is-numeric">{attempt.httpStatus}</td>
                            <td className="numeric is-numeric">{roundMs(attempt.durationMs)}</td>
                          </tr>
                        ))
                      )}
                    </tbody>
                  </table>
                ) : (
                  <table className="data-table">
                    <caption id={searchCaptionId} className="visually-hidden">
                      確定済み予約検索結果（{panelLabel}）
                    </caption>
                    <thead>
                      <tr>
                        <th scope="col">ID</th>
                        <th scope="col">ゲスト名</th>
                        <th scope="col">ランク</th>
                        <th scope="col">予約時刻</th>
                      </tr>
                    </thead>
                    <tbody>
                      {searchResults.rows.length === 0 ? (
                        <tr>
                          <td colSpan={4} className="empty-state">
                            一致する予約はありません
                          </td>
                        </tr>
                      ) : (
                        searchResults.rows.map((reservation) => (
                          <tr key={reservation.id}>
                            <td className="numeric">#{reservation.id}</td>
                            <td>{reservation.guestName}</td>
                            <td>
                              <span
                                className={
                                  reservation.tier === 'PREMIUM'
                                    ? 'tier-badge tier-badge--premium'
                                    : 'tier-badge tier-badge--standard'
                                }
                              >
                                {reservation.tier}
                              </span>
                            </td>
                            <td className="numeric">{formatTimestamp(reservation.createdAt)}</td>
                          </tr>
                        ))
                      )}
                    </tbody>
                  </table>
                )}
              </div>
            </div>
          ) : null}
        </div>
      </div>
    </details>
  );
}
