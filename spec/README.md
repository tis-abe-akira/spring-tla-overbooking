# オーバーブッキング防止ポリシー仕様（v3・予約キャンセル対応）

`spring-overbooking-lab` の予約受付・キャンセルポリシー、並行制御、および 5 層検証の対応表をまとめる。

## 枠構成（アプリ標準スケール）

- 正式枠は `capacity = 100` とする。
- 予備（オーバーブッキング許容）枠は `overbookingLimit = 10` とする。
- 合計上限は `maxAllowed = capacity + overbookingLimit = 110` とする。

## 申込者ランクと予備枠の開放条件

- 申込者ランクは `PREMIUM` と `STANDARD` の 2 種類とする。
- 母集団および観測トランザクション比率は `PREMIUM : STANDARD = 5 : 95`（5% が `PREMIUM`）とする。
- 正式枠（`reservedCount < capacity`）は `PREMIUM` と `STANDARD` の両方に開放する。
- 予備枠（`capacity <= reservedCount < capacity + overbookingLimit`）は **`PREMIUM` のみ**に開放する。
- `reservedCount >= capacity` の状態で届いた `STANDARD` 申込は満席（`409 EVENT_CAPACITY_EXCEEDED`）として拒否する。

## ロック待ちと受付調停の優先制御（追い越し上限 `K = 3`）

- 待機キューでは原則として `PREMIUM` を `STANDARD` より先に処理する。
- 飢餓（Starvation）を防ぐため、待機中の `STANDARD` が後続の `PREMIUM` に追い越された回数 `overtakenCount` を記録する。
- `overtakenCount` が追い越し上限 `K = 3` に達した `STANDARD` が先頭側にある場合、後続の `PREMIUM` にそれ以上追い越させず、その `STANDARD` を優先処理する。
- 複数ワーカーが同時に `version` 楽観ロック（CAS）で衝突した場合、空き枠が残っている状態で `409` に落とさず、待機キュー先頭へ戻して内部リトライで再判定する。

## 同一人物の重複予約禁止とキャンセル後の再予約

- 前後の空白を除去して正規化した `guestName` が一致するリクエストは同一人物とみなす。
- 同一人物は 1 イベントにつき最大 1 件の**有効（`CONFIRMED`）**予約しか保持できない。
- 既に有効な予約を持つ `guestName` による再申込は `409 DUPLICATE_RESERVATION` として拒否する。
- キャンセル済み（`CANCELLED`）になった予約の `guestName` は再予約可能であり、DB のアクティブ一意制約 `UNIQUE (event_id, active_guest_name)`（キャンセル時は `active_guest_name = NULL`）によって「履歴を保持したまま同時有効予約は 1 人 1 件」を保証する。

## 予約キャンセル（v3 追加）

- API エンドポイントは `POST /api/events/{eventId}/reservations/{reservationId}/cancel`（`200 OK` で `CancelReservationResponse` を返却）を採用する。
- `CONFIRMED` な予約に対してのみ、1 トランザクション内で `events.reserved_count` を `-1`、`events.version` を `+1`（CAS: `WHERE id = :id AND version = :expectedVersion AND reserved_count > 0`）し、対象予約を `status = 'CANCELLED'`・`active_guest_name = NULL`・`cancelled_at = NOW()` へ原子的に遷移させる。
- キャンセルは予約待機キューに入れず即座に CAS リトライループ（上限 `maxCasRetries = 50`）で実行し、バースト中であっても空き枠の即時開放と既存予約者との衝突調停を両立する。
- 存在しないイベントは `404 EVENT_NOT_FOUND`、存在しない（または別イベントの）予約は `404 RESERVATION_NOT_FOUND`、既にキャンセル済み（または同時二重キャンセルの敗者）は `409 RESERVATION_ALREADY_CANCELLED` を返す。
- キャンセルにより `reservedCount` は非単調（増減あり）になるため、件数整合性は `Len(ActiveReservations(reservations)) = reservedCount`、バージョン整合性は `version = 確定総数 + キャンセル総数` として検証し、満席・重複拒否の妥当性は決定時点の遷移性質として検証する。

## `backend-naive` と `backend-guarded` の対比

- `backend-guarded` は優先待機キュー（`K = 3`）、`JdbcClient` の `version` CAS（予約確定・キャンセル双方）、および DB のアクティブ一意制約 `UNIQUE (event_id, active_guest_name)` を組み合わせて全不変条件を満たす。
- `backend-naive` は待機優先を行わず、残数確認と重複確認（`SELECT COUNT(*)`）をともに非ロックの TOCTOU で実行する。その結果、上限超過、`STANDARD` の予備枠侵入、および同名ダブルサブミットの重複当選が発生する。

## 検証の役割分担（5 層）

- **TLA+（`spec/*.tla`）。** 最小スケール定数（`Capacity = 2`、`OverbookingLimit = 1`、`MaxOvertakes = 1`、`MaxConcurrentCommits = 2`、重複名を含む 5 予約ワーカー、2 並行キャンセラー、`MaxCancels = 1`）で全インターリーブを網羅検査し、Safety 不変条件・遷移性質（`FullRejectedOnlyWhenLimitReached`、`DuplicateRejectedOnlyWhenBooked`、`CancelDecrementsCountAndAdvancesVersion`）・無飢餓（`Termination`）を検証する。実行コマンドは `mise run tlc:bug` と `mise run tlc:safe`。
- **jqwik（`backend-guarded`）。** 任意の枠数、`5 : 95` 分布、重複混在列に対するプロパティベーステストで仕様不変条件を検証する。
- **PITest（`backend-guarded`）。** バイトコード変異によるミューテーションテストでテスト群の検出力を検証する。
- **ArchUnit と Spotless（`backend-guarded`）。** パッケージ依存ルールとコードフォーマットを機械検証する。
- **Spring Boot と H2 と Virtual Threads（`ConcurrencyTest` と UI）。** 実スケール（`100 + 10 = 110` 枠、200 並列 `5 : 95` バースト、`K = 3`）と構造化ログで実トレースを確認する。

## エラーカタログ仕様（OverbookingErrorCode）

`backend-guarded` が返す RFC 9457 `ProblemDetail` のエラーメタデータ（HTTP ステータス、`type` URI、メッセージキー、ログレベル）は `OverbookingErrorCode` に一元管理し、表示文言は `messages.properties`（日本語既定）と `messages_en.properties`（英語）へ外出ししている。

| `errorCode` | HTTP | RFC 9457 `type` | `messageKey` | `logLevel` | 発生条件 / TLA+ 対応 |
| --- | --- | --- | --- | --- | --- |
| `EVENT_NOT_FOUND` | `404` | `urn:overbooking:event-not-found` | `error.overbooking.event_not_found` | `WARN` | 指定した `eventId` が存在しない（モデル外の入力境界） |
| `VALIDATION_ERROR` | `400` | `urn:overbooking:validation-error` | `error.overbooking.validation_error` | `WARN` | リクエストの Bean Validation 違反（モデル外の入力境界） |
| `EVENT_CAPACITY_EXCEEDED` | `409` | `urn:overbooking:capacity-exceeded` | `error.overbooking.capacity_exceeded` | `INFO` | 対象ランクの上限超過（`WithinAllowedLimit` / `StandardWithinBaseCapacity` の拒否遷移 `Full`） |
| `DUPLICATE_RESERVATION` | `409` | `urn:overbooking:duplicate-reservation` | `error.overbooking.duplicate_reservation` | `WARN` | 正規化済み `guestName` の重複申込（`NoDuplicateGuest` の拒否遷移 `Duplicate`） |
| `OPTIMISTIC_LOCK_CONFLICT` | `409` | `urn:overbooking:optimistic-lock-conflict` | `error.overbooking.optimistic_lock_conflict` | `WARN` | 楽観ロック（CAS）再試行上限超過または待機中断（内部リトライ上限到達時の最終保護） |
| `RESERVATION_NOT_FOUND` | `404` | `urn:overbooking:reservation-not-found` | `error.overbooking.reservation_not_found` | `WARN` | 指定した `reservationId` が対象イベントに存在しない（`CancelPickAndRead` の `not_found`） |
| `RESERVATION_ALREADY_CANCELLED` | `409` | `urn:overbooking:reservation-already-cancelled` | `error.overbooking.reservation_already_cancelled` | `WARN` | 既にキャンセル済みの予約に対するキャンセル要求（`CancelCas` の `already_cancelled`） |

- `ErrorCatalogUnitTest` が全定数の一意性、4xx ステータス、ログレベル、および日本語と英語の `.title` / `.detail` 解決を網羅検証する。
- `ArchitectureTest`（`errorMetadataCentralizedInErrorCatalog`）が `DomainException` 継承クラスの配置と `HttpStatus` / `URI` 依存禁止、およびコントローラ層での `URI.create` 呼び出し禁止を機械検証する。

## 構造化ログ仕様（OverbookingLogEvent）

`backend-guarded` が出力する構造化 JSON ログ（Logstash 形式）のイベント名、スコープ（`LogScope`）、既定ログレベル、必須フィールドは `OverbookingLogEvent` に一元管理する。`PRODUCTION` スコープは本番運用（既定 `INFO`）で出力する業務・境界イベント、`DIAGNOSTIC_DEBUG` スコープは `DEBUG` 有効時のみ出力する判断スナップショットに分離している。

| `event` | `scope` | `level` | 必須フィールド | 用途 / 不変条件トレース |
| --- | --- | --- | --- | --- |
| `reservation_confirmed` | `PRODUCTION` | `INFO` | `event`, `eventId`, `reservationId`, `guestName`, `tier`, `outcome`, `reservedCount`, `version`, `overtakenCount`, `casRetries`, `queueWaitMs` | 単発予約の確定記録（バースト実行時は `DEBUG` へ降格） |
| `reservation_rejected` | `PRODUCTION` | `WARN` | `event`, `eventId`, `guestName`, `tier`, `outcome`, `errorCode`, `messageKey`, `httpStatus`, `overtakenCount`, `casRetries`, `queueWaitMs` | 予約拒否の業務記録（実レベルは `OverbookingErrorCode.logLevel()`、バースト時は `DEBUG`） |
| `problem_detail_returned` | `PRODUCTION` | `WARN` | `event`, `httpStatus`, `errorCode`, `messageKey`, `problemType`, `locale` | HTTP 境界での RFC 9457 `ProblemDetail` 返却記録 |
| `simulation_completed` | `PRODUCTION` | `INFO` | `event`, `eventId`, `totalRequests`, `premiumRequests`, `standardRequests`, `confirmed`, `full`, `duplicate`, `conflict`, `maxOvertakes`, `totalCasRetries`, `totalDurationMs`, `overbooked`, `duplicateGuests`, `bufferViolations` | 並列バースト完了サマリと安全不変条件の集計結果 |
| `event_reset` | `PRODUCTION` | `INFO` | `event`, `eventId` | イベント状態および予約データの初期化記録 |
| `admission_decision_trace` | `DIAGNOSTIC_DEBUG` | `DEBUG` | `event`, `eventId`, `guestName`, `tier`, `admissionReason`, `requeued`, `selectedIndex`, `queueDepthBefore`, `waitingPremiumBefore`, `waitingStandardBefore`, `blockingStandardWaiting`, `overtakenCount`, `overtakenByThisAdmission`, `maxOvertakes`, `activeCommitsAfter`, `maxConcurrentCommits`, `queueWaitMs` | 待機キュー選出時の判断スナップショット（追い越し上限 `K` と同時コミット上限のオフライン検証用） |
| `commit_decision_trace` | `DIAGNOSTIC_DEBUG` | `DEBUG` | `event`, `eventId`, `guestName`, `tier`, `outcome`, `slotZone`, `capacity`, `overbookingLimit`, `tierLimit`, `reservedCountBefore`, `reservedCountAfter`, `versionBefore`, `versionAfter`, `errorCode` | DB コミット判定の遷移スナップショット（正式枠 / 予備枠分離と上限・重複・CAS 遷移のオフライン検証用） |
| `reservation_cancelled` | `PRODUCTION` | `INFO` | `event`, `eventId`, `reservationId`, `guestName`, `tier`, `outcome`, `reservedCount`, `version`, `casRetries` | 予約キャンセルの確定記録 |
| `reservation_cancel_rejected` | `PRODUCTION` | `WARN` | `event`, `eventId`, `reservationId`, `outcome`, `errorCode`, `messageKey`, `httpStatus`, `casRetries` | 予約キャンセル拒否の業務記録（実レベルは `OverbookingErrorCode.logLevel()`） |
| `cancel_decision_trace` | `DIAGNOSTIC_DEBUG` | `DEBUG` | `event`, `eventId`, `reservationId`, `guestName`, `tier`, `outcome`, `reservedCountBefore`, `reservedCountAfter`, `versionBefore`, `versionAfter`, `errorCode` | キャンセル判定の遷移スナップショット（減算・CAS・二重キャンセル拒否のオフライン検証用） |

- **本番安全ルール（`PRODUCTION` と `DIAGNOSTIC_DEBUG` の分離）。** `OverbookingLogEvent` コンストラクタは `DIAGNOSTIC_DEBUG` に `Level.DEBUG` 以外、`PRODUCTION` に `Level.DEBUG` を設定する不正構成を拒否する。さらに `EventReservationService` と `ReservationCommitter` は `log.isDebugEnabled()` ガード付きでスナップショットを出力し、`StructuredLoggingTest` が既定 `INFO` 実行時に `admission_decision_trace`、`commit_decision_trace`、`cancel_decision_trace` が 0 件であることを検証する。
- **オフライン不変条件検証。** `LogCatalogUnitTest` が全 10 イベントのスキーマ整合性を検証する。`StructuredLoggingTest` と `scripts/verify-log-trace.mjs` は `DEBUG` 有効時の並列バースト・予約・キャンセルから出力された全スナップショット JSON を解析し、`AdmissionReason` ごとの追い越し条件、同時コミット数、枠ゾーン（`BASE_CAPACITY` / `PREMIUM_BUFFER`）、キャンセルによる空き枠再開放と同一ゲスト再予約、および状態遷移（`reservedCountBefore` から `reservedCountAfter`、`versionBefore` から `versionAfter`）がドメイン不変条件に矛盾しないことを事後検証する。
