# spring-overbooking-lab

オーバーブッキングポリシー（定員超過・予備枠侵入・重複予約・飢餓の防止）を題材に、TLA+ による形式検証（モデル検査）と Spring Boot の決定論的ゲート（優先待機キュー・楽観ロック・エラーカタログ・構造化ログ・ArchUnit・Spotless・jqwik・PITest）の効果を比較体感する実験リポジトリです。

ガードなしの `backend-naive`（ポート 8081）とガードありの `backend-guarded`（ポート 8082）の 2 つのバックエンドを 1 リポジトリに同居させ、TLA+ モデル検査、自動テストとミューテーションテスト、共通ブラウザ UI の 3 層で挙動の差を確認できます。DB には各バックエンド独立の H2 インメモリ DB を使うため、Docker や外部 PostgreSQL なしで動作します。

仕様メモから TLA+、実装、答え合わせ、業務仕様書までの全体の流れは [docs/flow.md](docs/flow.md) にまとめています。

## ドメイン仕様と不変条件（v2）

詳細なポリシー仕様、エラーカタログ、構造化ログ仕様は [spec/README.md](spec/README.md) にまとめています。

- **イベント枠 (`events`)**: `id`, `name`, `capacity`（正式枠 100）, `overbooking_limit`（予備枠 10、合計上限 `maxAllowed = 110`）, `reserved_count`, `version`
- **予約 (`reservations`)**: `id`, `event_id`, `guest_name`, `tier`（`PREMIUM` / `STANDARD`）, `created_at`
- **申込者ランクと予備枠**: 比率は `PREMIUM` 5% / `STANDARD` 95%。正式枠 `100` は全員に開放し、予備枠 `+10` は `PREMIUM` のみに開放する。
- **優先待機キューと無飢餓（追い越し上限 `K = 3`）**: 待機キューでは `PREMIUM` を優先するが、先頭側の `STANDARD` が後続の `PREMIUM` に `K = 3` 回追い越されたら次は必ずその `STANDARD` を通す（`BoundedOvertakes`）。待機キューはイベントごとに独立している。楽観ロック（CAS）の一時競合は `409` で落とさずキュー先頭へ戻し、TLA+ モデルと同じく回数上限なしで内部リトライする（CAS の空振りは別リクエストの確定を意味するため、リトライ回数は合計上限で自然に有界になる）。
- **同一人物の重複予約禁止**: Unicode 正規化（NFKC）で全角・半角をそろえ、前後空白を除去（`strip()`）した `guestName` ごとに 1 イベント最大 1 件とする。全角スペースだけの名前は `400 VALIDATION_ERROR` で拒否する。`backend-guarded` は DB の `UNIQUE (event_id, guest_name)` 制約とトランザクション内判定で防ぎ、`backend-naive` は非ロックの `SELECT COUNT(*)` による TOCTOU のため重複当選が発生する。
- **安全不変条件**:
  - `reserved_count <= capacity + overbooking_limit`（どの瞬間も合計上限 110 を超えない）
  - 正式枠 `100` を超える予備枠に `STANDARD` が入らない（`BufferReservedForPremium`）
  - 正規化済み `guestName` が 1 イベント内に重複しない（`NoDuplicateGuest`）
  - どの待機リクエストも `K = 3` 回を超えて追い越されない（`BoundedOvertakes`）
  - `reserved_count` と `reservations` テーブルの実件数が一致する

## 技術スタック

- **Java**: 25（`temurin-25`、Virtual Threads 使用）
- **Spring Boot**: 4.1.2（`spring-boot-starter-webmvc`、`spring-boot-starter-jdbc`、`spring-boot-starter-validation`、標準搭載の Logstash JSON 構造化ログ）
- **DB**: H2 インメモリ DB（`jdbc:h2:mem:naive` / `jdbc:h2:mem:guarded`）
- **ビルド**: Gradle 9.2.1（マルチプロジェクト構成、`./gradlew` 同梱）
- **ツール・タスク管理**: `mise`（`mise.toml`）
- **形式検証**: TLA+ / PlusCal（`tla2tools.jar` `v1.8.0`）
- **ガード（`backend-guarded` のみ）**:
  - `PriorityAdmissionQueue`（`K = 3`）と `JdbcClient` 楽観ロック（CAS）および `UNIQUE (event_id, guest_name)`
  - エラーカタログ `OverbookingErrorCode`（5 種）+ UTF-8 `messages.properties` / `messages_en.properties` + RFC 9457 `ProblemDetail`（`errorCode`, `messageKey`）
  - 構造化ログカタログ `OverbookingLogEvent`（7 種、`PRODUCTION` / `DIAGNOSTIC_DEBUG` 分離）+ `RequestTraceFilter`（`X-Request-Id` と MDC）
  - Spotless 8.12.0、ArchUnit 1.5.1（5 ルール）、jqwik 1.10.2、PITest 1.30.2（プラグイン 1.19.0）
- **フロントエンド**: React 19、Vite 8、TypeScript 5.9、TanStack Router、TanStack Query、Vitest

## リポジトリ構成

```text
spring-overbooking-lab/
├── mise.toml                 # ツール定義 (Java 25 / Node 24) と実験タスク一式
├── settings.gradle.kts       # Gradle マルチプロジェクト定義
├── gradlew                   # Gradle Wrapper (9.2.1)
├── spec/                     # v2 仕様書、TLA+ / PlusCal モデル、TLC 実行スクリプト
│   ├── README.md             # v2 ポリシー仕様 + エラーカタログ + 構造化ログ仕様
│   ├── run-tlc.sh
│   ├── OverbookingBug.tla    # TOCTOU で重複・超過・予備枠侵入が起きるモデル
│   ├── OverbookingBug.cfg
│   ├── OverbookingSafe.tla   # 優先待機キュー + CAS + 重複防止の安全モデル
│   └── OverbookingSafe.cfg
├── backend-naive/            # [ガードなし] ポート 8081 / 非ロック TOCTOU / 優先制御・UNIQUE なし
├── backend-guarded/          # [ガードあり] ポート 8082 / K=3 優先キュー / CAS / カタログ / 各種ゲート
├── frontend/                 # [共通画面] 8081 / 8082 の 200 件バースト比較・ドリルダウン UI
├── scripts/                  # 業務仕様書ドリフト検査 (spec-tool.mjs) とログ不変条件検査 (verify-log-trace.mjs)
└── docs/
    ├── spec/                 # 合意用の読み物仕様書・用語集・スクショ付き操作マニュアル (`write-business-spec`)
    ├── images/               # 記事アイキャッチと操作デモ GIF (demo-v2.gif)
    ├── evidence/             # 実測 DEBUG 構造化ログ証跡 (debug-trace-burst-200.jsonl)
    ├── flow.md               # 仕様メモから実装・答え合わせ・業務仕様書までの全体の流れ
    └── blog-draft.md         # 実験記録と技術解説の記事原稿
```

## セットアップ

`mise` がインストールされた環境で、リポジトリルートから次を実行します。

```bash
mise trust
mise install
mise run setup:tla
cd frontend && npm ci && cd ..
```

`mise run setup:tla` は `spec/.cache/tla2tools-v1.8.0.jar` をダウンロードして検証します。2 回目以降はキャッシュを再利用します。

## 実験の進め方

### 実験 1: TLA+ / PlusCal で並行バグと安全モデルをモデル検査する

まずは [spec/README.md](spec/README.md) で v2 仕様を確認したうえで、`spec/OverbookingBug.tla` と `spec/OverbookingSafe.tla` を開き、PlusCal のラベル分割（`Admit`・`Read`・`CasCommit`・`Release`）を見比べてください。

```bash
# 1. ガードなしモデル (TOCTOU で反例が出ることを確認)
mise run tlc:bug

# 2. ガードありモデル (有限範囲の全状態探索が通ることを確認)
mise run tlc:safe
```

確認するポイント:

- `mise run tlc:bug` は終了コード `12` で失敗し、5 状態の反例トレースで `NoDuplicateGuest` の TOCTOU 違反を検出します。
- `mise run tlc:safe` は終了コード `0`（所要 5 秒）で `233,220` 生成状態・`99,440` 固有状態（深さ 26）を全探索し、8 つの安全性不変条件（`WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、`BoundedOvertakes` 等）と `Termination` 活性をエラー 0 で通過します。
- TLC は `.cfg` で与えた最小スケール定数（`Capacity = 2`, `OverbookingLimit = 1`, `MaxOvertakes = 1`, `MaxConcurrentCommits = 2`, 重複名を含む 5 ワーカー）に対する網羅検査です。任意の人数に対する一般的証明ではないため、実装層では次の自動テスト群を重ねています。

### 実験 2: 自動テストとミューテーションテストで各ゲートを確認する

```bash
# ガードなし: 200 件バースト破綻とダブルサブミット重複を再現 (6 テスト)
mise run test:naive

# ガードあり: Spotless + ArchUnit (5 ルール) + jqwik + 単体/並行/ログ/TLA+ 照合テスト (53 テスト)
mise run test:guarded

# ガードあり: PITest ミューテーションテスト (閾値 85%)
mise run mutation:guarded

# フロントエンド: TypeScript 型チェック + Vitest (21 テスト)
mise run test:frontend
```

確認するポイント:

- `mise run test:naive` は 6 テストを実行し、200 並列バーストでの上限超過・重複当選・予備枠侵入、および同名ダブルサブミットの重複当選を再現します。
- `mise run test:guarded` は `./gradlew :backend-guarded:check` で Spotless と 53 件のテストを実行します。
  - **Spotless**: `palantirJavaFormat()`、`removeUnusedImports()`、`forbidWildcardImports()`
  - **ArchUnit (`ArchitectureTest`, 5 ルール)**: フィールドインジェクション禁止、Controller から Repository / `JdbcClient` への直接依存禁止、`@Transactional` の Service 層限定、汎用例外の直接スロー禁止、`errorMetadataCentralizedInErrorCatalog`（`DomainException` 継承先の `HttpStatus` / `URI` 依存禁止と Controller 層での `URI.create` 禁止）
  - **jqwik (`OverbookingPolicyPropertyTest`, 2 プロパティ)**: 任意の枠構成、5:95 分布、重複混在列に対する安全不変条件の検証
  - **単体・並行・構造化ログテスト**: `ErrorCatalogUnitTest` (3)、`LogCatalogUnitTest` (2)、`RequestTraceFilterUnitTest` (3)、`DomainPolicyUnitTest` (6)、`PrioritySchedulerUnitTest` (7)、`PriorityAdmissionQueueUnitTest` (10)、`ConcurrencyTest` (6)、`StructuredLoggingTest` (6)、`TlaConformanceUnitTest` (2)、`TraceRecordingTest` (1)
- `mise run mutation:guarded` は PITest で `159 / 162` 変異を殺傷（殺傷率 `98%`、行カバレッジ `240 / 248 = 97%`、未カバー変異 `0`）します。`OverbookingErrorCode`、`OverbookingLogEvent`、`RequestTraceFilter`、`AdmissionDecisionSnapshot`、`PriorityScheduler.dequeueNext`、`OverbookingPolicy`、`EventState` は 100% 殺傷です。
- `mise run test:frontend` は `tsc --noEmit`（エラー 0）と Vitest 21 テストを実行します。

### 実験 3: ブラウザ画面で 200 件バーストと同名 2 並列を比較する

3 つのターミナルで 2 つのバックエンドとフロントエンドを起動します。

```bash
# Terminal 1: ガードなしバックエンド (http://localhost:8081)
mise run dev:naive

# Terminal 2: ガードありバックエンド (http://localhost:8082)
mise run dev:guarded

# Terminal 3: フロントエンド (http://localhost:5173)
mise run dev:frontend
```

ブラウザで `http://localhost:5173` を開き、次の手順で操作します。

1. 上部アクションバーの **200件バースト (5:95)** をクリックします。
2. 左ペインの `backend-naive` (:8081) は 3 ゾーンの `CapacityGauge` が上限を突き抜け、実測例では `200 / 110`（`超過 +90`、`重複 10 名`、`予備枠侵入 91 件`）と表示されます。
3. 右ペインの `backend-guarded` (:8082) は `101 / 110` で停止し、4 セルの不変条件ストリップが `超過 0`・`重複 0`・`予備枠侵入 0`・`最大追い越し 3 / 3` を保ちます。2 行の `TierSummaryTable` で `PREMIUM`（10/10 確定、平均待機が短い）と `STANDARD`（91/190 確定、満席 409 と重複 409 で拒否）の差を確認できます。
4. 診断ストリップ右側の **?** ボタン（`HelpPopover`）で各不変条件の説明を開いたり、**予備枠へ PREMIUM 1件** CTA で満席後の予備枠受付を試したりできます。
5. 初期状態で閉じている `<details>` のドリルダウンを開くと、**違反ケース**、**優先追い越し**、**409 拒否内訳**、**全件検索** の 4 タブで個別リクエストの結果を確認できます。
6. **リセット** で初期状態に戻し、**同名2並列** をクリックします。`8081` は `DoubleSubmit-Alice` を 2 件確定（`重複 1 名`）しますが、`8082` は 1 件のみ確定し、もう 1 件を `HTTP 409`（`errorCode: DUPLICATE_RESERVATION`、`messageKey: error.overbooking.duplicate_reservation`）で拒否します。
7. 折りたたみの手動予約ドロワーから `STANDARD` / `PREMIUM` を選んで 1 件予約し、RFC 9457 `ProblemDetail` の応答内容も確認できます。

### 実験 4 (発展): ガードを意図的に壊す・DEBUG 判断スナップショットを見る

- **ArchUnit のフィードバック確認**: `backend-guarded` の `EventController.java` に `@Autowired` フィールドや `URI.create("urn:test")`、`throw new RuntimeException("test")` を一時的に追加して `mise run test:guarded` を実行します。違反理由と修正先のクラス・パッケージ名が失敗メッセージに出力されます。
- **TLA+ のミューテーション確認**: `spec/OverbookingSafe.tla` の `elsif version = observedVersion then` を `elsif TRUE then` に変えて `mise run tlc:safe` を実行します。`TypeOK` に隠されることなく `WithinAllowedLimit` などの安全性不変条件が直接失敗します。
- **DEBUG 判断スナップショットの観察**: `backend-guarded` は既定ログレベル `INFO` では `admission_decision_trace` と `commit_decision_trace` を 0 件に抑えます。次のように `DEBUG` を有効にして起動し、`X-Request-Id` や `Accept-Language: en` を付けてリクエストを送ると、Logstash JSON 形式で判断スナップショットと英語 `ProblemDetail` を確認できます。

```bash
LOGGING_LEVEL_COM_EXAMPLE_OVERBOOKING_GUARDED=DEBUG mise run dev:guarded
```

```bash
curl -i -X POST http://localhost:8082/api/events/1/simulate \
  -H 'Content-Type: application/json' \
  -H 'X-Request-Id: trace-debug-local' \
  -d '{"totalRequests":200,"premiumRatioPercent":5,"duplicatePairs":10,"resetBeforeRun":true}'

curl -i -X POST http://localhost:8082/api/events/1/reservations \
  -H 'Content-Type: application/json' \
  -H 'Accept-Language: en' \
  -d '{"guestName":"Bob","tier":"STANDARD"}'
```

- **実行ログのモデル合致検査**: 取得した構造化 JSON ログ（例: [docs/evidence/debug-trace-burst-200.jsonl](docs/evidence/debug-trace-burst-200.jsonl)）を `mise run logs:verify -- --file docs/evidence/debug-trace-burst-200.jsonl --require-debug` に通すと、全イベントのスキーマ、`BoundedOvertakes`、`BufferReservedForPremium`、`NoDuplicateGuest`、CAS 状態遷移、および集計との突合を事後検査できます。
- **合意用ドキュメントの鮮度検査**: コードや TLA+ を更新したあと `mise run spec:check -- --verify-freeze-unchanged` を実行すると、[docs/spec/](docs/spec/README.md) のどの仕様書や `human-freeze` ブロックを見直すべきかハッシュ差分で自動検知します。

### 実験 5: TLA+ と Java の対応を機械で検査する

仕様と実装の対応を、推論やレビューではなくツールで確かめます。詳細は [tools/tla2java/README.md](tools/tla2java/README.md) にあります。

```bash
# 純粋演算子: TLA+ から生成した Java と手書きの Java を、TLC が出した 6,574 ケースと照合する
mise run tla2java:check
./gradlew :backend-guarded:test --tests '*TlaConformanceUnitTest*'

# 並行処理: 実際に動かしたときのステップを記録し、TLC が仕様どおりに再生できるかを検査する
mise run trace:validate
```

確認するポイント:

- `trace:validate` は、Java の `StepProbe` が記録した `lane.enqueue` / `lane.admit` / `tx.read` / `tx.decide` / `lane.release` を、`tools/tla2java/trace/trace-mapping.properties` の対応表で `Enqueue` / `Admit` / `Read` / `CasCommit` / `Release` へ写し、TLC に再生させます。30 回すべてが受理されます。
- このゲートを作る過程で、仕様と実装の原子性のズレが 4 つ見つかり、仕様と実装を 1 対 1 に揃えました。うち 1 つは実害のあるバグでした。CAS 競合のあと、コミット枠の返却とキュー先頭への再投入が別々のステップだったため、その間に待機中の `PREMIUM` が追い越し回数に数えられずに出庫でき、追い越し上限 `K` が破れていました（TLC の反例と `PriorityAdmissionQueueUnitTest` で再現し、`releaseAndRequeue` で修正）。
- 4 つ目は、CI でまれに（記録の約 7%）並べ替えに失敗したことで見つかりました。仕様の `Read` はイベントの行と「その人が予約済みか」を一度に読みますが、Java は 2 回のクエリに分けていたため、その間に別の予約が確定すると、どの順番でも説明できない記録になりました。判定結果（`DUPLICATE`）は正しかったので実害はありませんでした。`EventRepository.findForCommit` で 1 回の SQL にまとめ、300 本の記録で失敗が 0 件になることを確かめています。

## CI（GitHub Actions）

`.github/workflows/ci.yml` が push と pull request ごとに次のゲートを強制します。

- `backend`: `./gradlew check`（Spotless、ArchUnit、jqwik、両バックエンドのテスト）のあと、記録した並行実行 30 回分のトレースが `OverbookingSafe` の振る舞いとして TLC で再生できること（`tools/tla2java/trace/validate.sh`）
- `mutation`: `./gradlew :backend-guarded:pitest`
- `frontend`: `npm ci` のあと `mise run test:frontend`（型検査と Vitest）
- `spec`: `tlc:safe` が全探索で通ること、`OverbookingBug` が不変条件違反（TLC 終了コード 12）を報告すること、PlusCal の翻訳結果がコミット済みであること、`tla2java:check`（生成コードと TLC 期待値テーブルが最新であること）、`spec:check`、`logs:verify:test`

## `backend-naive` と `backend-guarded` の比較

| 比較項目 | `backend-naive` (ポート 8081) | `backend-guarded` (ポート 8082) |
| --- | --- | --- |
| H2 インメモリ DB | `jdbc:h2:mem:naive;DB_CLOSE_DELAY=-1` | `jdbc:h2:mem:guarded;DB_CLOSE_DELAY=-1` |
| 予約更新と重複判定 | `SELECT COUNT(*)` + 残数確認後に 40ms 待機して非ロック更新（TOCTOU） | `JdbcClient` による `version` 楽観ロック（CAS）+ DB `UNIQUE (event_id, guest_name)` |
| 待機キューと優先制御 | なし | `PriorityAdmissionQueue`（`PREMIUM` 優先、追い越し上限 `K = 3`、CAS 競合時は先頭再投入） |
| エラー設計 | `NaiveApiException` による個別 `ProblemDetail` | `OverbookingErrorCode`（5 種）+ `messages*.properties`（ja / en）+ RFC 9457 `ProblemDetail`（`errorCode`, `messageKey`） |
| 構造化ログ | 標準ログのみ | Spring Boot 4.1.2 Logstash JSON + `OverbookingLogEvent`（7 種、`PRODUCTION` / `DIAGNOSTIC_DEBUG` 分離）+ `RequestTraceFilter` |
| 品質ゲート | テスト 6 件のみ | Spotless + ArchUnit 5 ルール + jqwik 2 プロパティ + テスト 53 件 + PITest 98% (159/162) + TLA+ 照合（生成コード・TLC トレース検証）+ GitHub Actions CI |
| 200 並列バースト結果 (実測例) | `200 / 110`（超過 +90、重複 10 名、予備枠侵入 91 件） | `101 / 110`（超過 0、重複 0、予備枠侵入 0、最大追い越し 3 / 3、CAS リトライ 166 回） |

## 設計メモ

- **非トランザクション待機と単発 CAS コミットの分離**: `backend-guarded` では `PriorityAdmissionQueue` の待機を非トランザクションで行い、`ReservationCommitter` の単発 CAS 更新だけに `@Transactional` を付けています。待機中のスレッドが DB コネクションを占有しない構造です。`spec/OverbookingSafe.tla` のラベルはこの原子性に 1 対 1 で合わせています（`Admit` = レーンのロック内の出庫、`Read` と `CasCommit` = 同じトランザクション内の読み取りと判定、`Release` = レーンのロック内の枠返却）。
- **CAS 競合時の枠返却と再投入は 1 ステップ**: `PriorityAdmissionQueue.releaseAndRequeue` が、コミット枠の返却とキュー先頭への再投入を同じロック内で行います。別々に呼ぶと、キューから外れている間に待機中の `PREMIUM` が追い越し回数に数えられずに出庫でき、追い越し上限 `K` が破れます（TLC の反例と `PriorityAdmissionQueueUnitTest` で再現済み）。
- **ブラウザ 6 接続制限への対処**: Chromium 等のブラウザは HTTP/1.1 で同一オリジンあたり最大 6 接続に制限します。200 並列バーストは各バックエンドの `POST /api/events/{eventId}/simulate` で Java 25 Virtual Threads から一斉投入することで真の並行負荷を再現しています。一方で `同名2並列` は 2 接続で足りるためブラウザから直接同時送信します。

## コマンド・API リファレンス

### `mise` タスク一覧

| コマンド | 内容 |
| --- | --- |
| `mise run setup:tla` | `tla2tools.jar` (`v1.8.0`) をダウンロードしてキャッシュする |
| `mise run tlc:bug` | `spec/OverbookingBug.tla` のモデル検査を実行する (終了コード 12 想定) |
| `mise run tlc:safe` | `spec/OverbookingSafe.tla` のモデル検査を実行する |
| `mise run test:naive` | `backend-naive` のテスト (`./gradlew :backend-naive:test`) を実行する |
| `mise run test:guarded` | `backend-guarded` の検証 (`./gradlew :backend-guarded:check`: Spotless + ArchUnit + jqwik + テスト) を実行する |
| `mise run mutation:guarded` | `backend-guarded` の PITest ミューテーションテスト (`./gradlew :backend-guarded:pitest`) を実行する |
| `mise run test:frontend` | `frontend` の型チェック (`tsc --noEmit`) と Vitest を実行する |
| `mise run dev:naive` | `backend-naive` をポート 8081 で起動する |
| `mise run dev:guarded` | `backend-guarded` をポート 8082 で起動する |
| `mise run dev:frontend` | `frontend` の Vite 開発サーバーをポート 5173 で起動する |
| `mise run spec:extract` | TLA+、Java ドメイン/API/カタログ、Frontend コンポーネントの事実を JSON 抽出する |
| `mise run spec:hash` | 監視対象ファイルの 12 文字ハッシュを計算する |
| `mise run spec:check` | `docs/spec/` の鮮度と `human-freeze` ブロックの整合性を検査する |
| `mise run spec:confirm-freeze` | レビュー済みの `human-freeze` ブロックの `verified-hash` を更新する |
| `mise run logs:verify` | 構造化 JSON ログを `OverbookingLogEvent` スキーマと TLA+ 不変条件に照らして事後検査する |
| `mise run logs:verify:test` | `scripts/verify-log-trace.mjs` の単体テストを実行する |
| `mise run tla2java:gen` | `OverbookingSafe` の純粋演算子から Java（`GeneratedPriorityScheduler`）を生成する |
| `mise run tla2java:table` | 照合テスト用の TLC 期待値テーブルを作り直す |
| `mise run tla2java:check` | 生成コードと TLC 期待値テーブルが最新かを検査する |
| `mise run trace:validate` | 並行実行を記録し、各回が `OverbookingSafe` の振る舞いとして再生できるかを TLC で検査する |

### REST API（8081 / 8082 共通）

| メソッドとパス | 役割 |
| --- | --- |
| `GET /api/events` | イベント一覧を取得する |
| `GET /api/events/{eventId}` | イベント詳細・不変条件ステータス (`overbooked`, `countConsistent`, `duplicateGuestCount`, `bufferViolationsCount`)・予約一覧を取得する |
| `POST /api/events/{eventId}/reservations` | 予約を作成する（`{"guestName": "Alice", "tier": "STANDARD"}`。`tier` は `STANDARD` または `PREMIUM`、省略時は `STANDARD`） |
| `POST /api/events/{eventId}/simulate` | Java 25 Virtual Threads で並列バーストを実行する（既定: `totalRequests=200`, `premiumRatioPercent=5`, `duplicatePairs=10`, `resetBeforeRun=true`） |
| `POST /api/events/{eventId}/reset` | 対象イベントの予約数・`version`・予約一覧を初期状態へリセットする |

`backend-guarded`（8082）では次の HTTP ヘッダーに対応しています。

- `X-Request-Id`: 任意のトレース ID（英数字と `._:-`、最大 64 文字）を受け取り、レスポンスヘッダーおよび構造化ログの MDC（`requestId`）へ反映する。未指定または不正値の場合は UUID を自動発行する。
- `Accept-Language`: `en` を指定すると RFC 9457 `ProblemDetail` の `title` と `detail` を `messages_en.properties` から返す（既定は日本語 `messages.properties`）。

## 実験用ブランチ（`main` にマージしないもの）

比較実験のために残しているブランチです。どれも `main` にはマージせず、参照用に置いています。

| ブランチ | 分岐元 | 中身 | 結果の記録 |
|---|---|---|---|
| `exp/sdd-only` | なし（orphan） | `main` のコードを一切参照せず、SDD（要件・設計ドキュメントとテスト）だけで予約キャンセル機能を作った対照群 | [docs/blog-draft.md](docs/blog-draft.md) の予約キャンセル対照実験 |
| `exp/formal-cancel` | PR #15 マージ後の `main` | 同じキャンセル機能を、TLA+ モデルと決定的ゲート（jqwik、PITest、ArchUnit、`spec:check` など）を通して作った実験群 | 同上 |
| `exp/no-tla-interleaving` | PR #19 マージ後の `main` | TLA+ を使わず、Java のアサートと [Fray](https://github.com/cmu-pasta/fray) でスレッドの実行順を探索して、CAS 再試行時の追い越し上限バグを見つけられるか試したもの | ブランチ内の README「実験 6」 |
| `exp/skill-effect` | `docs/experiment-branches` に PR #21 の修正を取り込んだもの | スキル `formalize-spec` / `implement-from-spec` に従って、AI エージェントに「満席なら待機キューに入る前に 409 を返す」ルールを追加させたもの | ブランチ内の [docs/experiments/skill-effect.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/skill-effect/docs/experiments/skill-effect.md) |
| `exp/skill-effect-control` | 同上 | 同じ課題を、スキルなし（スキルのファイルも削除）でやらせた対照群 | 同上 |
| `exp/sleeping-barber` | `feat/generic-skills`（PR #22） | 題材に依存しない形にしたスキルを、そのまま別の題材（居眠り床屋）に使ったもの。仕様メモから TLA+、Java、テストまで作った | ブランチ内の [barbershop/EXPERIMENT.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber/barbershop/EXPERIMENT.md) |
| `exp/sleeping-barber-v2` | なし（orphan） | PR #23 で改善したスキルと仕様メモだけを、前提知識のないサブエージェント 2 体に別々に渡し、居眠り床屋を作らせたもの。判定基準は実行前に固定し、実験者がゲートの再実行とバグの仕込みで検査した。結論は「有効」 | ブランチ直下の [README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber-v2/README.md) |

`exp/no-tla-interleaving` の要点です。

- 修正前の挙動に一時的に戻すと、Fray は 4 回とも 1〜5 回目で反例を出しました。普通のスレッドで同じテストを 2,000 回繰り返した場合は、6 回中 2 回見逃しました。
- テストはバグを知ったあとに書いたので、比較は公平ではありません。
- Fray はまだ 0.x の研究ツールで、ビルド時に JDK をダウンロードします。そのため `main` には入れていません。
