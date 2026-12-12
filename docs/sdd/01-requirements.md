# 要件定義書 (01-requirements.md)

## 1. 目的と対象システム

本システム `spring-overbooking-sdd` は、イベント座席予約におけるティア別オーバーブッキング制御、飢餓防止付き優先入場キュー、同一ゲストの重複予約防止、および予約キャンセル・枠再開放を提供するバックエンド API である。

### 実行環境と技術制約

| 項目 | 仕様 |
| --- | --- |
| アプリケーション名 | `spring-overbooking-sdd` |
| 言語 / ランタイム | Java 25 (Virtual Threads 利用) |
| フレームワーク | Spring Boot 4.1.2 (`spring-boot-starter-webmvc`, `spring-boot-starter-jdbc`, `spring-boot-starter-validation`) |
| データベース | H2 In-Memory (`jdbc:h2:mem:sdd;DB_CLOSE_DELAY=-1`) |
| 待受ポート | `8080` |
| テストフレームワーク | JUnit 5 (`spring-boot-starter-webmvc-test`) |

## 2. 用語定義

| 用語 | 定義 |
| --- | --- |
| `capacity` | 基本定員。`STANDARD` および `PREMIUM` の双方が予約できる上限枠数 (デフォルト `100`)。 |
| `overbookingLimit` | 基本定員を超過して受け入れる追加バッファ枠数 (デフォルト `10`)。 |
| `maxAllowed` | イベント全体の最大許可数 (`capacity + overbookingLimit`、デフォルト `110`)。 |
| `reservedCount` | `events` テーブルが保持する確定済み予約数のカウンタ。 |
| `slotNumber` | 予約確定時に割り当てられる 1 始まりの占有枠番号 (`1 .. maxAllowed`)。確定時点の `reservedCount + 1` を表す。 |
| `ReservationStatus` | 予約の状態。`CONFIRMED` (有効) または `CANCELLED` (キャンセル済み)。 |
| `STANDARD` | 通常ティア。`reservedCount < capacity` (スロット `1 .. capacity`) のみ予約できる。 |
| `PREMIUM` | 優先ティア。基本定員とオーバーブッキング枠 (`reservedCount < maxAllowed`) の双方を予約でき、入場キューでの優先権を持つ。 |
| `maxOvertakes` (`K`) | 待機中の `STANDARD` 1 件が後続の `PREMIUM` に追い越されてよい最大回数 (`K = 3`)。 |

## 3. 機能要件

### FR-1: デフォルトイベントのシードと管理

1. システム起動時、ID `1` のイベント `"Overbooking Policy Workshop"` (`capacity = 100`, `overbookingLimit = 10`, `reservedCount = 0`, `version = 0`) を初期登録する。
2. `GET /api/events` でイベント一覧サマリを取得できる。
3. `GET /api/events/{eventId}` でイベント詳細、整合性・監査メトリクス、および有効 (`CONFIRMED`) な予約一覧を取得できる。
4. `POST /api/events/{eventId}/reset` で対象イベントの `reservedCount = 0`, `version = 0` へ初期化し、紐づく予約レコードをすべて削除する。

### FR-2: ティア別定員およびオーバーブッキング枠の制御

1. 予約申込者のティアは `PREMIUM` または `STANDARD` とし、リクエストで `tier` が省略または `null` の場合は `STANDARD` を既定値とする。
2. 基本定員枠 (`reservedCount < capacity`、すなわち確定前カウント `0 .. 99`) は `STANDARD` と `PREMIUM` の双方に開放する。
3. オーバーブッキング枠 (`capacity <= reservedCount < maxAllowed`、すなわち確定前カウント `100 .. 109`) は `PREMIUM` のみに開放する。
4. `reservedCount >= capacity` の状態で `STANDARD` が予約を試みた場合、HTTP `409 Conflict` (`errorCode = "EVENT_CAPACITY_EXCEEDED"`) で拒否する。
5. `reservedCount >= maxAllowed` の状態で `PREMIUM` が予約を試みた場合、HTTP `409 Conflict` (`errorCode = "EVENT_CAPACITY_EXCEEDED"`) で拒否する。

### FR-3: 飢餓防止付き優先入場キュー (`K = 3`)

1. すべての同時予約リクエストは、DB コミット処理に入る前にスレッドセーフな入場キュー (`AdmissionQueue`) を通過する。
2. 待機列において `PREMIUM` リクエストは待機中の `STANDARD` リクエストより優先して前に配置される。
3. ただし、待機中の各 `STANDARD` リクエストが後続の `PREMIUM` に追い越される回数は最大 `K = 3` 回 (`maxOvertakes = 3`) までとする。
4. 先頭側で待機している `STANDARD` の被追い越し回数が `3` に達した場合、それ以降に到着した `PREMIUM` リクエストはその `STANDARD` を追い越してはならない。
5. 同一ティア間の相対順序 (FIFO) は維持する。

### FR-4: 同一人物の重複予約防止

1. `guestName` は前後の空白を `trim()` で除去して正規化する。
2. 1 人のゲスト (`guestName` の正規化後文字列) は、同一イベントに対して同時に最大 1 件の有効 (`CONFIRMED`) な予約しか保持できない。
3. 逐次または同時に同一 `guestName` (前後空白違いを含む) で有効な予約が既に存在する状態で予約が送信された場合、2 件目以降は HTTP `409 Conflict` (`errorCode = "DUPLICATE_RESERVATION"`) で拒否する。
4. 既存の予約がキャンセル (`CANCELLED`) された後は、同一 `guestName` でも再予約できる。

### FR-5: 入力検証と存在チェック

1. `guestName` が `null`、空文字、または空白文字のみの場合、あるいは正規化前または後の文字列長が 255 文字を超える場合、HTTP `400 Bad Request` (`errorCode = "VALIDATION_ERROR"`) の RFC 9457 `ProblemDetail` を返す。
2. `tier` に `STANDARD` / `PREMIUM` 以外の値が指定された場合、JSON パースエラー、またはパスパラメータ (`eventId`, `reservationId`) の型不一致 (`/api/events/abc`, `/api/events/1/reservations/abc/cancel` 等) が発生した場合も、HTTP `400 Bad Request` (`errorCode = "VALIDATION_ERROR"`) を返す。
3. 存在しない `eventId` (負数・0 を含む未登録 ID) に対する参照・予約・キャンセル・シミュレーション・リセット要求は、HTTP `404 Not Found` (`errorCode = "EVENT_NOT_FOUND"`) を返す。
4. イベントは存在するが指定された `reservationId` が存在しない場合 (または別イベントに属する場合) のキャンセル要求は、HTTP `404 Not Found` (`errorCode = "RESERVATION_NOT_FOUND"`) を返す。

### FR-6: Virtual Threads バーストシミュレーション

1. `POST /api/events/{eventId}/simulate` は Java 25 Virtual Threads を用いて指定件数 (既定 `200` 件) の予約リクエストを同時実行し、集計メトリクスと各試行結果を返す。
2. `premiumRatioPercent` (既定 `5%`) に応じて `PREMIUM` と `STANDARD` のリクエストを混在させる。
3. `duplicatePairs` (既定 `10` ペア) に応じて同一 `guestName` を持つ同時二重送信ペアを含め、重複排除が機能することを検証できるようにする。
4. `resetBeforeRun` が `true` の場合はバースト開始前にイベントをリセットする。

### FR-7: 予約キャンセル

1. `POST /api/events/{eventId}/reservations/{reservationId}/cancel` で対象イベントの確定済み (`CONFIRMED`) 予約をキャンセルし、状態を `CANCELLED`、キャンセル日時 `cancelledAt` を記録して `200 OK` (`ReservationResponse`) を返す。
2. キャンセル成功時、`events.reserved_count` を `1` 減算し、`version` を `1` 加算する。
3. キャンセルにより `reservedCount` が減少した結果、`reservedCount < capacity` になれば `STANDARD`・`PREMIUM` の双方が、`capacity <= reservedCount < maxAllowed` の範囲では `PREMIUM` のみが空いた枠を新規予約できる。
4. 既に `CANCELLED` 状態の予約に対するキャンセル要求 (同時二重キャンセルの後着を含む) は HTTP `409 Conflict` (`errorCode = "RESERVATION_ALREADY_CANCELLED"`) で拒否し、`reservedCount` を二重減算しない。
5. キャンセル済みゲストの同一 `guestName` (正規化後) による新規予約は許可され、過去のキャンセル履歴とは独立して新たな `CONFIRMED` 予約を作成できる。

## 4. 非機能・並行性要件

### NFR-1: ロック競合時の自動リトライ

1. 予約確定・キャンセル双方の DB 更新には楽観ロック (`version`) および整合性条件付き `UPDATE` (`reserved_count < :allowedLimit` または `reserved_count > 0`) を用いる。
2. 複数スレッドが同時に有効な残枠・予約状態を奪い合って楽観ロック競合が発生した場合、ビジネスルール違反でない限り即座に `409` にせず、最大 `50` 回までクリーンにリトライする。
3. 重複予約 (`DUPLICATE_RESERVATION`)、定員超過 (`EVENT_CAPACITY_EXCEEDED`)、既キャンセル (`RESERVATION_ALREADY_CANCELLED`)、未存在 (`EVENT_NOT_FOUND`, `RESERVATION_NOT_FOUND`) などのビジネスルール違反はリトライせず即座に拒否する。

### NFR-2: 入場キューと DB コネクションプールの分離

1. 待機スレッドは入場キューで待機している間、DB コネクションおよびトランザクションを一切保持してはならない。
2. 予約確定とキャンセルは双方とも `AdmissionQueue` を通過し、同時に DB トランザクションへ進む許可数 (`admissionPermits`) を HikariCP の最大プールサイズより小さく保つことで、200 並列バーストとキャンセルが混在してもコネクション枯渇・リトライ枯渇・デッドロックを起こさない。

### NFR-3: 監査・整合性指標の算出

`GET /api/events/{eventId}` は以下の観測値を常に正確な値として返す (いずれも有効 `CONFIRMED` 予約を対象とする)。
- `reservedCount` と `actualReservationCount` (有効 `CONFIRMED` レコード件数) の一致 (`countConsistent == true`)
- `overbooked` (`reservedCount > capacity`)
- `standardConfirmedCount` と `premiumConfirmedCount`
- `duplicateGuestCount` (同一イベント内の有効 `CONFIRMED` 重複ゲスト数、正常時は常に `0`)
- `bufferViolationsCount` (有効な `STANDARD` でありながら `slotNumber > capacity` で確定した件数、正常時は常に `0`)

## 5. システム不変条件 (Invariants)

| ID | 不変条件 | 式 / 条件 |
| --- | --- | --- |
| INV-1 | 総定員上限 | `0 <= reservedCount <= maxAllowed` |
| INV-2 | バッファ保護 | すべての有効 (`CONFIRMED`) `STANDARD` 予約について `1 <= slotNumber <= capacity` (`bufferViolationsCount == 0`) |
| INV-3 | カウント整合性 | `reservedCount == actualReservationCount` (有効 `CONFIRMED` 予約数) (`countConsistent == true`) |
| INV-4 | ゲスト一意性 | 同一 `(event_id, guest_name)` の有効 (`CONFIRMED`) 予約は最大 1 件 (`duplicateGuestCount == 0`) |
| INV-5 | 追い越し上限 | 入場キュー内のすべての `STANDARD` 待機要素について `0 <= overtakes <= 3` |
| INV-6 | ティア別総数整合 | `standardConfirmedCount + premiumConfirmedCount == actualReservationCount` |

## 6. エッジケースと境界条件

1. **残枠 `0` かつ重複ゲストの同時発生**: 既に有効予約を保持するゲストが満席後に再送信した場合、先にイベント存在確認と重複チェックを行い `DUPLICATE_RESERVATION` (`409`) を返す。
2. **空白文字を含む重複名**: `"  Alice  "` と `"Alice"` は正規化後に同一 `"Alice"` として扱い、後着を `DUPLICATE_RESERVATION` とする。
3. **残枠 `capacity - 1` での `STANDARD` と `PREMIUM` の競合**: `reservedCount == 99` のとき 1 件だけ `STANDARD` または `PREMIUM` が枠 `100` を取得できる。もし `PREMIUM` が枠 `100` を取った場合、以降 `reservedCount == 100` となるため競合していた `STANDARD` はリトライ後の再読込で `EVENT_CAPACITY_EXCEEDED` となる。
4. **同時二重キャンセル**: 同一 `reservationId` に対して複数スレッドが同時にキャンセルを実行した場合、最初の 1 件のみが `200 OK` で `reservedCount` を `1` 減算し、残りは `409 RESERVATION_ALREADY_CANCELLED` を返す。
5. **同一ゲストのキャンセルと新規予約の同時競合**: キャンセルと同一ゲストによる再予約が並行した場合でも、DB ロック順序 (`events` -> `reservations`) と一意制約によりデッドロックを起こさず、同時に有効な予約が 2 件作られることはない。
6. **満席キャンセル後のティア別再開放**: `reservedCount == 110` (`STANDARD` 100 + `PREMIUM` 10) から `STANDARD` が 1 件キャンセルし `reservedCount == 109` になった時点では、`reservedCount >= capacity (100)` のため `STANDARD` の新規予約は引き続き `EVENT_CAPACITY_EXCEEDED` となり、`PREMIUM` のみ予約できる。その後さらなるキャンセルで `reservedCount < 100` になれば `STANDARD` も予約可能となる。
7. **他イベントの予約 ID 指定**: `eventId = 1` に対して別イベントに属する `reservationId` を指定したキャンセルは `404 RESERVATION_NOT_FOUND` として拒否する。
8. **キュー割り込み**: 待機中にスレッド割り込み (`InterruptedException`) が発生した場合、待機ノードをキューから除去し、必要なら次の先頭待機者を起床させた上で中断する。
9. **シミュレーション入力境界**: `duplicatePairs * 2 > totalRequests` となる不正指定は `400 VALIDATION_ERROR` として拒否する。
