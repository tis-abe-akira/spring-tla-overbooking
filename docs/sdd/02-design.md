# 設計書 (02-design.md)

## 1. 設計方針

本設計はシステム境界での厳格なバリデーションと、内部ドメイン・並行制御の単純明快な分離を軸とする。

1. **境界規律 (Boundary Discipline)**: HTTP コントローラ境界で Bean Validation、JSON パースエラー、パス変数型不一致を捕捉し、`guestName` の `trim()` 正規化および `tier` の既定値適用 (`STANDARD`) を行った上でサービス層へ渡す。
2. **待機と永続化の分離**: `AdmissionQueue` はインメモリのスレッド待機と順序制御だけを担当し、DB 接続・トランザクションは一切持たない。
3. **ドメインルールの単一箇所集約**: ティア別の予約可否判定と上限値 (`capacity` vs `maxAllowed`) の計算はドメインモデル (`ReservationTier` / `EventCapacityPolicy`) に集約し、条件分岐の散在を防ぐ。

## 2. コンポーネント構成

```text
[REST Controller] (入力検証 / RFC 9457 ProblemDetail 変換)
       │
       ▼
[ReservationService] (AdmissionQueue 取得 -> 楽観ロックリトライループ)
       │
       ├─► [AdmissionQueue] (K = 3 飢餓防止付き優先入場ゲート, M = 4 同時実行許可)
       │
       └─► [ReservationCommitter] (TransactionTemplate による短い単一試行トランザクション)
                  │
                  ▼
           [EventRepository / ReservationRepository] (JdbcClient + H2)
```

### パッケージ構成 (`com.example.overbooking`)

- `domain`: `ReservationTier`, `Event`, `Reservation`, `EventCapacityPolicy`, ドメイン例外群
- `queue`: `AdmissionQueue` (スレッドセーフな `K = 3` 優先キュー)
- `repository`: `EventJdbcRepository`, `ReservationJdbcRepository`
- `service`: `ReservationService`, `ReservationCommitter`, `EventQueryService`, `SimulationService`
- `api`: `EventController`, `GlobalExceptionHandler`, リクエスト/レスポンス DTO 群

## 3. 入場キューと飢餓防止アルゴリズム (`AdmissionQueue`)

### 3.1 構造と同期プリミティブ

- `ReentrantLock` 1 つと、各待機要素 (`Waiter`) に紐づく個別 `Condition` を用いる。Java 25 の Virtual Threads 上でキャリアスレッドをピン留めせず、起床時は先頭 1 スレッドのみ `signal()` するため、バースト時の無駄な競合 (Thundering Herd) を防ぐ。
- 同時に DB コミットフェーズへ入れる許可数 `maxConcurrentPermits` を `4` (設定可能) に制限する。

### 3.2 挿入・追い越し規則 (`K = 3`)

入場キューのリスト `waiters` に対し、新規リクエスト `incoming` が到着して待機が必要な場合 (すなわち `availablePermits == 0` または `!waiters.isEmpty()`):

1. `incoming.tier == STANDARD` の場合:
   - `waiters` の末尾にそのまま追加する。
2. `incoming.tier == PREMIUM` の場合:
   - 末尾 (`index = waiters.size() - 1`) から先頭 (`0`) へ向かって走査し、挿入位置 `insertIdx` を決定する。
   - 走査対象の要素 `w` が `PREMIUM` であれば走査を終了する (`insertIdx = i + 1`)。先に到着した `PREMIUM` を追い越さない。
   - 走査対象の要素 `w` が `STANDARD` かつ `w.overtakes >= maxOvertakes (3)` であれば走査を終了する (`insertIdx = i + 1`)。飢餓上限に達した `STANDARD` を追い越さない。
   - 走査対象の要素 `w` が `STANDARD` かつ `w.overtakes < 3` であれば通過可能とし、走査を継続する (`insertIdx = i`)。
   - 挿入位置 `insertIdx` 確定後、`insertIdx .. waiters.size() - 1` の範囲に存在するすべての `STANDARD` 待機要素について `w.overtakes++` を記録し、`insertIdx` に `incoming` を挿入する。

### 3.3 取得・解放・キャンセル不変条件

- 待機スレッドは `while (!(waiters.peekFirst() == self && availablePermits > 0))` の条件で `self.condition.await()` する。
- 条件成立時、`waiters.removeFirst()` と `availablePermits--` を行いロックを解放する。
- DB 処理 (最大 50 回のリトライを含む) の終了後、`finally` ブロックで必ず `release()` を呼び出す。`release()` は `availablePermits++` し、`!waiters.isEmpty()` であれば `waiters.peekFirst().condition.signal()` を行う。
- 待機中に `InterruptedException` が発生した場合、`waiters.remove(self)` を行い、もし自身が先頭で `availablePermits > 0 && !waiters.isEmpty()` なら次の先頭を `signal()` してから割り込みフラグを復元して例外を送出する。

## 4. DB トランザクション・楽観ロック・プール設計

### 4.1 プールサイズと許可数の関係

| パラメータ | 値 | 理由 |
| --- | --- | --- |
| `spring.datasource.hikari.maximum-pool-size` | `16` | H2 メモリ DB で 4 並列コミット + 参照リクエストを余裕を持って捌く |
| `app.admission.max-concurrent-permits` | `4` | プールサイズ `16` 未満に保ちつつ、複数スレッドの同時コミットで楽観ロック競合を自然に発生・リトライさせる |
| `app.admission.max-overtakes` | `3` | `STANDARD` の最大被追い越し回数 `K = 3` |
| `app.reservation.max-retries` | `50` | 楽観ロック競合時の最大再試行回数 |

### 4.2 単一予約トランザクションの手順 (`ReservationCommitter`)

1 回のリトライ試行ごとに `TransactionTemplate` で独立した短いトランザクションを開始する (失敗時のロールバックと DB コネクション返却を確実にするため)。

1. `events` 行を取得 (`SELECT id, name, capacity, overbooking_limit, reserved_count, version FROM events WHERE id = ?`)。未存在なら `EventNotFoundException` (非リトライ)。
2. 既存予約の有無を確認 (`SELECT EXISTS(...) FROM reservations WHERE event_id = ? AND guest_name = ?`)。存在すれば `DuplicateReservationException` (非リトライ)。
3. ドメインポリシーで残枠判定:
   - `allowedLimit = tier.allowedLimit(event.capacity(), event.overbookingLimit())`
   - `STANDARD` なら `capacity`、`PREMIUM` なら `capacity + overbookingLimit`。
   - `event.reservedCount() >= allowedLimit` なら `CapacityExceededException` (非リトライ)。
4. 楽観ロック付き条件更新を実行:
   `UPDATE events SET reserved_count = reserved_count + 1, version = version + 1 WHERE id = ? AND version = ? AND reserved_count < ?`
   - 更新行数が `0` の場合: 他スレッドが先に更新したため `OptimisticConflictException` を送出してトランザクションを終了し、呼び出し元のリトライループへ戻る。
5. 予約行を挿入:
   `INSERT INTO reservations (event_id, guest_name, tier, slot_number, created_at) VALUES (?, ?, ?, ?, ?)`
   (`slot_number = event.reservedCount() + 1`)
   - `DuplicateKeyException` が発生した場合: 同一 `guestName` の同時ダブルサブミットがステップ 2〜5 の間で競合したケースであるため、トランザクションをロールバック (`events.reserved_count` も元に戻る) し、`DuplicateReservationException` に変換する (非リトライ)。なお、汎用の `DataIntegrityViolationException` と `DuplicateKeyException` を区別し、重複キー違反のみを `DUPLICATE_RESERVATION` として扱う。
   - H2 の一時的なロック取得タイムアウト等 (`TransientDataAccessException`) が発生した場合も、楽観ロック競合と同様にトランザクションをロールバックしてリトライ対象とする。

### 4.3 リトライループ (`ReservationService`)

1. `AdmissionQueue.Permit permit = admissionQueue.acquire(tier)` で入場権を取得する。この待機中に DB コネクションは一切保持しない。
2. `try { ... } finally { permit.close(); }` 内で、最大 `50` 回まで `ReservationCommitter.tryCommit(...)` を実行する。
3. `OptimisticConflictException` または `TransientDataAccessException` を捕捉した場合のみループを継続する。上限 `50` 回を超過した場合は `ConcurrencyRetryExhaustedException` (HTTP `409 Conflict`, `CONCURRENCY_RETRY_EXHAUSTED`) を送出する。

## 5. 重複排除とデータ正規化の設計

- 境界 (`ReservationRequest`) の正規化: `guestName` を受け取った時点で `guestName.trim()` を実行する。空白文字のみのリクエストは Jakarta Validation `@NotBlank`、255 文字超過は `@Size(max = 255)` によりサービス層到達前に `400 VALIDATION_ERROR` として遮断する。
- DB レベルの一意制約: `reservations` テーブルに `CONSTRAINT uq_reservations_event_guest UNIQUE (event_id, guest_name)` を定義し、アプリケーション層の事前チェックと二重で一意性を保証する。

## 6. Virtual Threads シミュレーション設計 (`SimulationService`)

1. `SimulationService.simulate(...)` 自体は `@Transactional` を付与せず、DB コネクションを保持したまま Virtual Threads の完了を待たない (コネクションプール枯渇およびスナップショット隔離問題の防止)。
2. `resetBeforeRun == true` の場合、バースト開始前に独立したトランザクションで `resetEvent(eventId)` を完了・コミットする。イベントが存在しない場合は `404 EVENT_NOT_FOUND` を返す。
3. 入力検証: `duplicatePairs * 2 > totalRequests` の場合、`400 VALIDATION_ERROR` を送出する。
4. ワークロード生成:
   - `premiumCount = Math.round(totalRequests * premiumRatioPercent / 100.0f)` (例: `200` 件で `5%` なら `10` 件 `PREMIUM`, `190` 件 `STANDARD`)。
   - 重複ペア `duplicatePairs` 組 (`2 * duplicatePairs` 件) には共通の `guestName` (例: `sim-dup-001` を 2 件ずつ、ゼロ埋め 3 桁は `Locale.ROOT` で整形) を割り当て、残りのリクエストには一意の `guestName` (`sim-guest-001` ..) を割り当てる。
   - 各リクエストへ `PREMIUM` / `STANDARD` を比例配分した上でリストをシャッフルして実行する。
5. 同時実行:
   - `Executors.newVirtualThreadPerTaskExecutor()` を `try-with-resources` で生成し、`CountDownLatch(1)` のスタートゲートを用いて全 Virtual Thread がほぼ同時に `reserve(...)` へ突入するよう制御する。
6. 集計と数値フォーマット:
   - 経過時間は `System.nanoTime()` 差分から `long` ミリ秒を算出し、システム時計変更による負値やロケール依存の小数フォーマットを排除する。文字列整形を行う場合は `Locale.ROOT` を明示する。
   - 各試行の成否 (`CONFIRMED`, `REJECTED_CAPACITY`, `REJECTED_DUPLICATE`, `ERROR`) と HTTP 相当ステータス、エラーコード、確定スロット番号を収集して返す。

## 7. エラーハンドリング設計

`spring.mvc.problemdetails.enabled=true` を有効化した上で、`@RestControllerAdvice` (`GlobalExceptionHandler`) がすべての例外を RFC 9457 準拠の `ProblemDetail` (`application/problem+json`) に統一変換する。`ProblemDetail` には標準プロパティ (`type`, `title`, `status`, `detail`, `instance`) に加え、拡張プロパティ `errorCode` を必ず設定する。
