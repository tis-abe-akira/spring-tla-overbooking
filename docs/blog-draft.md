# LLM の推論レビューだけに頼らない開発。TLA+ と Java の決定論的ゲートで並行バグを潰す実験記録

![LLM の推論だけに頼らない！TLA+ × Java 決定論的ゲートで並行バグを潰す 5 層全体像](./images/eyecatch.jpg)

> **公開先:** [Qiita](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9)（公開済み。この文書は公開した記事の原稿です）
> **技術要素ごとの解説:** [docs/articles/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)
> **アイキャッチ画像元:** [Gemini 共有リンク](https://share.gemini.google/ePJf10A9kHJR)

---

## 1. はじめに（「Markdown 仕様書 × LLM レビュー」の限界）

AI コーディングエージェントの普及にともない、「仕様駆動開発（SDD: Spec-Driven Development）」やエージェント向け検証ループを取り入れる現場が増えました。自然言語の Markdown で要件・設計・タスクを詳しく書き、人間による確認と LLM-as-a-Judge（別プロンプトや別モデルによる推論レビュー）を重ねて、仕様とコードの精度を高めるやり方です。

私自身もこのやり方を試してきましたが、並行処理や状態遷移が絡む業務ロジックでは、**非構造化テキストで仕様を記述し推論でレビューするアプローチの限界**を感じる場面が増えました。

- 仕様書が数百行から数千行に膨らむと、人間は全行を精査しきれなくなり、LLM が出すレビュー結果にも妥当な指摘がある一方で、重大な見落としが起こる
- 「同時に大量のリクエストが来たらシステムはどう動くか」「優先キューで後続が割り込み続けたら、先頭で待つ利用者は飢餓状態（全く処理されない状態）にならないか」といった**組み合わせが爆発する問題**は、文章を読んで頭や LLM の推論だけで追うのに向いていない
- 推論レビューは確率的に動作するため、同じコードを読ませても実行するたびに判定がぶれる

そこで本記事では、**LLM の推論に頼って正しさを守るのではなく、検証の仕組みと決定論的なゲートで品質を守る**アプローチを取り上げ、Java 25 と Spring Boot 4.1.2 の[実験リポジトリ](https://github.com/tis-abe-akira/spring-tla-overbooking)で実際に構築して計測した結果をまとめます。

---

## 2. 今回の実験の仕様　（最初のバージョンから少し拡張した）

最初のバージョン（`v0.0.1`）では、「定員 5 + 許容オーバーブッキング枠 1 = 上限 6 を超えない」という比較的単純な仕様で実験しました。ところが作ってみてすぐ気づいたことがあります。

> 単一カウンタの上限チェックだけなら、更新処理は `UPDATE events SET reserved_count = reserved_count + 1 WHERE id = ? AND reserved_count < ?` の SQL 1 文で完結するため、わざわざ TLA+ や楽観ロックを持ち出す必要性が薄い。

形式手法や複数のテスト技法を使う価値が出るのは、**複数の制約が同時に絡み合う仕様**を扱う場面です。そこで v2 では次の 4 つの要件を追加しました（ポリシー・エラーカタログ・構造化ログ仕様の要点は [spec/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/README.md) の 77 行にまとめています）。

1. **枠構成（実務寄りの規模）:** 正式枠 `100` 席 + 予備（オーバーブッキング許容）枠 `10` 席 = 合計上限 `110` 席とし、1 回の実験で 200 並列のリクエストを同時投入する

2. **ランク別の予備枠解放:** 申込者を `PREMIUM`（5%）と `STANDARD`（95%）に分ける。正式枠 `100` 席は両ランクに開放するが、予備枠 `+10` 席は **`PREMIUM` にだけ開放**する
3. **ロック待ちでの優先制御と無飢餓（追い越し上限 `K = 3`）:** 競合して待機キューに入った場合、システムは `PREMIUM` の申込を `STANDARD` より先に処理する。ただし「`PREMIUM` が空になるまで `STANDARD` を常に待たせる」方式にするとバースト時に飢餓（Starvation）が起きるため、待機中の `STANDARD` が後続の `PREMIUM` に **3 回追い越されたら、次は追い越しを止めてその `STANDARD` を先に処理する**ルールを入れる
4. **同一人物の重複予約禁止:** 同名（前後の空白を除去した文字列が一致）の申込者は、1 イベントにつき最大 1 件しか予約できない（ダブルサブミット防止）

この仕様に対し、リポジトリには **わざと防御の穴を残した `backend-naive`（ポート 8081）** と **すべてのガードを組み込んだ `backend-guarded`（ポート 8082）** の 2 つを同居させ、同じ 200 並列バーストと同名 2 並列リクエストを送って挙動を比較できるようにしました。

---

## 3. 非構造化 Markdown 仕様と形式手法＋決定論的ゲートの比較

一般的な SDD のように非構造化 Markdown で詳細スペックを書き人間・LLM でレビューする方式と、今回の「コンパクトな仕様メモ + TLA+ モデル検査 + Java の決定論的テスト・ゲート」方式を比較すると、得意領域がはっきり分かれます。

| 観点 | 非構造化 Markdown 仕様 + LLM レビュー型 | 形式手法 (TLA+) + 決定論的ゲート型（今回） |
| --- | --- | --- |
| 仕様書の分量と保守性 | 網羅しようとすると文書が肥大化し、コードとの同期が崩れやすい | ポリシー・エラー・ログ仕様を `spec/README.md` の 77 行に絞り、並行仕様の核を `OverbookingSafe.tla`（384 行、自動変換部含む）に集約 |
| 抜け漏れ・並行バグの発見 | 人間・LLM の読み落としが起きる（確率的） | TLC が有限範囲の全インターリーブ（今回 99,440 固有状態）を約 5 秒で全探索（決定論的） |
| 実装の品質保証 | コードレビューやスポット的な単体テスト頼みになりやすい | jqwik、PITest、ArchUnit、Spotless、53 件の自動テストと 200 並列テスト、実ログ検証、さらに TLA+ と Java の突き合わせの多層ゲートで機械判定する |
| AI エージェントとの相性 | LLM や人間のレビュー指摘が曖昧だと、AI エージェントの修正が堂々巡りしやすい | ArchUnit の `.because()`、PITest の生存変異、TLC の反例トレースが、そのまま AI への具体的な修正指示になる |
| 導入のハードル | 低い（自然言語で誰でも書き始められる） | 中から高（TLA+ 記法やツール設定の学習コストがかかる） |
| 業務担当者との合意形成 | 得意（関係者がそのまま読める） | **弱点**（TLA+ の仕様書を直接読める関係者は少ない。6 章で対策を扱う） |

どちらかが一方的に優れているわけではありません。**業務の意図を関係者とすり合わせる入口では自然言語が強く、並行性・境界条件・構造ルールがコード上で破られていないことを保証する段階では決定論的ツールが圧倒的に強い**というのが、今回の実験で得た結論です。

---

## 4. 決定論的ゲートと実測結果

今回の `backend-guarded` では、1 つのツールにすべての検証を背負わせるのではなく、役割の違うゲートを重ねました（冒頭の図に示した 5 層に加えて、稼働後の実行ログを事後検査する層 6 と、TLA+ と Java の対応を機械で突き合わせる層 7 を追加しています）。

```text
[1] TLA+ / PlusCal (spec/)       : 並行プロトコルの安全性と無飢餓を小規模モデルで全状態探索する
[2] jqwik (Property-Based Test)  : 純粋ドメインロジックを 5:95 のランダム入力列で大量検証する
[3] PITest (Mutation Test)       : バイトコードへ意図的なバグを注入し、テスト群自体の検出力を測る
[4] ArchUnit / Spotless          : 層違反、エラー定義の分散、トランザクション境界漏れをビルド時に遮断する
[5] 200 並列実 DB テスト + 比較 UI : 実 SQL、DB UNIQUE 制約、Virtual Threads による実動作を検証する
[6] verify-log-trace (CLI)       : サーバーが出力した実構造化ログを、TLA+ 不変条件に照らして事後検査する
[7] tla2java / trace validation  : TLA+ の演算子と Java の答え、Java の実行記録と TLA+ のステップを突き合わせる
```

### 層 1: TLA+ / PlusCal（99,440 固有状態を約 5 秒で全探索）

TLA+ では、アプリと同じ 200 件ではなく最小スケール（正式枠 2 + 予備枠 1、追い越し上限 `MaxOvertakes = 1`、重複名 `"alice"` を含む 5 ワーカー、同時 CAS 実行枠 2）で全実行順序を探索しました。

- **ガードなし (`mise run tlc:bug`):** 終了コード `12`（0 秒）。わずか 5 状態の反例トレースで、`s1` と `s2`（どちらも `"alice"`）が未予約を確認した直後に両方確定してしまう `NoDuplicateGuest` の TOCTOU 違反を即座に検出しました
- **ガードあり (`mise run tlc:safe`):** 終了コード `0`（約 5 秒）。**233,220 生成状態・99,440 固有状態・深さ 26** を全探索し、8 つの安全性不変条件（`WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、`BoundedOvertakes`、`VersionMatchesReservedCount`、`FullImpliesTierLimitReached`、`DuplicateImpliesGuestBooked`、`TypeOK`）と無飢餓・終了性（`Termination`）のすべてをエラー 0 で通過しました。当初は 24,594 固有状態でしたが、後述の層 7 でモデルのステップを Java のロックや SQL の単位に合わせて分け直したため、状態数が増えています

#### 実験中の学び: 「書いただけで守っていない TLA+ 不変条件」に気づいた話

最初の `v0.0.1` では、同じ原子ステップ内で更新した 2 変数を比較する恒真な不変条件や、`TypeOK` の値域を `0..MaxAllowed` に狭めてしまったためにバグ混入時に本命の安全性不変条件より先に `TypeOK` が落ちてしまうミスがありました。レビューでこの罠に気づいてからは、**TLA+ 側にも到達可能性プローブ（5 分岐すべてに到達するか）とミューテーション検査（改変で狙った不変条件だけが落ちるか）**を当てるようにしました。

### 層 2・3: モデルから Java への翻訳（jqwik と PITest 変異殺傷率 98%）

ここで最も大事な問いが浮かびます。

> **「TLA+ のモデルが完全でも、Java の実装がグダグダになったら意味がないのでは？」**

その通りです。TLA+ が検証するのは抽象モデルであり、Java のバイトコードまでは検査しません。そこで本リポジトリでは、モデルと Java 実装のあいだで仕様が食い違わないよう、次の 3 つの対策を取りました。

1. **1 対 1 の構造対応:** `OverbookingSafe.tla` の純粋関数 `NextEligibleIndex` と `UpdateOvertaken` のロジックを、Spring 非依存の [PriorityScheduler.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/PriorityScheduler.java)（87 行）にそのまま対応づけて実装し、枠判定ロジックも [OverbookingPolicy.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/OverbookingPolicy.java)（63 行）へ切り出しました。さらに TLA+ 上で待機キューのステップ（`Enqueue`・`Admit`・`Release`）と DB のステップ（`Read`・`CasCommit`）を分離した設計に合わせ、待機キュー（[PriorityAdmissionQueue.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/PriorityAdmissionQueue.java)）を非トランザクションにし、DB を更新する単発 CAS 処理（[ReservationCommitter.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/ReservationCommitter.java)）側だけに `@Transactional` を付けました。これにより「ロック待ちのあいだ DB コネクションを握りつぶす」実務上のバグを構造で防いでいます
2. **jqwik への不変条件の移植:** TLA+ で検証した 4 つの不変条件（合計上限の遵守、予備枠の `PREMIUM` 限定、重複禁止、追い越し回数 `<= K`）を [OverbookingPolicyPropertyTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/OverbookingPolicyPropertyTest.java) にそのまま実装し、任意の枠数と 5:95 のランダム入力列で検証しました
3. **PITest によるミューテーションテスト (`mise run mutation:guarded`):** PITest を使って Java バイトコード上の `<` を `<=` に変えたり条件分岐を反転させたりし、既存のテスト群がその意図的なバグ（変異）を本当に検出できるかを実測しました（合格閾値 `85%`）

```text
>> Line Coverage (for mutated classes only): 240/248 (97%)
>> Generated 162 mutations Killed 159 (98%)
```

対象クラス全体で **162 件中 159 件（98%）** を検出しました。生き残った 3 件は、待機中の割り込み処理にある `signalAll` の 1 件と、変えても結果が同じになる等価変異の 2 件です。なお Java 25 と Spring Boot 4.1.2（JUnit 6.0.3 BOM）の組み合わせでは `info.solidsoft.pitest` が古い `junit-platform-launcher` を引き込むため、`addJUnitPlatformLauncher.set(false)` の指定が必要になる点も、実機検証で見つけて解消した実務上の注意点です。

### 層 4: ArchUnit と Spotless（「あとから構造が崩れる」を防ぐ）

[ArchitectureTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/ArchitectureTest.java) には 5 つのルールを定義し、`.because()` に AI エージェントや開発者が迷わず修正できる具体的な代替クラス名とパッケージ名を明記しました。

1. `noFieldInjection`: 全クラスで `@Autowired` によるフィールドインジェクションを禁止し、コンストラクタ注入を使うよう求める
2. `controllersShouldNotAccessRepositoriesOrJdbcDirectly`: Controller 層から Repository や `JdbcClient` への直接依存を禁止し、Service 層経由の呼び出しを強制する。
3. `transactionalOnlyInServiceLayer`: `@Transactional` を付与できる範囲を `..service..` パッケージ配下に限定する
4. `noGenericExceptionsThrown`: Controller・Service・Repository 層が汎用例外（`RuntimeException`、`IllegalStateException`、`IllegalArgumentException` 等）を直接スローすることを禁止する
5. `errorMetadataCentralizedInErrorCatalog`: `DomainException` 継承クラスの配置を `..exception..` に限定し、`HttpStatus` や `URI` への直接依存と Controller 層での `URI.create` 呼び出しを禁止する

### エラーとログもモデリング対象にする（カタログ設計 + `DEBUG` 判断スナップショットによる事後検証）

予約の本体ロジックをどれだけ堅牢にしても、**各開発者が HTTP のエラー文言やログ出力を場当たり的に書いていると、すぐにコードが仕様からズレていきます**。そこで今回の v2 では、エラー応答と構造化ログもドメインと同じく型付きカタログとして定義しました。

#### 1. エラーカタログ (`OverbookingErrorCode`) と日英 i18n

[OverbookingErrorCode.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/exception/OverbookingErrorCode.java)（80 行）に、全 5 種のエラー（`EVENT_NOT_FOUND`、`VALIDATION_ERROR`、`EVENT_CAPACITY_EXCEEDED`、`DUPLICATE_RESERVATION`、`OPTIMISTIC_LOCK_CONFLICT`）が持つ HTTP ステータス、RFC 9457 `type` URI、`messageKey`、ログレベルを一元定義しました。

- 利用者向けの表示文言は UTF-8 の `messages.properties`（日本語既定）と `messages_en.properties`（`Accept-Language: en` 指定時に切替）へ外出しし、API が返す RFC 9457 `ProblemDetail` には `errorCode` と `messageKey` の両方を含めます
- `ErrorCatalogUnitTest`（3 テスト）が全定数の一意性、4xx ステータス、日英 `.title` と `.detail` の解決を網羅検証し、前述の ArchUnit 第 5 ルール（`errorMetadataCentralizedInErrorCatalog`）が個別のコントローラや例外クラスへのメタデータ直書きをビルド時に止めます

#### 2. 構造化ログカタログ (`OverbookingLogEvent`) と本番・診断スコープ分離

ログ出力には Spring Boot 4.1.2 標準搭載の Logstash JSON 出力（`logging.structured.format.console: logstash`）を採用し、`RequestTraceFilter` が `X-Request-Id` ヘッダを検証・採番して MDC へ格納します。200 並列バーストを実行する Virtual Threads へも、HTTP リクエストを受け付けた親スレッドから MDC と `simulationIndex` を明示的に引き継いでいます。

[OverbookingLogEvent.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/logging/OverbookingLogEvent.java)（141 行）では、全 7 イベントを `LogScope` で次の 2 系統に分離しました。

- **`PRODUCTION` スコープ（5 イベント）:** 本番既定の `INFO` 以上で出力する業務イベントおよび境界イベント（`reservation_confirmed`、`reservation_rejected`、`problem_detail_returned`、`simulation_completed`、`event_reset`）。
- **`DIAGNOSTIC_DEBUG` スコープ（2 イベント）:** `DEBUG` 有効時のみ出力する判断スナップショット（`admission_decision_trace`、`commit_decision_trace`）。

`OverbookingLogEvent` のコンストラクタ自体が「`DIAGNOSTIC_DEBUG` なのに `DEBUG` 以外のレベルを設定した」「`PRODUCTION` なのに `DEBUG` レベルを設定した」といった誤構成を例外で拒否します。さらにログを出力する呼び出し側も `log.isDebugEnabled()` で出力可否を判定しているため、本番既定（`INFO`）では高頻度の判断スナップショットが **0 件** に抑えられます（`StructuredLoggingTest` で自動検証済みです）。

#### 3. 出力された JSON ログ実例とオフライン不変条件検証

本番既定（`INFO`）で 200 件バーストを実行すると、システムは集約結果を表す `simulation_completed` イベントを出力します。

```json
{"@timestamp":"2026-12-12T09:36:51.408371+09:00","@version":"1","message":"Burst simulation completed","logger_name":"com.example.overbooking.guarded.service.EventReservationService","thread_name":"http-nio-auto-1-exec-1","level":"INFO","level_value":20000,"httpMethod":"POST","httpPath":"/api/events/1/simulate","requestId":"trace-sim-003","event":"simulation_completed","eventId":1,"totalRequests":200,"premiumRequests":10,"standardRequests":190,"confirmed":101,"full":90,"duplicate":9,"conflict":0,"maxOvertakes":3,"totalCasRetries":173,"totalDurationMs":59.55,"overbooked":false,"duplicateGuests":0,"bufferViolations":0}
```

一方、調査や検証のために `DEBUG` を有効にすると、待機キューからの選出ごとに `admission_decision_trace`（5 種の `AdmissionReason`）が、DB コミット判定ごとに `commit_decision_trace`（`BASE_CAPACITY` / `PREMIUM_BUFFER` / `NONE`）が出力されます。

```json
{"@timestamp":"2026-12-12T10:12:58.937678+09:00","@version":"1","message":"Admission decision snapshot","logger_name":"com.example.overbooking.guarded.service.EventReservationService","thread_name":"virtual-463","level":"DEBUG","level_value":10000,"httpPath":"/api/events/1/simulate","simulationIndex":"35","httpMethod":"POST","requestId":"trace-debug-burst","event":"admission_decision_trace","eventId":1,"guestName":"SimGuest-Prem-006","tier":"PREMIUM","admissionReason":"PREMIUM_OVERTAKE","requeued":false,"selectedIndex":28,"queueDepthBefore":196,"waitingPremiumBefore":8,"waitingStandardBefore":188,"blockingStandardWaiting":false,"overtakenCount":0,"overtakenByThisAdmission":28,"maxOvertakes":3,"activeCommitsAfter":4,"maxConcurrentCommits":4,"queueWaitMs":2}
```

```json
{"@timestamp":"2026-12-12T10:12:59.052398+09:00","@version":"1","message":"Commit decision snapshot","logger_name":"com.example.overbooking.guarded.service.ReservationCommitter","thread_name":"virtual-599","level":"DEBUG","level_value":10000,"httpPath":"/api/events/1/simulate","simulationIndex":"171","httpMethod":"POST","requestId":"trace-debug-burst","event":"commit_decision_trace","eventId":1,"guestName":"SimGuest-Prem-004","tier":"PREMIUM","outcome":"CONFIRMED","slotZone":"PREMIUM_BUFFER","capacity":100,"overbookingLimit":10,"tierLimit":110,"reservedCountBefore":100,"reservedCountAfter":101,"versionBefore":100,"versionAfter":101,"errorCode":"NONE"}
```

2 つ目の `admission_decision_trace` からは、Virtual Thread (`virtual-463`) 上で `requestId` と `simulationIndex` が保たれたまま、`SimGuest-Prem-006` が先頭側の待機 `STANDARD` 28 件を追い越して選出された事実（`blockingStandardWaiting: false` かつ `activeCommitsAfter: 4 <= maxConcurrentCommits: 4`）を 1 行の JSON から読み取れます。3 つ目の `commit_decision_trace` からは、`SimGuest-Prem-004` の確定によって予約件数が `100` から `101`（`PREMIUM_BUFFER` 枠）へ進み、版番号も `100` から `101` へ更新された遷移が確認できます。

さらに `StructuredLoggingTest`（6 テスト）には、この `DEBUG` ログを全行パースしてドメイン不変条件と突き合わせる**自動検証ロジック**を組み込みました。200 並列バーストの `DEBUG` 実行では `AdmissionReason` の全 5 分岐が実際に観測され、**不変条件に反するログ行は 0 件**でした。

| `AdmissionReason` | 観測回数（200 並列 `DEBUG` 実行） | 意味 |
| --- | --- | --- |
| `STANDARD_OVERTAKE_LIMIT_REACHED` | 247 | 追い越し上限 `K = 3` に達した `STANDARD` を優先保護 |
| `STANDARD_NO_PREMIUM_WAITING` | 88 | 待機中 `PREMIUM` がいないため先頭 `STANDARD` を処理 |
| `PREMIUM_AT_HEAD` | 32 | キュー先頭が `PREMIUM`（追い越しなし） |
| `PREMIUM_OVERTAKE` | 9 | 後続 `PREMIUM` が `STANDARD` を追い越して先行 |
| `STANDARD_AHEAD_OF_BLOCKING_STANDARD` | 3 | `K = 3` 到達 `STANDARD` より前にいる `STANDARD` を FIFO 順で消化 |

テスト全体としては `mise run test:guarded` で **53 / 53 テスト**、`mise run test:naive` で **6 / 6 テスト**、`mise run test:frontend` で **21 / 21 テスト（`tsc --noEmit` エラー 0）** がすべて通過しています。

### 層 5: Java 25 Virtual Threads と比較 UI による実起動検証

次の表は、実際に起動した `backend-naive`（8081）と `backend-guarded`（8082）の v2 JAR に対し、共通ブラウザ UI（`http://localhost:5173`）から同じ **200 件バースト（5:95、重複ペア 10 組）** と **同名 2 並列** を実行した計測結果です。

#### 200 件バースト（5:95）の実測比較

| 計測項目 | `backend-naive` (8081) | `backend-guarded` (8082) |
| --- | --- | --- |
| 最終予約数 / 上限 110 | **200 / 110（超過 +90）** | **101 / 110（超過 0）** |
| 同一人物の重複予約 | **10 名が二重確定** | **0 名（重複 10 件を 409 拒否）** |
| STANDARD の予備枠侵入 | **91 件が枠 100 超に侵入** | **0 件（満席 89 件を 409 拒否）** |
| PREMIUM 確定数（平均待機） | 10 / 10 | **10 / 10（平均待機 131.6ms）** |
| STANDARD 確定数（平均待機） | 190 / 190 | **91 / 190（平均待機 258.3ms）** |
| 最大追い越し回数（上限 `K = 3`） | 0（優先制御なし） | **3 / 3（上限厳守・飢餓なし）** |
| CAS 内部リトライ回数 | 0 | **166 回（空き枠を落とさず自動収束）** |

`backend-guarded` では `PREMIUM` の平均待機が `131.6ms` に抑えられたのに対し、`STANDARD` は `258.3ms` と明確な優先差がつきました。それでいて最大追い越し回数は `3 / 3` で頭打ちになり、全 10 名の `PREMIUM` が確定しています（この回の確定 101 件の内訳は、正式枠 100 席が `PREMIUM` 9 名と `STANDARD` 91 名、残りの `PREMIUM` 1 名が予備枠です。なお、実行タイミングによって確定件数は `101`〜`102 / 110` の範囲で変動します）。

#### 同名 2 並列（`DoubleSubmit-Alice`）の実測比較

ブラウザから同一ゲスト名 `DoubleSubmit-Alice` を 2 並列で送信すると、両バックエンドの違いがさらに分かりやすく現れます。

- **`backend-naive` (8081):** 両方のリクエストが非ロックの `SELECT COUNT(*)` を通過して 2 件とも確定し、**重複 1 名** が発生する。
- **`backend-guarded` (8082):** 1 件目だけが確定し、もう 1 件をシステムが `HTTP 409 Conflict` の RFC 9457 `ProblemDetail`（`errorCode: DUPLICATE_RESERVATION`、`messageKey: error.overbooking.duplicate_reservation`）で拒否する。

操作の流れを動画にまとめたのが次の GIF です（初期画面、`?` ポップオーバー、200 件バースト、ドリルダウン、同名 2 並列、手動予約の順に画面が切り替わります）。

![200 件バーストから同名 2 並列までの操作デモ](./images/demo-v2.gif)


次の画像は、別の実行回で 200 件バーストを実行した直後の比較画面です。左のガードなし版は `200 / 110` となって超過・重複・予備枠侵入のすべてが赤く表示されている一方、右のガードあり版は `102 / 110`（上限内）に収まり、4 つの不変条件違反がすべて 0 で最大追い越し回数も `3 / 3` で止まっています。

![200 件バースト後の並列比較画面](./spec/images/03-burst-200-compare.png)

### 層 6: 実行ログをモデルに照らして事後検査する（`verify-log-trace`）

ここまでの検証は、いずれも「自動テストやブラウザ実験を走らせたその瞬間」に対する保証です。では、サーバーが出力した実運用の形式のログファイル自体が、モデルの約束と矛盾していないかを後から検証できるでしょうか。それを機械的に確かめるため、構造化ログを読み込んでモデルとの合致を判定する CLI ツール（[scripts/verify-log-trace.mjs](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/scripts/verify-log-trace.mjs)、依存ライブラリなしの Node スクリプト）を作成しました。

```bash
# DEBUG を有効にして backend-guarded を起動し、バーストなどを実行したあとで検証
mise run logs:verify -- --file docs/evidence/debug-trace-burst-200.jsonl --require-debug
```

このツールは、出力された構造化ログの全イベントに対して次の 2 点を検査します。

1. **スキーマの検査:** 各イベントが `OverbookingLogEvent` に定めた必須フィールドをすべて備えているか、診断用イベントが `DEBUG` 以外のレベルで出力されていないかを確かめます
2. **TLA+ モデルの不変条件の検査:** 入場判断ログからは「追い越しは `K` 回まで」という制約（`BoundedOvertakes`）と 5 種の入場理由が矛盾しないかを調べ、確定判断ログからは合計上限・予備枠専用・重複禁止・件数と版番号が 1 ずつ進む状態遷移を調べます。さらにバースト完了時の集計ログが示す件数と、個別の判断ログを数え上げた件数が一致するかも突き合わせます

200 件バーストに加えて予備枠への `PREMIUM` 追加 1 件、重複拒否 1 件、満席拒否 1 件を連続実行して取得した `DEBUG` ログ（1,035 件のドメインイベント、証跡は [docs/evidence/debug-trace-burst-200.jsonl](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/evidence/debug-trace-burst-200.jsonl)）をこのツールで検証した結果は次のとおりです。

```text
log-trace: OK (1035 JSON lines, 1035 domain events, 0 non-JSON lines, 0 violation(s))
events: event_reset=1, admission_decision_trace=414, commit_decision_trace=414, reservation_confirmed=102, reservation_rejected=101, simulation_completed=1, problem_detail_returned=2
admission reasons: PREMIUM_AT_HEAD=18, PREMIUM_OVERTAKE=9, STANDARD_NO_PREMIUM_WAITING=85, STANDARD_OVERTAKE_LIMIT_REACHED=296, STANDARD_AHEAD_OF_BLOCKING_STANDARD=6
commit outcomes: CONFIRMED=102, FULL=90, DUPLICATE=11, CAS_CONFLICT=211
slot zones: BASE_CAPACITY=100, PREMIUM_BUFFER=2
summary cross-checks: 4/4 matched
```

検査結果が「違反 0 件」になるだけでは、ツールの検査条件が緩いだけの可能性があります。そこで、検査ツール自身の単体テスト 14 件を用意したうえで、上記の実ログから 1 行だけを意図的に改ざんした 3 つのデータを作り、ツールが正しく違反を検出できるかを確認しました。

| 実ログへの意図的な改ざん | ツールが出した検出結果 |
| --- | --- |
| 「上限到達で守られた STANDARD」の理由を「PREMIUM 不在で通った」に書き換える | `ADMISSION_REASON_MISMATCH`（待機中の PREMIUM が 6 人いるのに矛盾） |
| 予備枠への確定を PREMIUM から STANDARD に書き換える | `BUFFER_RESERVED_FOR_PREMIUM` |
| 重複拒否の判断ログを 1 行削除する | `SUMMARY_TRACE_MISMATCH`（集計は 10 件、判断ログは 9 件） |

3 パターンすべてについて、ツールは問題のある行番号付きで矛盾を検出しました。

#### ログ分析から得られたインサイト

検査ツールが「違反 0 件」を出すこと自体より、**実ログを読んで設計意図と実際の動きの違いが見えたこと**が収穫でした。以下は、上記の取得ログ（1 回分の実行）から得た観測であり、負荷条件によって数値は変わります。

1. **「追い越し 3 回」に達すると一時停止し、列の前がはけると再開する波ができる。** 1 人の `PREMIUM` が後ろから追い越すたびに、その前に並んでいた `STANDARD` 全員の「追い越された回数」が 1 ずつ増えます。このログでは `PREMIUM_OVERTAKE` 1 回あたり 20〜82 人の `STANDARD` をまとめて追い越していたため（実測値: 20、27、27、47、48、52、62、63、82 人）、序盤に `PREMIUM` が 20〜27 人単位で 3 回連続して追い越した時点で、前方に並んでいた `STANDARD` の一群が一斉に上限 `K = 3` に達しました。上限に達した人が先頭側にいるあいだは後続 `PREMIUM` の追い越しが止まり、その人たちが順に処理されて列から抜けると、別の `PREMIUM` が後続の `STANDARD` を 47〜82 人まとめて追い越す波が繰り返されました。この仕組みによって飢餓は防げましたが、バースト序盤の `PREMIUM` が 17〜20ms で入場したのに対し、終盤まで待たされた `PREMIUM`（`SimGuest-Prem-003` / `004`）は 175〜186ms かかっており、`STANDARD` でも延べ 107 人（再試行を含め 296 回）が上限到達による保護対象になりました
2. **優先による待機時間の差は、再試行を除いた「初回入場」で比べる必要がある。** すべての入場判断で平均を取ると `PREMIUM` 30.07ms、`STANDARD` 73.95ms でした。しかしこの平均には、CAS 競合のあと先頭へ戻された再試行（ほぼ待たずにすぐ順番が来るため平均 0.0〜0.3ms）が大量に混ざっています。再試行を除いて最初に並んだときの待ち時間だけで比べると、`PREMIUM` 73.8ms に対して `STANDARD` 148.8ms（約 2 倍の差）でした。競合リトライが多い処理では、初回と再試行を分けて集計しないと待ち時間の実態を見誤ります
3. **コミット判断の半数（50.97%）が CAS 競合だった。** 414 件のコミット判断のうち 211 件が競合で、確定は 102 件でした。競合しても 409 にせず内部でやり直すため利用者からは見えませんが、同時実行数 4 の設定では、確定 1 件あたり約 2 回の空振りが起きています。もし単一カウンタの増減だけを守る設計であれば、`UPDATE` 文の条件に上限チェックを直接書く条件付き更新（`WHERE reserved_count < 上限`）のほうが、この空振りを減らせることがログから定量的に裏付けられました
4. **200 件バーストだけでは、予備枠 10 件のうち 1 件しか使われなかった。** バースト内の `PREMIUM` 10 人のうち 9 人は優先処理によって正式枠（`BASE_CAPACITY` 100 枠）が埋まる前に入り、予備枠（`PREMIUM_BUFFER`）を使ったのは終盤に入場した 1 人（`SimGuest-Prem-004`）だけでした（ログ内のもう 1 件はバースト後に手動で追加した分です）。`PREMIUM` を優先して早く処理すると正式枠を先に消費するため、予備枠の出番が減ります。この負荷条件で「予備枠 10 件が多すぎないか」「本当に必要か」はツールやモデル検査では決められず、業務側で妥当性（Validation）を判断すべき論点です
5. **集計ログと個別ログの突合で、記録漏れも検知できる。** バースト終了時の `simulation_completed` が報告した集計（確定 101、満席 89、重複 10、CAS 再試行 211）は、`DEBUG` の確定判断ログを 1 行ずつ集計した値と 4 項目すべてで一致しました。結果のサマリーだけでなく途中の判断ログも残して突き合わせられるようにすると、集計バグやログの欠落も事後に見つけられます



### 層 7: TLA+ と Java が同じことを言っているかを機械で突き合わせる

層 1〜6 には、構造上の弱点が 1 つ残っていました。TLA+ はモデルだけを検査し、Java のテストは Java だけを検査します。**「モデルと Java が同じ手順を踏んでいるか」を確かめるものが、どこにもありませんでした。** 層 2・3 で書いた「1 対 1 の構造対応」も、実際には AI と人が TLA+ を読んで推論で書いたものです。そこで、この対応自体を機械で検査する仕組みを 2 つ作りました（[tools/tla2java/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/README.md)）。

#### 純粋な演算子: ルールベースで Java を生成し、TLC の答えと照合する

`NextEligibleIndex`（次に誰を入れるか）のように、入力から答えを返すだけの計算は、決まったルールで Java に翻訳できます。`tools/tla2java` は TLA+ の構文木をノードごとの固定ルールで Java に変換し、ルールの無い構文に出会うと推測せずに止まります。そのうえで TLC に 6,574 通りの小さな入力で `NextEligibleIndex` を計算させ、生成した Java と手書きの `PriorityScheduler` の両方がその答えと一致するかを JUnit で確かめています。本番で動くのは手書きのほうで、生成コードは答え合わせ役です。変換ルールをわざと 5 通り壊すと、5 通りともこの照合で検出されました。

#### 並行処理の手順: Java の実行記録を TLC に再生させる（trace validation）

手順（ステップ）のほうは、ロックやトランザクションの範囲という設計判断を含むため、ルールで翻訳できません。そこで逆向きに、**実際に動かした Java の記録が、TLA+ のステップの並びとして説明できるか**を TLC に判定させました。Java の `StepProbe` がロックの中や SQL の直後で手順を記録し、小さなイベントに 8 件を同時に投げた記録を 30 回分取ります。記録を並べ直して TLA+ のステップに写し、TLC が最後まで再生できれば合格です。

このゲートを作る過程で、**モデルと Java の「どこまでを一度にやるか」のズレが 4 つ**見つかりました。

1. モデルでは「キューから出る」と「DB を読む」が 1 ステップでしたが、Java では別々でした
2. CAS 競合のあと、Java は「コミット枠を返す」と「キューの先頭に戻る」を別々のロックで行っていました。**これは実害のあるバグでした。** その隙間に待機中の `PREMIUM` が入ると、追い越し回数に数えられないまま `STANDARD` を追い越せるため、追い越し上限 `K` が破れます。モデルのステップを Java に合わせて分けると TLC がすぐに反例を出し、単体テストでも再現できました。Java 側で 2 つを 1 回のロックで行うように直しています
3. 確定時の判定順（重複の確認と CAS の確認のどちらが先か）が、モデルと Java で逆でした
4. モデルの `Read` はイベントの行と「その人が予約済みか」を一度に読みますが、Java は 2 回のクエリに分けていました。これは CI で約 7% の確率でしか起きず（手元では 180 本中 12 本）、ゲートを入れてしばらく経ってから見つかりました。判定結果は正しかったので実害はありませんでしたが、1 本の SQL にまとめ、300 本の記録で 0 件になることを確かめています

古い Java（ズレ 2 が残った版）に戻すと、30 本すべてが不合格になります。対応表をわざと 9 通り間違えた検査では、5 通りを弾き、3 通りは正しい対応表と同じ意味でした。残る 1 通りは、記録時の追い越し上限を 1 にすることで検出できるようにしました。

#### 推論で書いた対応表を、機械が検査する

対応表（どの Java の記録をどの TLA+ のステップに写すか）は、人と AI が書きます。試しに、答えを見せずに別の AI エージェントに対応表を書かせたところ、手で書いたものと同じものを一度で出しました。ただし、ツールを読めば答えがほぼ 1 つに決まる問題だったので、推論が賢いという証拠にはなりません。大事なのは、**推論で書いたものでも、それを検査するゲートがあれば受け入れてよい**ことです。

---

## 5. 対照実験: 同じ「予約キャンセル」変更を SDD 単体と形式手法版にぶつけてわかったこと

ここまで読んで、「自然言語 Markdown の設計書を丁寧に書き、単体テストと統合テストを書けば、わざわざ TLA+ や PITest・ArchUnit・jqwik を入れなくても同じ品質に達するのではないか」と疑問に思う読者も多いはずです。そこで、この疑問に実測データで答えるため、同じ仕様変更を条件の異なる 2 つのブランチへ独立して適用する対照実験を行いました。

### 実験の条件（完全孤立の SDD 単体群 vs 形式手法＋決定論的ゲート群）

実験では、同一の要件である「**予約キャンセル機能の追加**（確定済み予約のみを論理キャンセルして枠を戻し、同じ申込者名の再予約を可能にし、二重キャンセルには 409 Conflict を返す）」を、次の 2 つの実験ブランチへ別々のエージェントに実装させました。

- **対照群（`exp/sdd-only` ブランチ）:** `main` のコードを参照しない完全孤立（orphan）ブランチとして構築した SDD 単体環境です。Java 25 + Spring Boot 4.1.2 + H2 と、要件・設計・API/DB・テスト計画の Markdown 仕様書 4 枚（`docs/sdd/*.md`、計 582 行）および通常の JUnit 5 単体・統合テストだけで実装しました。TLA+、jqwik、PITest、ArchUnit、Spotless、`spec-tool`、`verify-log-trace` は意図的に外しています
- **実験群（`exp/formal-cancel` ブランチ）:** `main` から分岐し、`OverbookingSafe.tla`、jqwik、PITest、ArchUnit、Spotless、`verify-log-trace`、`spec:check` のすべてを通過するまで受け入れない環境です

### コストと検証結果の実測比較

| 比較項目 | 対照群 (`exp/sdd-only` / `544e510`) | 実験群 (`exp/formal-cancel` / `a90d69c`) |
| --- | --- | --- |
| キャンセル追加の変更規模 | **18 ファイル (`+716 / -60` 行)** | **33 ファイル (`+1,551 / -219` 行)** |
| 内訳: 仕様・設計ドキュメント | `docs/sdd/*.md`: `+129 / -46` 行（全 582 行） | `spec/`: `+364 / -107` 行（`.tla` 607 行）<br>`docs/spec/*.md`: `+71 / -40` 行（全 390 行） |
| 内訳: 本番コード・ツール | `src/main`: `+238 / -14` 行（全 1,628 行） | `src/main`: `+459 / -10` 行（全 2,488 行）<br>`scripts/`: `+138 / -12` 行 |
| 内訳: テストコード | `src/test`: `+349 / -0` 行（全 1,097 行） | `src/test`: `+519 / -49` 行（全 2,523 行） |
| 自動テスト・品質ゲート | `./gradlew clean test`: **26 / 26 テスト通過**（4 秒） | `./gradlew :backend-guarded:check`: **48 / 48 テスト + ArchUnit + jqwik + Spotless 通過**（6 秒）<br>PITest 変異殺傷率: **129 / 131 (98%)**、行カバレッジ **223 / 229 (97%)**（16 秒）<br>`tlc:safe`: **3,800,303 状態 / 1,322,126 固有状態 / 深さ 26 / エラー 0**（50 秒）<br>`logs:verify:test`: **16 / 16 通過** / `spec:check`: **4 ファイル整合 OK** |
| 追加負荷テスト 1: 20 回連続×200 並列バースト | エラー **0 件**（全回不変条件維持） | 衝突拒否・エラー **0 件**（全回不変条件維持） |
| 追加負荷テスト 2: 満席 110 件一斉キャンセル | **110 / 110 成功**、残件数 0（整合 OK） | **110 / 110 成功**、残件数 0（整合 OK） |
| 追加負荷テスト 3: 110 キャンセル＋90 予約同時混在 | キャンセル **110 成功**、新規 **90 成功**、最終 90 件（違反 0） | キャンセル **110 成功**、新規 **90 成功**、最終 90 件（違反 0） |
| 追加プローブ: キャンセル後のスロット番号採番 | A, B, C を予約し A キャンセル後に D を予約すると **`slotNumber` が `[2, 3, 3]` と重複** | 永続 `slot_number` 列を持たず動的順序で評価するため重複なし |

### 対照実験から見えた 3 つの事実

#### 1. 中心となる排他制御だけなら、SDD 単体でもかなり戦える

同じ変更要件を渡したところ、対照群 (`exp/sdd-only`) も実験群 (`exp/formal-cancel`) も、ともに `events` テーブルから `reservations` テーブルへの更新順序を揃え、`active_guest_name`（キャンセル時は `NULL`）に対する DB の一意制約を使って再予約を許可する正しい並行設計にたどり着きました。200 並列バーストの 20 連発や、110 並列キャンセルと 90 並列予約の同時混在テストでも、SDD 版で在庫数と予約レコード数の不整合は 1 件も起きませんでした。「仕様書をきちんと書き、テストを添える」アプローチが中核ロジックに有効であることは、実測でも確認できました。

#### 2. 決定論的ゲートが効いたのは「状態が非単調に変わることで壊れる周辺仕様」だった

決定的な差が出たのは、予約とキャンセルが同時に走ることで「単調増加を前提にしていた周辺ルール」が壊れた場面です。実験群 (`exp/formal-cancel`) では、実装の前に TLA+ と検証ツール群が次の 3 つの破綻を機械的に検出しました。

1. **楽観ロック版番号の不変条件が崩壊した:** キャンセルが入ると `reservedCount` は増減するのに対し、`version` は常に単調増加します。従来の `version = reservedCount` という不変条件を TLC が反例で即座に落とし、`version = 全確定件数 + 全キャンセル件数` への再定式化を強制しました
2. **「満席」「重複」の判定が他スレッドのキャンセルで即座に古い前提になった:** キャンセル併発時は「満席だった」「重複していた」という事実が直後に裏返ります。TLC が事後状態ベースの性質の穴を検出したため、開発者は `CasCommit` で満席判定より先に `version # observedVersion` を確認する処理順と時相記述へ修正しました
3. **構造化ログ検証ツールの前提（`reservedCountAfter` の一意性）が偽陽性を出した:** キャンセルで空いた番号に再予約が入るため、`scripts/verify-log-trace.mjs` が枠番号の重複と誤認する問題を単体テストで検出し、`versionAfter` 基準の遷移検査へ改めました。エラーコード追加に対する日英カタログ検査、ArchUnit のルール検査、`spec:check` の文書鮮度検査も、こうした周辺仕様の更新漏れを機械的に防いでいます

対照的に SDD 単体側 (`exp/sdd-only`) では、テストを 26 件すべて通した裏で次の見落としと構造劣化が残りました。

- **スロット番号重複バグのすり抜け:** `ReservationCommitter` が確定時の `event.reservedCount() + 1` を永続列 `slot_number` として保存していたため、途中の予約をキャンセルして枠が空くと、新しい予約へ既存予約と同じ `slotNumber` が割り当てられます。負荷プローブでは実際に `[2, 3, 3]` への重複を確認しており、既存の統合テスト `reopensCapacityByTierAfterCancellation` でも再予約時に既存の枠番号と重なる状態が発生していました。テストが個別の成功ケースしか見ていなかったため、この不変条件違反が見逃されました
- **例外設計・エラー文言・仕様同期の劣化:** `ReservationService` 内で汎用例外 `IllegalStateException` を直接スローし、`GlobalExceptionHandler` に 10 個のハンドラとエラーコード・文言を直書きする形に戻りました。また仕様書 `docs/sdd/*.md` とコードの乖離を検知する仕組みがないため、変更を重ねるほど文書と実装が離れやすい状態です

#### 3. 公平な評価として、形式手法側のコストと限界もはっきり見えた

形式手法＋決定論的ゲートが一方的に優れているわけではありません。対照実験は次の 2 つの弱点も示しました。

- **変更コストと状態探索時間の重さ:** 同じキャンセル追加に対して、実験群 (`exp/formal-cancel`) はファイル数で **1.8 倍（33 件対 18 件）**、変更行数で **約 2.1 倍（`+1,551` 行対 `+716` 行）** の改修を要しました。`OverbookingSafe.tla` の TLC 全探索も、キャンセル導入前の 1 秒（24,594 固有状態）から **50 秒（1,322,126 固有状態）** へ伸びており、状態の抽象化設計を怠るとモデル検査がすぐ重くなります。
- **ランタイム特有の現象はモデルだけでは防げない:** `exp/sdd-only` は前段階の実機テストで 200 並列バーストによる CAS 同期空振り（`CONCURRENCY_RETRY_EXHAUSTED`）を踏み、`ReservationService` に `50〜300µs` のランダムバックオフ（`LockSupport.parkNanos`）を自発的に導入していました。一方、形式手法側の `EventReservationService.cancel` は待機キューを通さずバックオフなしの素の CAS ループで実装しています（今回の H2 検証環境では HikariCP の `maximum-pool-size: 20` により同時実行が絞られたため 110 並列でも衝突失敗は 0 件でしたが、接続プールの大きい環境でのリトライ枯渇までは TLA+ で表現できていません）。形式手法は論理バグに強く、ランタイム力学には実測負荷テストが不可欠だという相補関係が、この対照実験でそのまま裏付けられました。

---

## 6. 残される 3 つの本質的な課題と、これからの方向性

TLA+ と Java の多層ゲートを組み合わせても、システム開発にはまだ 3 つの大きな課題が残ります。

### 課題 1: 「正しく作れたか（Verification）」と「作るべきものが正しいか（Validation）」は別問題

TLA+ と PITest は「開発者が定義した仕様どおりにコードが動くこと」を高い精度で担保してくれます。しかし、**「そもそも追い越し上限は `K = 3` 回で業務上妥当か」「予備枠を `PREMIUM` 限定にして利用者の不満が起きないか」**という要件の妥当性そのものは、数式やテストツールだけでは決められません。ここを誤ると、「間違った仕様を完璧に実装したシステム」ができあがります。

### 課題 2: TLA+ を読める人が少ない問題と、動的生成によるユーザーレビュー

開発現場で PdM や業務担当者、あるいは TLA+ に馴染みのないチームメンバーに `.tla` ファイルをそのまま渡して「この仕様で合っていますか」と尋ねても、レビューは機能しません。かといって人間が手作業で別の仕様書を作って二重管理すると、すぐに仕様書とコードの内容が食い違ってしまいます。

今後の解決策として有望なのは、**形式仕様（TLA+）と不変条件テストを唯一の正（Single Source of Truth）に保ちつつ、そこから人間に読みやすい解説文・状態遷移図・対話型シミュレータを動的に生成して関係者のレビューを受ける仕組み**です。

- TLA+ の定数・不変条件・反例トレースをもとに、LLM が業務の言葉でレビュー用サマリーやシナリオ例を生成する（LLM が得意とする翻訳・説明に役割を集中させる）
- 今回作成した比較 UI のように、業務関係者が自分の手でボタンを押して「200 人申し込んだら `PREMIUM` と `STANDARD` がどう扱われるか」を体感しながら、仕様の妥当性（Validation）を合意する

この方針の実践として、本リポジトリには `.agents/skills/write-business-spec/` と検査ツール（`scripts/spec-tool.mjs`）を移植し、**業務仕様を平易な日本語の読み物として出力・維持する仕組み**を実際に整備しました（[docs/spec/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/spec/README.md)）。TLA+ や Java を読めない業務担当者でも、業務ルールと画面の挙動を確認して合意できるようにするためです。

| 文書 | 合意する内容 |
| --- | --- |
| [データモデルと用語集](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/spec/data-model.md) | 用語、ER 図、枠の使われ方、エラーカタログ（利用者に見せる文言を含む）、ログ方針 |
| [UC-01 予約受付と優先待機](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/spec/UC-01_reservation-and-priority.md) | 予備枠、追い越し上限、重複防止、同時更新の衝突の扱い、7 つの不変条件 |
| [UI-01 画面仕様と操作マニュアル](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/spec/UI-01_screen-spec-and-manual.md) | 実機スクリーンショット付きの画面仕様と操作手順 |

これらの文書は、コードや TLA+ から決定論的に抽出した事実（`mise run spec:extract`）をもとに記述しています。各文書の 1 行目に監視対象ファイルのハッシュを記録しているため、元のコードやモデルが変更されると `mise run spec:check` が「この文書は古い」と開発者に知らせます。また業務上の背景のように人間が固定したい注釈は `human-freeze` ブロックとして保護でき、AI が仕様書を再生成してもその本文は 1 文字も書き換わりません。

そして各文書の末尾には、**業務担当者に合意してほしい論点**を明示しています。たとえば、先ほどのログ分析で見えた「予備枠 10 席は適切か」「追い越し上限 3 回は期待どおりか」は、まさにここで業務担当者に判断を仰ぐべき論点です。決定論的な検証ツールが「仕様どおりに正しく作れたか」を保証し、そこから抽出した読み物が「作るべき仕様がそもそも正しいか」を議論する材料を渡す、という分担です。

**合意と翻訳は自然言語と UI（＋LLM）で担い、正しさの保証は形式手法と決定論的ゲートで担う**という役割分担こそが、AI 時代の開発プロセスとして最も現実的で強い落としどころだと考えています。


### 課題 3: AI が書く過程に再現性がない

仕様メモから TLA+、TLA+ から Java への段階は、どちらも AI の推論で書いています。プロンプトで毎回指示するやり方では、どこまでやったら終わりかが毎回変わります。そこで、この 2 段階を手順書（スキル）にしました。`formalize-spec` は「ルールごとに置き場所を決める」「ステップを Java のロックや SQL の単位で切る」「新しい不変条件はガードを外すと TLC が違反を報告することを確かめる」を求めます。`implement-from-spec` は、`trace:validate` を 3 回続けて通すことを含め、すべてのゲートが通るまで終わらないことを求めます。

効果を確かめるため、「満席なら待機キューに入る前に 409 を返す」というルールの追加を、スキルありとスキルなしの AI エージェントに 1 回ずつやらせました（実験用ブランチ `exp/skill-effect` と `exp/skill-effect-control`）。

- 出来上がった TLA+ モデルの形と TLC の状態数（169,346 固有状態）は一致し、どちらも全ゲートを通りました。あとから同じコマンドを実行し直しても同じでした
- スキルなしの側も、ガードを外して落ちることの確認を自発的に行っていました。README や CI がすでにゲートを列挙していたので、それがスキルの代わりになったと考えられます
- 差が出たのは終わる条件です。`trace:validate` を 3 回まわしたのはスキルありの側だけでした
- スキルなしの側だけが構造化ログの検査も更新しました。スキルにその手順が抜けていたので、追加しました

1 回ずつの実行なので、差が偶然かどうかはまだ言えません。今のところの結論は、**スキルは中身の正しさを揃えるものではなく、どのゲートを通したら終わりかを揃えるもの**だということです。中身の正しさは、これまでどおりゲートが保証します。

---

## 7. まとめ

- 非構造化 Markdown と推論レビューだけでは、並行処理や状態遷移の抜け漏れを安定して防げない
- TLA+、プロパティテスト・変異テスト、ArchUnit、実ログ検査といった決定論的ゲートを重ねることで、仕様変更にともなう不変条件の破綻や構造の崩れを機械的に止められる
- 一方で形式手法は変更コストと検査時間の負担が大きく、ランタイム固有の負荷挙動までは代替できないため、実負荷テストとの併用と適用範囲の見極めが欠かせない
- 「実装の正しさ（Verification）」は決定論的ツールが担い、「作るべき仕様の妥当性（Validation）」はコードから生成した業務文書や UI を通じて人間が合意する分担が現実的である
- モデルと Java の対応は推論で書くしかない部分が残るが、純粋な計算は TLC の答えとの照合、並行処理の手順は実行記録の TLC 再生で機械的に検査できる。今回はこの検査で、追い越し上限が破れる実バグを含む 4 つのズレが見つかった


---

## 関連記事（技術要素ごとの解説）

この記事は多くの技術を 1 本に詰め込んだため、1 つ 1 つの説明が薄くなっています。技術要素ごとに、「どういうものか」「Hello World」「このリポジトリでの活用例」「今後の課題」をまとめた記事を用意しました。

| # | 記事 | 本編との対応 | 一言 |
| --- | --- | --- | --- |
| 1 | [TLA+ / PlusCal / TLC](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md) | 層 1 | 並行処理のバグを「全部の割り込み方」で探す |
| 2 | [jqwik](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/02-jqwik.md) | 層 2 | 「どんな入力でも成り立つ」性質を検査する |
| 3 | [PITest](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/03-pitest.md) | 層 3 | 「テストがバグを見つけられるか」を測る |
| 4 | [ArchUnit](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/04-archunit.md) | 層 4 | 設計のルールをテストにして、構造の崩れを止める |
| 5 | [Spotless](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/05-spotless.md) | 層 4 | コードの書き方の揺れを、ビルドで止める |
| 6 | [TLC の答えの表による照合（tla2java）](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md) | 層 7 | モデルと Java の判断ロジックを機械で突き合わせる |
| 7 | [Trace validation](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md) | 層 7 | Java の実行記録を TLC に再生させる |
| 8 | [構造化ログと事後検査](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/08-structured-log-verification.md) | 層 6 | 本番の形式のログが、モデルの約束を破っていないかを調べる |
| 9 | [Fray](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/09-fray.md) | 番外 | スレッドの切り替えを制御して並行バグを探す（実験用ブランチ） |
| 10 | [エージェントスキル](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/10-agent-skills.md) | 課題 3 | AI に任せる作業の手順と終わる条件を固定する |
| 11 | [別の業務アプリでゼロから試すときの始め方](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/11-start-from-zero.md) | — | 着手の順番 |

索引: [docs/articles/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)
