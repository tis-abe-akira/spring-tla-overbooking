# テスト計画書 (04-test-plan.md)

## 1. テスト方針

JUnit 5 と Spring Boot 標準テスト (`spring-boot-starter-webmvc-test`) を用い、公開インタフェースと観測可能な振る舞いに着目した単体テストおよび統合テストを実施する。

## 2. 単体テストシナリオ (`src/test/...`)

### 2.1 `AdmissionQueueTest` (飢餓防止付き優先キュー)

| ID | テストケース | 検証内容 |
| --- | --- | --- |
| UT-Q1 | `PREMIUM` による `STANDARD` の追い越し | 許可数 1 を保持した状態で `S1`, `S2` を待機させ、続いて `P1` を投入すると、`P1` が `S1`, `S2` より先に許可を取得すること。 |
| UT-Q2 | `K = 3` 追い越し上限の遵守 | 待機中 `S1` に対して `P1`, `P2`, `P3` は追い越すが、4 件目の `P4` は `S1` を追い越さず、`S1` が `P4` より先に取得すること。 |
| UT-Q3 | 先頭 `STANDARD` が上限到達後の途中 `STANDARD` 追い越し | `[S1(overtakes=3), S2(overtakes=2)]` の状態で `P4` が到着したとき、`P4` は `S1` の後ろ・`S2` の前に配置され、`S1` は 3 を超えないこと。 |
| UT-Q4 | 同一ティア内の FIFO 順序維持 | 複数の `PREMIUM` 同士、および複数の `STANDARD` 同士は到着順で取得されること。 |
| UT-Q5 | 待機中の割り込み安全性 | 待機中のスレッドに `interrupt()` を送った際、`InterruptedException` で待機列から除去され、後続スレッドが正常に許可を取得できること。 |
| UT-Q6 | 複数同時許可数 (`M = 4`) での不変条件 | 多数の Virtual Threads を並行投入し、同時実行数が常に `<= M` であり全スレッドがデッドロックせず完了すること。 |

### 2.2 `EventCapacityPolicyTest` (ドメイン容量判定・入力正規化)

| ID | テストケース | 検証内容 |
| --- | --- | --- |
| UT-D1 | 基本枠とバッファ枠の境界判定 | `reservedCount = 99` で `STANDARD`/`PREMIUM` 双方許可、`100` で `STANDARD` 拒否・`PREMIUM` 許可、`109` で `PREMIUM` 許可、`110` で双方拒否。 |
| UT-D2 | `guestName` の `trim()` 正規化と `tier` 既定値 | `"  Alice  "` が `"Alice"` に正規化され、`tier = null` が `STANDARD` になること。 |

## 3. 統合テストシナリオ (Spring Boot + H2 + MockMvc / HTTP)

### 3.1 `OverbookingApiIntegrationTest` (REST API / RFC 9457 / 境界値)

| ID | テストケース | 検証内容 |
| --- | --- | --- |
| IT-A1 | 初期シード取得 (`GET /api/events`, `GET /api/events/1`) | ID `1` `"Overbooking Policy Workshop"`, `capacity=100`, `overbookingLimit=10`, `maxAllowed=110` が返ること。 |
| IT-A2 | 予約成功とデフォルトティア (`POST /reservations`) | `tier` 省略時に `STANDARD` で `201 Created`、前後空白付き `guestName` がトリムされて保存されること。 |
| IT-A3 | バリデーションエラー (`400 VALIDATION_ERROR`) | `guestName` が `""` / `"   "` / `null`、不正 `tier` (`"VIP"`)、不正パス変数 (`/api/events/abc`) で RFC 9457 `ProblemDetail` (`errorCode = "VALIDATION_ERROR"`) が返ること。 |
| IT-A4 | 未存在イベント (`404 EVENT_NOT_FOUND`) | 存在しない `eventId = 999` への GET / POST / simulate / reset で `404` (`EVENT_NOT_FOUND`) が返ること。 |
| IT-A5 | 逐次重複予約の拒否 (`409 DUPLICATE_RESERVATION`) | `"Alice"` 登録後に `"  Alice "` で再申込すると `409 DUPLICATE_RESERVATION` になり、`reservedCount` が増えないこと。 |
| IT-A6 | `STANDARD` 満席後の `PREMIUM` オーバーブッキング枠利用 | `STANDARD` 100 件確定後、101 件目の `STANDARD` は `409 EVENT_CAPACITY_EXCEEDED`、続く `PREMIUM` 10 件は `201 Created` (`slotNumber` 101..110)、11 件目の `PREMIUM` は `409 EVENT_CAPACITY_EXCEEDED` になること。 |
| IT-A7 | リセット API (`POST /api/events/1/reset`) | 予約確定後にリセットすると `reservedCount=0`, `version=0`, `reservations=[]` に戻り、同じ `guestName` で再予約できること。 |
| IT-A8 | 予約キャンセル (`POST /reservations/{id}/cancel`) | 確定済み予約をキャンセルすると `200 OK` (`status=CANCELLED`, `cancelledAt!=null`) となり、`reservedCount` と `actualReservationCount` が 1 減って `reservations` 一覧から除外されること。 |
| IT-A9 | キャンセル後の同一ゲスト再予約・複数回キャンセル | 予約 → キャンセル → 同一 `guestName` (前後空白付き含む) で再予約 → 再キャンセルが成功し、`duplicateGuestCount == 0` かつ `countConsistent == true` を維持すること。 |
| IT-A10 | キャンセルによる空き枠のティア別再開放 | 100 `STANDARD` + 10 `PREMIUM` 満席 (`110`) から 1 `STANDARD` キャンセル後の `109` では `STANDARD` は拒否・`PREMIUM` は許可され、さらに `99` までキャンセルすると `STANDARD` も再予約可能になること。 |
| IT-A11 | キャンセル異常系 (`404` / `409` / `400`) | 未存在 `eventId` で `404 EVENT_NOT_FOUND`、未存在または他イベント所属 `reservationId` で `404 RESERVATION_NOT_FOUND`、既キャンセル予約の再キャンセルで `409 RESERVATION_ALREADY_CANCELLED`、非数値 `reservationId` で `400 VALIDATION_ERROR` が返ること。 |

### 3.2 `ConcurrencyIntegrationTest` (並行ダブルサブミット & Virtual Threads バースト)

| ID | テストケース | 検証内容 |
| --- | --- | --- |
| IT-C1 | 同一ゲストの同時ダブルサブミット (50 スレッド) | 同一 `guestName` を 50 本の Virtual Threads で同時送信したとき、1 件のみ `201 Created`、残り 49 件が `409 DUPLICATE_RESERVATION` となり、`actualReservationCount == 1`, `duplicateGuestCount == 0` であること。 |
| IT-C2 | 楽観ロック競合時の自動リトライ検証 | 残枠が十分ある状態で 40 本の異なるゲストが同時予約したとき、全 40 件が誤った `409` を返さず `201 Created` で確定すること。 |
| IT-C3 | 境界 (`reservedCount = 99`) での `STANDARD` と `PREMIUM` 競合 | 残枠 1 の状態で複数の `STANDARD` と `PREMIUM` が同時突入しても `bufferViolationsCount == 0` かつ `countConsistent == true` を保つこと。 |
| IT-C4 | `POST /api/events/1/simulate` バーストテスト (`200` 件, `5% PREMIUM`, `10` 重複ペア) | `totalRequests = 200` 実行後、`confirmedCount + rejectedCapacityCount + rejectedDuplicateCount == 200`, `otherErrorCount == 0`, `confirmedCount <= 110`, `eventDetail.countConsistent == true`, `duplicateGuestCount == 0`, `bufferViolationsCount == 0`, `standardConfirmedCount <= 100` が成立すること。 |
| IT-C5 | 不正なシミュレーション要求 (`duplicatePairs * 2 > totalRequests`) | `400 VALIDATION_ERROR` が返ること。 |
| IT-C6 | 同一予約への同時二重キャンセル (30 スレッド) | 30 本の Virtual Threads が同一 `reservationId` を同時キャンセルしたとき、1 件のみ成功、29 件が `ReservationAlreadyCancelledException` となり、`reservedCount` が正確に 1 だけ減り `countConsistent == true` を維持すること。 |
| IT-C7 | キャンセル + 同一ゲスト再予約 + 200 並列バースト混在 | 既存の確定予約キャンセル・同一ゲスト再予約・200 並列予約バーストを同時実行しても、`0 <= reservedCount <= 110`, `countConsistent == true`, `duplicateGuestCount == 0`, `bufferViolationsCount == 0`, `standardConfirmedCount + premiumConfirmedCount == actualReservationCount`, 例外・リトライ枯渇 `0` を満たすこと。 |

## 4. 完了基準

1. `docs/sdd/01..04` の仕様レビューが完了し、エッジケースの漏れがないこと。
2. `./gradlew test` が全テスト成功 (失敗 0, スキップ 0) で終了すること。
3. すべての不変条件 (`INV-1` 〜 `INV-6`) が統合テストおよびシミュレーションテストで満たされること。
