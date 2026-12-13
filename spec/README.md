# オーバーブッキング防止ポリシー仕様（v2）

`spring-overbooking-lab` の予約受付ポリシー、並行制御、および 5 層検証の対応表をまとめる。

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

## 待機キューに入る前の早期満席判定

- 予約リクエストは待機キューに入る前に、そのランクの上限にすでに達していないかを確認する。上限は `STANDARD` が正式枠 `capacity`、`PREMIUM` が `capacity + overbookingLimit` である。
- すでに達していれば、待機キューに並ばずにその場で `409 EVENT_CAPACITY_EXCEEDED` を返す（`OverbookingSafe.tla` の `PreCheck`）。
- 達していなければ、これまでどおり待機キューに並ぶ。並んでいる間に他のリクエストが確定して上限に達することがあるため、確定時（`CasCommit`）の満席判定もそのまま残す。早期判定は待ち時間を省くためのもので、上限を守るのは確定時の判定である。
- 早期判定の読み取りはロックを取らない 1 回の読み取りで、予約数を増やさない。読み取ってから並ぶまでの間に他のリクエストが確定してもよい。

## ロック待ちと受付調停の優先制御（追い越し上限 `K = 3`）

- 待機キューでは原則として `PREMIUM` を `STANDARD` より先に処理する。
- 飢餓（Starvation）を防ぐため、待機中の `STANDARD` が後続の `PREMIUM` に追い越された回数 `overtakenCount` を記録する。
- `overtakenCount` が追い越し上限 `K = 3` に達した `STANDARD` が先頭側にある場合、後続の `PREMIUM` にそれ以上追い越させず、その `STANDARD` を優先処理する。
- 複数ワーカーが同時に `version` 楽観ロック（CAS）で衝突した場合、空き枠が残っている状態で `409` に落とさず、待機キュー先頭へ戻して内部リトライで再判定する。コミット枠の返却とキュー先頭への再投入は同じロック内で 1 ステップとして行う（`OverbookingSafe.tla` の `Release`）。リトライ回数に上限は設けない（同 `goto Admit`）。CAS の空振りは別リクエストの確定で `version` が進んだことを意味するので、1 リクエストの空振り回数は合計上限 `maxAllowed` 未満に収まる。
- 待機キューと同時コミット上限（`max-concurrent-commits`）はイベントごとに独立しており、あるイベントの混雑が別イベントの追い越し回数や受付に影響しない。

## 同一人物の重複予約禁止

- Unicode 正規化（NFKC）で全角英数字・全角スペースを半角にそろえ、前後の空白を除去（`String.strip()`）した `guestName` が一致するリクエストは同一人物とみなす。大文字・小文字は区別する。
- 正規化後に空になる `guestName`（全角スペースだけの名前など）は `400 VALIDATION_ERROR` として拒否する。
- 同一人物は 1 イベントにつき最大 1 件しか予約できない。
- 既に予約済みの `guestName` による再申込は `409 DUPLICATE_RESERVATION` として拒否する。

## `backend-naive` と `backend-guarded` の対比

- `backend-guarded` は優先待機キュー（`K = 3`）、`JdbcClient` の `version` CAS、および DB の `UNIQUE (event_id, guest_name)` 制約を組み合わせて全不変条件を満たす。
- `backend-naive` は待機優先を行わず、残数確認と重複確認（`SELECT COUNT(*)`）をともに非ロックの TOCTOU で実行する。その結果、上限超過、`STANDARD` の予備枠侵入、および同名ダブルサブミットの重複当選が発生する。

## 検証の役割分担（5 層）

- **TLA+（`spec/*.tla`）。** 最小スケール定数（`Capacity = 2`、`OverbookingLimit = 1`、`MaxOvertakes = 1`、`MaxConcurrentCommits = 2`、重複名を含む 5 ワーカー）で全インターリーブを網羅検査し、Safety 不変条件と無飢餓（`Termination`）を検証する。実行コマンドは `mise run tlc:bug` と `mise run tlc:safe`。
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
| `EVENT_CAPACITY_EXCEEDED` | `409` | `urn:overbooking:capacity-exceeded` | `error.overbooking.capacity_exceeded` | `INFO` | 対象ランクの上限超過。待機キューに入る前の早期判定（`PreCheck`）と確定時の判定（`CasCommit`）のどちらでも返す（`WithinAllowedLimit` / `BufferReservedForPremium` を守る拒否遷移 `full`） |
| `DUPLICATE_RESERVATION` | `409` | `urn:overbooking:duplicate-reservation` | `error.overbooking.duplicate_reservation` | `WARN` | 正規化済み `guestName` の重複申込（`NoDuplicateGuest` の拒否遷移 `Duplicate`） |
| `OPTIMISTIC_LOCK_CONFLICT` | `409` | `urn:overbooking:optimistic-lock-conflict` | `error.overbooking.optimistic_lock_conflict` | `WARN` | 受付待機中のスレッド割り込み（シャットダウン時など）。CAS 競合そのものは内部リトライで解消するため、この応答にはならない |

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
| `precheck_decision_trace` | `DIAGNOSTIC_DEBUG` | `DEBUG` | `event`, `eventId`, `guestName`, `tier`, `outcome`, `capacity`, `overbookingLimit`, `tierLimit`, `reservedCount`, `version`, `errorCode` | 待機キューに入る前の早期満席判定のスナップショット（`outcome` は `PASS` / `FULL`。`FULL` はランク上限到達時だけで、並ばずに `409` を返す） |
| `commit_decision_trace` | `DIAGNOSTIC_DEBUG` | `DEBUG` | `event`, `eventId`, `guestName`, `tier`, `outcome`, `slotZone`, `capacity`, `overbookingLimit`, `tierLimit`, `reservedCountBefore`, `reservedCountAfter`, `versionBefore`, `versionAfter`, `errorCode` | DB コミット判定の遷移スナップショット（正式枠 / 予備枠分離と上限・重複・CAS 遷移のオフライン検証用） |

- **本番安全ルール（`PRODUCTION` と `DIAGNOSTIC_DEBUG` の分離）。** `OverbookingLogEvent` コンストラクタは `DIAGNOSTIC_DEBUG` に `Level.DEBUG` 以外、`PRODUCTION` に `Level.DEBUG` を設定する不正構成を拒否する。さらに `EventReservationService` と `ReservationCommitter` は `log.isDebugEnabled()` ガード付きでスナップショットを出力し、`StructuredLoggingTest` が既定 `INFO` 実行時に `precheck_decision_trace`、`admission_decision_trace`、`commit_decision_trace` が 0 件であることを検証する。
- **オフライン不変条件検証。** `LogCatalogUnitTest` が全 8 イベントのスキーマ整合性を検証する。`StructuredLoggingTest` は `DEBUG` 有効時の並列バーストおよび予備枠・満席リクエストから出力された全スナップショット JSON を解析し、`AdmissionReason` ごとの追い越し条件、同時コミット数、枠ゾーン（`BASE_CAPACITY` / `PREMIUM_BUFFER`）、および状態遷移（`reservedCountBefore` から `reservedCountAfter`、`versionBefore` から `versionAfter`）がドメイン不変条件に矛盾しないことを事後検証する。
