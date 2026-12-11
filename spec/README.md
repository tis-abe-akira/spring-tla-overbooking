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

## ロック待ちと受付調停の優先制御（追い越し上限 `K = 3`）

- 待機キューでは原則として `PREMIUM` を `STANDARD` より先に処理する。
- 飢餓（Starvation）を防ぐため、待機中の `STANDARD` が後続の `PREMIUM` に追い越された回数 `overtakenCount` を記録する。
- `overtakenCount` が追い越し上限 `K = 3` に達した `STANDARD` が先頭側にある場合、後続の `PREMIUM` にそれ以上追い越させず、その `STANDARD` を優先処理する。
- 複数ワーカーが同時に `version` 楽観ロック（CAS）で衝突した場合、空き枠が残っている状態で `409` に落とさず、待機キュー先頭へ戻して内部リトライで再判定する。

## 同一人物の重複予約禁止

- 前後の空白を除去して正規化した `guestName` が一致するリクエストは同一人物とみなす。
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
