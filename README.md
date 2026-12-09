# spring-overbooking-lab

「オーバーブッキングポリシー（定員超過防止）」を題材に、TLA+ による形式検証（モデル検査）と Spring Boot の決定論的ガード（楽観ロック・ArchUnit・Spotless・jqwik）の効果を比較体感する教材リポジトリです。

ガードなしの `backend-naive`（ポート 8081）とガードありの `backend-guarded`（ポート 8082）の 2 つのバックエンドを 1 リポジトリに同居させ、TLA+ モデル検査・自動テスト・共通ブラウザ画面の 3 層で挙動の差を確認できます。DB には各バックエンド独立の H2 インメモリ DB を使うため、Docker や外部 PostgreSQL なしで動作します。

## ドメイン仕様と不変条件

- **イベント枠 (`events`)**: `id`, `name`, `capacity`（定員 5）, `overbooking_limit`（許容オーバーブッキング枠 1、上限計 6）, `reserved_count`, `version`
- **予約 (`reservations`)**: `id`, `event_id`, `guest_name`, `created_at`
- **不変条件**:
  - `reserved_count <= capacity + overbooking_limit`（どの瞬間も許容上限 6 を超えない）
  - `reserved_count` と `reservations` テーブルの実件数が一致する

## 技術スタック

- **Java**: 25（`temurin-25`）
- **Spring Boot**: 4.1.2（`spring-boot-starter-webmvc` / `spring-boot-starter-jdbc`）
- **DB**: H2 インメモリ DB（`jdbc:h2:mem:naive` / `jdbc:h2:mem:guarded`）
- **ビルド**: Gradle 9.2.1（マルチプロジェクト構成、`./gradlew` 同梱）
- **ツール・タスク管理**: `mise`（`mise.toml`）
- **形式検証**: TLA+ / PlusCal（`tla2tools.jar` `v1.8.0`）
- **ガード（`backend-guarded` のみ）**: `JdbcClient` 楽観ロック、RFC 9457 `ProblemDetail`、Spotless 8.12.0、ArchUnit 1.5.1、jqwik 1.10.2
- **フロントエンド**: React 19、Vite 8、TypeScript 5.9、TanStack Router、TanStack Query、Vitest

## リポジトリ構成

```text
spring-overbooking-lab/
├── mise.toml                 # ツール定義 (Java 25 / Node 24) と実験タスク一式
├── settings.gradle.kts       # Gradle マルチプロジェクト定義
├── gradlew                   # Gradle Wrapper (9.2.1)
├── spec/                     # TLA+ / PlusCal 仕様と TLC 実行スクリプト
│   ├── run-tlc.sh
│   ├── OverbookingBug.tla    # TOCTOU で上限超過の反例が出るモデル (日本語コメント付き)
│   ├── OverbookingBug.cfg
│   ├── OverbookingSafe.tla   # 楽観ロック (CAS) で不変条件を満たすモデル (日本語コメント付き)
│   └── OverbookingSafe.cfg
├── backend-naive/            # [ガードなし] ポート 8081 / TOCTOU バグあり / ArchUnit・Spotless・jqwik なし
├── backend-guarded/          # [ガードあり] ポート 8082 / 楽観ロック / ArchUnit / Spotless / jqwik
└── frontend/                 # [共通画面] 8081 / 8082 の並列比較・単体切替 UI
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

### 実験 1: TLA+ / PlusCal で並行バグと楽観ロックをモデル検査する

両モデルには TLA+ 初心者向けの日本語コメントを記載しています。まずは `spec/OverbookingBug.tla` と `spec/OverbookingSafe.tla` を開き、PlusCal のラベル分割（`CheckCapacity` と `CommitReservation`、`ReadEvent` と `CheckAndCommit`）を見比べてください。

```bash
# 1. ガードなしモデル (TOCTOU で反例が出ることを確認)
mise run tlc:bug

# 2. ガードありモデル (有限範囲の全状態探索が通ることを確認)
mise run tlc:safe
```

確認するポイント:

- `mise run tlc:bug` は終了コード `12` で失敗し、`Error: Invariant WithinAllowedLimit is violated.` と 9 状態の反例トレースを出力します。2 つのワーカーがともに `reservedCount = 2` を読み取った後に確定処理へ進み、上限 3 (`Capacity = 2`, `OverbookingLimit = 1`) を超えて `reservedCount = 4` に達します。
- `mise run tlc:safe` は終了コード `0` で `Model checking completed. No error has been found.`（1,485 状態生成、920 固有状態）を出力します。`WithinAllowedLimit`、`VersionMatchesReservedCount`、`ConflictImpliesProgress`、`FullImpliesCapacityReached` の全不変条件を満たします。
- 両モデルの `ASSUME` は `Cardinality(Workers) > MaxAllowed` を要求するため、ワーカー数不足で検査が空振りする設定ミスを防ぎます。TLC は `.cfg` で与えた有限範囲に対する網羅検査であり、任意の人数に対する一般的証明ではない点も意識してください。

### 実験 2: 自動テストで両バックエンドの差とガードを確認する

```bash
# ガードなし: 10 スレッド同時予約で上限 6 を超えることをテストで可視化
mise run test:naive

# ガードあり: Spotless + ArchUnit (4 ルール) + jqwik (2 プロパティ) + 同時実行テスト
mise run test:guarded

# フロントエンド: TypeScript 型チェック + Vitest (9 テスト)
mise run test:frontend
```

確認するポイント:

- `mise run test:naive` は `ConcurrencyTest` の 5 件を実行し、10 並列 HTTP 予約で `reservedCount = 10`・`actualReservationCount = 10`・`overbooked = true` となる TOCTOU 破綻を再現します。
- `mise run test:guarded` は `./gradlew :backend-guarded:check` を実行し、次の 4 層をすべて検査します。
  - **Spotless**: `palantirJavaFormat()`、`removeUnusedImports()`、`forbidWildcardImports()`
  - **ArchUnit (`ArchitectureTest`)**: フィールドインジェクション禁止、Controller から Repository / `JdbcClient` への直接依存禁止、`@Transactional` の Service 層限定、汎用例外の直接スロー禁止（各 `.because()` に代替クラスとパッケージ名を明記）
  - **jqwik (`OverbookingPolicyPropertyTest`)**: 任意の定員 (0〜50)・許容枠 (0〜20)・新旧 version が混在する予約列 (最大 100 件) に対し、1,000 試行すべてで不変条件が保たれることを検証
  - **`ConcurrencyTest`**: 10 並列単発バーストでの上限遵守と RFC 9457 `ProblemDetail` (`409 Conflict`) 返却、競合リトライ付き 10 並列での厳密な 6 件確定・4 件拒否、および `400` / `404` の `ProblemDetail` 応答を検証

### 実験 3: ブラウザ画面で「同時 10 件予約アタック」を比較する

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

1. 既定の **並列比較** モードで **両バックエンドへ同時10件アタック** をクリックします。
2. 左ペインの `backend-naive` (:8081) が **オーバーブッキング発生！** となり、予約数 `10 / 6`（超過 `+4`）で赤バーが伸びることを確認します。
3. 右ペインの `backend-guarded` (:8082) が上限 `6` 以内を保ち、競合したリクエストが `HTTP 409` の RFC 9457 `ProblemDetail`（`OPTIMISTIC_LOCK_CONFLICT`）として拒否されることを確認します。
4. もう 1 回右ペインの **同時10件予約アタック** を押すと上限 6 に達して **満席（上限遵守）** になり、`EVENT_CAPACITY_EXCEEDED` が返ることを確認します。
5. **両方リセット** で初期状態 (`0 / 6`, `v0`) に戻し、上部トグルで **ガードなし (8081)** / **ガードあり (8082)** の単体表示や **1件予約** フォームも試せます。

### 実験 4 (発展): ガードを意図的に壊してフィードバックを見る

- **ArchUnit のフィードバック確認**: `backend-guarded` の `EventController.java` に `@Autowired` フィールドや `EventRepository` 依存、または `throw new RuntimeException("test")` を一時的に追加して `mise run test:guarded` を実行します。違反理由と修正先のクラス・パッケージ名がテスト失敗出力に表示されます。
- **TLA+ のミューテーション確認**: `spec/OverbookingSafe.tla` の `elsif version = observedVersion then` を `elsif TRUE then` に変えて `mise run tlc:safe` を実行します。`TypeOK` に隠されることなく `WithinAllowedLimit` が直接失敗することを確認できます。

## `backend-naive` と `backend-guarded` の比較

| 比較項目 | `backend-naive` (ポート 8081) | `backend-guarded` (ポート 8082) |
| --- | --- | --- |
| H2 インメモリ DB | `jdbc:h2:mem:naive;DB_CLOSE_DELAY=-1` | `jdbc:h2:mem:guarded;DB_CLOSE_DELAY=-1` |
| 予約更新ロジック | 残数読取 → 50ms 待機 → 非ロック更新 (TOCTOU) | `JdbcClient` による `WHERE id = :id AND version = :expectedVersion AND reserved_count < capacity + overbooking_limit` |
| 競合・エラー応答 | `ResponseStatusException` | RFC 9457 `ProblemDetail` (`application/problem+json`, `errorCode` 付き) |
| Spotless | なし | `palantirJavaFormat` / `removeUnusedImports` / `forbidWildcardImports` |
| ArchUnit | なし | 4 ルール（AI エージェント向け修正指示を `.because()` に記述） |
| jqwik | なし | 純粋ドメイン `OverbookingPolicy` のプロパティベーステスト |
| 10 並列予約の結果 | 上限 6 を超えて 10 件確定 (`overbooked = true`) | 上限 6 以内で確定し残りは `409 Conflict` (`overbooked = false`) |

## 設計メモ

- **楽観ロックと条件付きカウンタ更新の違い**: 単一カウンタだけを守る実務設計であれば `UPDATE events SET reserved_count = reserved_count + 1 WHERE id = ? AND reserved_count < ?` の方が競合リトライ不要で簡潔です。本教材では複数カラムの整合や状態遷移にも応用できる楽観ロック (`version` による CAS) を意図的に選び、`spec/OverbookingSafe.tla` と実装の 1 対 1 対応を学べるようにしています。
- **ブラウザの HTTP/1.1 同時接続数上限への対処**: Chromium 等のブラウザは HTTP/1.1 で同一オリジンあたり最大 6 接続に制限します。上限 6 のイベントに対し単一オリジンへ 10 件送ると 6 件＋4 件に直列化され、`backend-naive` の TOCTOU 破綻が隠れてしまいます。`frontend/src/api/client.ts` はローカル実行時の 10 連打のみ `localhost:<port>` と `127.0.0.1:<port>` に 5 件ずつ分散送信し、ブラウザ単体でも 10 件が同時到達するようにしています。

## コマンド・API リファレンス

### `mise` タスク一覧

| コマンド | 内容 |
| --- | --- |
| `mise run setup:tla` | `tla2tools.jar` (`v1.8.0`) をダウンロードしてキャッシュする |
| `mise run tlc:bug` | `spec/OverbookingBug.tla` のモデル検査を実行する (終了コード 12 想定) |
| `mise run tlc:safe` | `spec/OverbookingSafe.tla` のモデル検査を実行する |
| `mise run test:naive` | `backend-naive` のテスト (`./gradlew :backend-naive:test`) を実行する |
| `mise run test:guarded` | `backend-guarded` の検証 (`./gradlew :backend-guarded:check`: Spotless + ArchUnit + jqwik + テスト) を実行する |
| `mise run test:frontend` | `frontend` の型チェック (`tsc --noEmit`) と Vitest を実行する |
| `mise run dev:naive` | `backend-naive` をポート 8081 で起動する |
| `mise run dev:guarded` | `backend-guarded` をポート 8082 で起動する |
| `mise run dev:frontend` | `frontend` の Vite 開発サーバーをポート 5173 で起動する |

### REST API（8081 / 8082 共通）

| メソッドとパス | 役割 |
| --- | --- |
| `GET /api/events` | イベント一覧を取得する |
| `GET /api/events/{eventId}` | イベント詳細・不変条件ステータス (`overbooked`, `countConsistent`)・予約一覧を取得する |
| `POST /api/events/{eventId}/reservations` | 予約を作成する（`{"guestName": "Alice"}`） |
| `POST /api/events/{eventId}/reset` | 対象イベントの予約数・`version`・予約一覧を初期状態へリセットする |
