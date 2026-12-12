# LLM の推論レビューだけに頼らない開発。TLA+ と Java の決定論的ゲートで並行バグを潰す実験記録

![LLM の推論だけに頼らない！TLA+ × Java 決定論的ゲートで並行バグを潰す 5 層全体像](./images/eyecatch.jpg)

> **投稿想定媒体:** Qiita / Zenn（一般のアプリケーション開発者・Java / Spring Boot エンジニア向け）
> **ステータス:** 完成稿（v2 全実装・実測反映済み）
> **アイキャッチ画像元:** [Gemini 共有リンク](https://share.gemini.google/ePJf10A9kHJR)

---

## 1. はじめに（「Markdown 仕様書 × LLM レビュー」の限界）

AI コーディングエージェントの普及にともない、「仕様駆動開発（SDD: Spec-Driven Development）」やエージェント向け検証ループを取り入れる現場が増えました。自然言語の Markdown で要件・設計・タスクを厚く書き、人間と LLM-as-a-Judge（別プロンプトや別モデルによる推論レビュー）で精度を上げるやり方です。

私自身もこの流れを試してきましたが、並行処理や状態遷移が絡む業務ロジックでは、**非構造化テキストを推論でレビューするアプローチの限界**を感じる場面が増えました。

- 仕様書が数百行から数千行に膨らむと、人間が全行を精査しきれなくなり、LLM のレビューも妥当な指摘と重大な見落としが混ざる。
- 「同時に 200 リクエストが来たらどうなるか」「優先キューで後続が割り込み続けたら先頭は飢餓状態にならないか」といった**状態爆発する問題**は、文章を読んで頭や LLM の推論で追うのに向いていない。
- 推論レビューは確率的なので、同じコードでも実行ごとに判定がぶれる。

そこで本記事では、**推論で頑張って守るのではなく、仕組みと決定論的なゲートで守る**アプローチを、Java 25 と Spring Boot 4.1.2 の実験リポジトリ（`spring-overbooking-lab`）で実際に構築・計測した結果をまとめます。

---

## 2. なぜ「単純な定員チェック」ではなく、少し意地悪な仕様にしたのか

最初のバージョン（`v0.0.1`）では、「定員 5 + 許容オーバーブッキング枠 1 = 上限 6 を超えない」という単純な仕様で実験しました。ところが作ってみてすぐ気づいたことがあります。

> 単一カウンタの上限チェックだけなら、`UPDATE events SET reserved_count = reserved_count + 1 WHERE id = ? AND reserved_count < ?` の 1 文で完結する。わざわざ TLA+ や楽観ロックを持ち出す必要性が薄い。

形式手法やテスト技法の価値を実感するには、**複数の制約が同時に絡み合う現実寄りの仕様**が必要です。そこで v2 では次の 4 要件を足しました（ポリシー・エラーカタログ・構造化ログ仕様のすべてを [spec/README.md](../spec/README.md) に 75 行でまとめています）。

1. **枠構成（実務寄りの規模）:** 正式枠 `100` + 予備（オーバーブッキング許容）枠 `10` = 上限 `110`。1 回の実験で 200 並列リクエストを同時投入する。
2. **ランク別の予備枠解放:** 申込者は `PREMIUM`（5%）と `STANDARD`（95%）に分かれる。正式枠 `100` は全員対象だが、予備枠 `+10` は **`PREMIUM` のみに開放**する。
3. **ロック待ちでの優先制御と無飢餓（追い越し上限 `K = 3`）:** 競合して待機キューに入ったとき、`PREMIUM` は `STANDARD` より先に処理する。ただし単純に「PREMIUM が空になるまで STANDARD を待たせる」とバースト時に飢餓（Starvation）が起きるため、先頭側の `STANDARD` が後続の `PREMIUM` に **3 回追い越されたら次は必ずその `STANDARD` を通す**ルールを入れる。
4. **同一人物の重複予約禁止:** 同名（前後空白除去後）の申込者は 1 イベントにつき最大 1 件しか予約できない（ダブルサブミット防止）。

リポジトリには、この仕様に対して **わざと穴を空けた `backend-naive`（ポート 8081）** と **全ガードを入れた `backend-guarded`（ポート 8082）** の 2 つを同居させ、同じ 200 並列バーストと同名 2 並列リクエストをぶつけて比較できるようにしました。

---

## 3. 非構造化 Markdown 仕様と形式手法＋決定論的ゲートの比較

一般的な SDD のように非構造化 Markdown で詳細スペックを書き人間・LLM でレビューする方式と、今回の「コンパクトな仕様メモ + TLA+ モデル検査 + Java の決定論的テスト・ゲート」方式を比較すると、得意領域がはっきり分かれます。

| 観点 | 非構造化 Markdown 仕様 + LLM レビュー型 | 形式手法 (TLA+) + 決定論的ゲート型（今回） |
| --- | --- | --- |
| 仕様書の分量と保守性 | 網羅しようとすると文書が肥大化し、コードとの同期が崩れやすい | ポリシー・エラー・ログ仕様を `spec/README.md` の 75 行に絞り、並行仕様の核を `OverbookingSafe.tla`（367 行、自動変換部含む）に集約 |
| 抜け漏れ・並行バグの発見 | 人間・LLM の読み落としが起きる（確率的） | TLC が有限範囲の全インターリーブ（今回 24,594 固有状態）を 1 秒で全探索（決定論的） |
| 実装の品質保証 | コードレビューやスポット的な単体テスト頼みになりやすい | jqwik、PITest、ArchUnit、Spotless、42 件の自動テストと 200 並列テストの 5 層ゲートで機械判定 |
| AI エージェントとの相性 | レビュー指摘が曖昧だと修正が堂々巡りしやすい | ArchUnit の `.because()`、PITest の生存変異、TLC の反例トレースがそのまま具体的な修正指示になる |
| 導入のハードル | 低い（自然言語で誰でも書き始められる） | 中から高（TLA+ 記法やツール設定の学習コストがかかる） |
| 業務担当者との合意形成 | 得意（そのまま読める） | **弱点**（TLA+ を直接読める関係者は少ない。6 章で扱う） |

どちらかが万能ではありません。**業務の意図を言語化する入口は自然言語が強く、並行性・境界条件・構造ルールが破られていないことの保証は決定論的ツールが圧倒的に強い**というのが、今回の実験で得た結論です。

---

## 4. 5 層の決定論的ゲートと実測結果

今回の `backend-guarded` では、1 つのツールに全部を背負わせるのではなく、役割の違う 5 つのゲートを重ねました。

```text
[1] TLA+ / PlusCal (spec/)       : 並行プロトコルの安全性と無飢餓を小規模で全状態探索
[2] jqwik (Property-Based Test)  : 純粋ドメインロジックを 5:95 ランダム列で大量検証
[3] PITest (Mutation Test)       : バイトコード変異を注入し、テスト群自体の検出力を検証
[4] ArchUnit / Spotless          : 層違反・エラー定義分散・トランザクション境界漏れを遮断
[5] 200 並列実 DB テスト + 構造化ログ : 実 SQL・DB UNIQUE 制約・Virtual Threads の実挙動と不変条件ログを検証
```

### 層 1: TLA+ / PlusCal（24,594 固有状態を 1 秒で全探索）

TLA+ では、アプリと同じ 200 件ではなく最小スケール（正式枠 2 + 予備枠 1、追い越し上限 `MaxOvertakes = 1`、重複名 `"alice"` を含む 5 ワーカー、同時 CAS 実行枠 2）で全実行順序を探索しました。

- **ガードなし (`mise run tlc:bug`):** 終了コード `12`（0 秒）。わずか 5 状態の反例トレースで、`s1` と `s2`（どちらも `"alice"`）が未予約を確認した直後に両方確定してしまう `NoDuplicateGuest` の TOCTOU 違反を即座に検出しました。
- **ガードあり (`mise run tlc:safe`):** 終了コード `0`（1 秒）。**52,436 生成状態・24,594 固有状態・深さ 18** を全探索し、8 つの安全性不変条件（`WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、`BoundedOvertakes`、`VersionMatchesReservedCount`、`FullImpliesTierLimitReached`、`DuplicateImpliesGuestBooked`、`TypeOK`）と無飢餓・終了性（`Termination`）のすべてをエラー 0 で通過しました。

#### 実験中の学び: 「書いただけで守っていない TLA+ 不変条件」に気づいた話

最初の `v0.0.1` では、同じ原子ステップ内で更新した 2 変数を比較する恒真な不変条件や、`TypeOK` の値域を `0..MaxAllowed` に狭めてしまったためにバグ混入時に本命の安全性不変条件より先に `TypeOK` が落ちてしまうミスがありました。レビューでこの罠に気づいてからは、**TLA+ 側にも到達可能性プローブ（5 分岐すべてに到達するか）とミューテーション検査（改変で狙った不変条件だけが落ちるか）**を当てるようにしました。

### 層 2・3: モデルから Java への翻訳（jqwik と PITest 変異殺傷率 98%）

ここで最も大事な問いが浮かびます。

> **「TLA+ のモデルが完全でも、Java の実装がグダグダになったら意味がないのでは？」**

その通りです。TLA+ は Java のバイトコードを検証しません。そこで本リポジトリでは、モデルと実装の乖離を次の 3 点で塞ぎました。

1. **1 対 1 の構造同型:** `OverbookingSafe.tla` の純粋関数 `NextEligibleIndex` / `UpdateOvertaken` を Spring 非依存の [PriorityScheduler.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/domain/PriorityScheduler.java)（87 行）へ、枠判定を [OverbookingPolicy.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/domain/OverbookingPolicy.java)（58 行）へそのまま写像しました。また、TLA+ の `AdmitAndRead`（待機）と `CasCommit`（確定）の分離に従い、待機キュー（[PriorityAdmissionQueue.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/service/PriorityAdmissionQueue.java)）を非トランザクションに、単発 CAS 更新（[ReservationCommitter.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/service/ReservationCommitter.java)）だけに `@Transactional` を付与することで、「待機中に DB コネクションを握りつぶす」実務あるあるのバグを設計段階で排除しています。
2. **jqwik による不変条件の移植:** TLA+ で検証した 4 つの不変条件（上限遵守・予備枠の PREMIUM 限定・重複なし・追い越し回数 `<= K`）をそのまま [OverbookingPolicyPropertyTest.java](../backend-guarded/src/test/java/com/example/overbooking/guarded/OverbookingPolicyPropertyTest.java) に記述し、任意の枠数と 5:95 ランダム入力列で検証しました。
3. **PITest によるミューテーションテスト (`mise run mutation:guarded`):** Java バイトコードの `<` を `<=` に変えたり条件分岐を反転させたりして、テスト群が本当に変異を殺せるかを実測しました（閾値 `85%`）。

```text
>> Line Coverage (for mutated classes only): 200/206 (97%)
>> Generated 118 mutations Killed 116 (98%)
>> Mutations with no coverage 0. Test strength 98%
```

`OverbookingErrorCode`、`OverbookingLogEvent`、`RequestTraceFilter`、`AdmissionDecisionSnapshot`、`PriorityScheduler.dequeueNext`、`OverbookingPolicy`、`EventState` はすべて **100% 殺傷**、全体でも **116 / 118（98%）** を殺傷し、未カバー変異は 0 件でした。なお Java 25 + Spring Boot 4.1.2（JUnit 6.0.3 BOM）環境では `info.solidsoft.pitest` が古い `junit-platform-launcher` を引き込むため、`addJUnitPlatformLauncher.set(false)` が必要になる点も実機でハマって解消した実務ノウハウです。

### 層 4: ArchUnit と Spotless（「あとから崩れる」を防ぐ）

[ArchitectureTest.java](../backend-guarded/src/test/java/com/example/overbooking/guarded/ArchitectureTest.java) には 5 つのルールを置き、`.because()` に AI エージェントや開発者が迷わず直せる具体的な代替クラス・パッケージ名を明記しました。

1. `noFieldInjection`: `@Autowired` フィールドインジェクション禁止（コンストラクタ注入へ誘導）。
2. `controllersShouldNotAccessRepositoriesOrJdbcDirectly`: Controller から Repository / `JdbcClient` への直接依存禁止。
3. `transactionalOnlyInServiceLayer`: `@Transactional` の配置を `..service..` パッケージ限定に強制。
4. `noGenericExceptionsThrown`: 汎用例外（`RuntimeException`、`IllegalStateException`、`IllegalArgumentException` 等）の直接スロー禁止。
5. `errorMetadataCentralizedInErrorCatalog`: `DomainException` 継承クラスの配置を `..exception..` に限定し、`HttpStatus` / `URI` への直接依存と Controller 層での `URI.create` 呼び出しを禁止。

### エラーとログもモデリング対象にする（カタログ設計 + `DEBUG` 判断スナップショットによるオフライン不変条件検証）

予約ロジックをどれだけ堅牢にしても、**場当たり的な HTTP エラー文言**と**場当たり的なログ出力**は放っておくとすぐ仕様からズレます。そこで今回の v2 では、エラー応答と構造化ログもドメインと同じく型付きカタログとしてモデリングしました。

#### 1. エラーカタログ (`OverbookingErrorCode`) と日英 i18n

[OverbookingErrorCode.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/exception/OverbookingErrorCode.java)（80 行）に全 5 種のエラー（`EVENT_NOT_FOUND`、`VALIDATION_ERROR`、`EVENT_CAPACITY_EXCEEDED`、`DUPLICATE_RESERVATION`、`OPTIMISTIC_LOCK_CONFLICT`）の HTTP ステータス、RFC 9457 `type` URI、`messageKey`、ログレベルを集約しました。

- 表示文言は UTF-8 の `messages.properties`（日本語既定）と `messages_en.properties`（`Accept-Language: en` で切替）へ外出しし、レスポンスの RFC 9457 `ProblemDetail` には `errorCode` と `messageKey` の両方を返します。
- `ErrorCatalogUnitTest`（3 テスト）が全定数の一意性、4xx ステータス、日英 `.title` / `.detail` の解決を網羅検証し、前述の ArchUnit 第 5 ルール（`errorMetadataCentralizedInErrorCatalog`）が個別コントローラや例外クラスへのメタデータ直書きをビルド時に止めます。

#### 2. 構造化ログカタログ (`OverbookingLogEvent`) と本番・診断スコープ分離

ログ出力には Spring Boot 4.1.2 標準搭載の Logstash JSON 出力（`logging.structured.format.console: logstash`）を使い、`RequestTraceFilter` で `X-Request-Id` を検証・採番して MDC へ格納します。200 並列バーストの Virtual Threads にも親スレッドの MDC と `simulationIndex` を明示的に引き継いでいます。

[OverbookingLogEvent.java](../backend-guarded/src/main/java/com/example/overbooking/guarded/logging/OverbookingLogEvent.java)（141 行）では、全 7 イベントを `LogScope` で次の 2 系統に厳格分離しました。

- **`PRODUCTION` スコープ（5 イベント）:** 本番既定の `INFO` 以上で出力する業務・境界イベント（`reservation_confirmed`、`reservation_rejected`、`problem_detail_returned`、`simulation_completed`、`event_reset`）。
- **`DIAGNOSTIC_DEBUG` スコープ（2 イベント）:** `DEBUG` 有効時のみ出力する判断スナップショット（`admission_decision_trace`、`commit_decision_trace`）。

`OverbookingLogEvent` のコンストラクタ自体が「`DIAGNOSTIC_DEBUG` なのに `DEBUG` 以外のレベル」「`PRODUCTION` なのに `DEBUG` レベル」という不正設定を例外で拒否します。さらに呼び出し側も `log.isDebugEnabled()` でガードしているため、本番既定（`INFO`）では高頻度の判断スナップショットが **0 件** に抑えられます（`StructuredLoggingTest` で自動検証済み）。

#### 3. 出力された JSON ログ実例とオフライン不変条件検証

本番既定（`INFO`）で 200 件バーストを実行すると、集約結果の `simulation_completed` が出力されます。

```json
{"@timestamp":"2026-12-12T09:36:51.408371+09:00","@version":"1","message":"Burst simulation completed","logger_name":"com.example.overbooking.guarded.service.EventReservationService","thread_name":"http-nio-auto-1-exec-1","level":"INFO","level_value":20000,"httpMethod":"POST","httpPath":"/api/events/1/simulate","requestId":"trace-sim-003","event":"simulation_completed","eventId":1,"totalRequests":200,"premiumRequests":10,"standardRequests":190,"confirmed":101,"full":90,"duplicate":9,"conflict":0,"maxOvertakes":3,"totalCasRetries":173,"totalDurationMs":59.55,"overbooked":false,"duplicateGuests":0,"bufferViolations":0}
```

一方、調査や検証で `DEBUG` を有効にすると、待機キューの選出ごとに `admission_decision_trace`（5 種の `AdmissionReason` を網羅）、DB コミット判定ごとに `commit_decision_trace`（`BASE_CAPACITY` / `PREMIUM_BUFFER` / `NONE`）が出力されます。

```json
{"@timestamp":"2026-12-12T10:12:58.937678+09:00","@version":"1","message":"Admission decision snapshot","logger_name":"com.example.overbooking.guarded.service.EventReservationService","thread_name":"virtual-463","level":"DEBUG","level_value":10000,"httpPath":"/api/events/1/simulate","simulationIndex":"35","httpMethod":"POST","requestId":"trace-debug-burst","event":"admission_decision_trace","eventId":1,"guestName":"SimGuest-Prem-006","tier":"PREMIUM","admissionReason":"PREMIUM_OVERTAKE","requeued":false,"selectedIndex":28,"queueDepthBefore":196,"waitingPremiumBefore":8,"waitingStandardBefore":188,"blockingStandardWaiting":false,"overtakenCount":0,"overtakenByThisAdmission":28,"maxOvertakes":3,"activeCommitsAfter":4,"maxConcurrentCommits":4,"queueWaitMs":2}
```

```json
{"@timestamp":"2026-12-12T10:12:59.052398+09:00","@version":"1","message":"Commit decision snapshot","logger_name":"com.example.overbooking.guarded.service.ReservationCommitter","thread_name":"virtual-599","level":"DEBUG","level_value":10000,"httpPath":"/api/events/1/simulate","simulationIndex":"171","httpMethod":"POST","requestId":"trace-debug-burst","event":"commit_decision_trace","eventId":1,"guestName":"SimGuest-Prem-004","tier":"PREMIUM","outcome":"CONFIRMED","slotZone":"PREMIUM_BUFFER","capacity":100,"overbookingLimit":10,"tierLimit":110,"reservedCountBefore":100,"reservedCountAfter":101,"versionBefore":100,"versionAfter":101,"errorCode":"NONE"}
```

2 行目の `admission_decision_trace` からは、Virtual Thread (`virtual-463`) 上で `requestId` と `simulationIndex` が保たれたまま、`SimGuest-Prem-006` が先頭側の待機 `STANDARD` 28 件を追い越して選出された事実（`blockingStandardWaiting: false` かつ `activeCommitsAfter: 4 <= maxConcurrentCommits: 4`）が 1 行で読めます。3 行目の `commit_decision_trace` からは、`SimGuest-Prem-004` が `reservedCountBefore: 100` から `101` へ進み、`PREMIUM_BUFFER` 枠へ確定した遷移（`versionBefore: 100` から `versionAfter: 101`）が確認できます。

さらに `StructuredLoggingTest`（6 テスト）には、この `DEBUG` ログを全行パースしてドメイン不変条件と突き合わせる**オフライン不変条件検証器**を組み込みました。200 並列バーストの `DEBUG` 実行では、`AdmissionReason` の全 5 分岐が実際に観測され、**不変条件の矛盾は 0 件**でした。

| `AdmissionReason` | 観測回数（200 並列 `DEBUG` 実行） | 意味 |
| --- | --- | --- |
| `STANDARD_OVERTAKE_LIMIT_REACHED` | 247 | 追い越し上限 `K = 3` に達した `STANDARD` を優先保護 |
| `STANDARD_NO_PREMIUM_WAITING` | 88 | 待機中 `PREMIUM` がいないため先頭 `STANDARD` を処理 |
| `PREMIUM_AT_HEAD` | 32 | キュー先頭が `PREMIUM`（追い越しなし） |
| `PREMIUM_OVERTAKE` | 9 | 後続 `PREMIUM` が `STANDARD` を追い越して先行 |
| `STANDARD_AHEAD_OF_BLOCKING_STANDARD` | 3 | `K = 3` 到達 `STANDARD` より前にいる `STANDARD` を FIFO 順で消化 |

テスト全体としては `mise run test:guarded` で **42 / 42 テスト**、`mise run test:naive` で **6 / 6 テスト**、`mise run test:frontend` で **21 / 21 テスト（`tsc --noEmit` エラー 0）** がすべて通過しています。

### 層 5: Java 25 Virtual Threads と比較 UI による実起動検証

実起動した `backend-naive`（8081）と `backend-guarded`（8082）の v2 JAR に対し、共通ブラウザ UI（`http://localhost:5173`）から同じ **200 件バースト（5:95、重複ペア 10 組）** と **同名 2 並列** を実行した実測結果です。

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

`backend-guarded` で `PREMIUM` の平均待機が `131.6ms`、`STANDARD` が `258.3ms` と明確な優先差を出しつつ、最大追い越し回数は `3 / 3` で頭打ちになり、全 10 名の `PREMIUM` が正式枠と予備枠に収まっています（確定合計 101 件のうち 100 件目が正式枠、101 件目が `PREMIUM` による予備枠 1 件）。

#### 同名 2 並列（`DoubleSubmit-Alice`）の実測比較

ブラウザから同一ゲスト名 `DoubleSubmit-Alice` を 2 並列で送信すると、差はさらに分かりやすくなります。

- **`backend-naive` (8081):** 非ロックの `SELECT COUNT(*)` を両方が通過し、2 件とも確定して **重複 1 名** が発生する。
- **`backend-guarded` (8082):** 1 件のみ確定し、もう 1 件は `HTTP 409 Conflict` の RFC 9457 `ProblemDetail`（`errorCode: DUPLICATE_RESERVATION`、`messageKey: error.overbooking.duplicate_reservation`）で拒否される。

操作の流れを動画にしたものが次の GIF です（初期画面、`?` ポップオーバー、200 件バースト、ドリルダウン、同名 2 並列、手動予約の順に切り替わります）。

![200 件バーストから同名 2 並列までの操作デモ](./images/demo-v2.gif)

200 件バースト直後の画面です。左のガードなしは `200 / 110` で超過・重複・予備枠侵入がすべて赤く表示され、右のガードありは上限内で 4 つの不変条件が 0 のまま、最大追い越しが `3 / 3` で止まっています。

![200 件バースト後の並列比較画面](./spec/images/03-burst-200-compare.png)

### 層 6: 実行ログをモデルに照らして事後検査する（`verify-log-trace`）

ここまでの検証は、いずれも「テストが走った時点」の保証です。では、実際にサーバーを動かして出たログは、モデルの約束と矛盾していないでしょうか。これを機械的に確かめるために、ログを読んでモデルとの合致を検査するツール（[scripts/verify-log-trace.mjs](../scripts/verify-log-trace.mjs)、依存ライブラリなしの Node スクリプト）を作りました。

```bash
# DEBUG を有効にして backend-guarded を起動し、バーストなどを実行したあとで検証
mise run logs:verify -- --file docs/evidence/debug-trace-burst-200.jsonl --require-debug
```

このツールは、構造化ログの全イベントについて、次の二つを検査します。

1. **スキーマ。** `OverbookingLogEvent` が定める必須フィールドが全て揃っているか。診断用イベントが `DEBUG` 以外で出ていないか。
2. **TLA+ モデルの不変条件。** 入場判断ログでは `BoundedOvertakes`（追い越しは `K` 回まで）と 5 種の入場理由の整合を、確定判断ログでは `WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、件数と版番号がちょうど 1 ずつ進む CAS の遷移を検査します。さらに、バースト完了の集計ログと、個々の判断ログを突き合わせます。

200 件バーストに加えて予備枠への `PREMIUM` 追加 1 件、重複拒否 1 件、満席拒否 1 件を連続実行して取得した `DEBUG` ログ（1,035 件のドメインイベント、証跡は [docs/evidence/debug-trace-burst-200.jsonl](./evidence/debug-trace-burst-200.jsonl)）の検査結果は次のとおりです。

```text
log-trace: OK (1035 JSON lines, 1035 domain events, 0 non-JSON lines, 0 violation(s))
events: event_reset=1, admission_decision_trace=414, commit_decision_trace=414, reservation_confirmed=102, reservation_rejected=101, simulation_completed=1, problem_detail_returned=2
admission reasons: PREMIUM_AT_HEAD=18, PREMIUM_OVERTAKE=9, STANDARD_NO_PREMIUM_WAITING=85, STANDARD_OVERTAKE_LIMIT_REACHED=296, STANDARD_AHEAD_OF_BLOCKING_STANDARD=6
commit outcomes: CONFIRMED=102, FULL=90, DUPLICATE=11, CAS_CONFLICT=211
slot zones: BASE_CAPACITY=100, PREMIUM_BUFFER=2
summary cross-checks: 4/4 matched
```

「違反 0 件」だけでは、検査が甘いだけかもしれません。そこで、このツール自身の検出力も確かめました。単体テスト 14 件に加えて、**実際のログの 1 行だけを書き換えて**、見つけられるかを試しています。

| 実ログへの改ざん | 検出結果 |
| --- | --- |
| 「上限到達で守られた STANDARD」の理由を「PREMIUM 不在で通った」に書き換える | `ADMISSION_REASON_MISMATCH`（待機中の PREMIUM が 6 人いるのに矛盾） |
| 予備枠への確定を PREMIUM から STANDARD に書き換える | `BUFFER_RESERVED_FOR_PREMIUM` |
| 重複拒否の判断ログを 1 行削除する | `SUMMARY_TRACE_MISMATCH`（集計は 10 件、判断ログは 9 件） |

いずれも 1 件ずつ、行番号付きで検出できました。

#### ログ分析から得られたインサイト

検査ツールが「違反 0 件」を出すこと自体より、**実ログを読んで設計意図と実際の動きの違いが見えたこと**が収穫でした。以下は、上記の取得ログ（1 回分の実行）から得た観測であり、負荷条件によって数値は変わります。

1. **「追い越し 3 回」に達すると一時停止し、列の前がはけると再開する波ができる。** 1 人の `PREMIUM` が後ろから追い越すたびに、その前に並んでいた `STANDARD` 全員の「追い越された回数」が 1 ずつ増えます。このログでは `PREMIUM_OVERTAKE` 1 回あたり 20〜82 人の `STANDARD` をまとめて追い越していたため（実測値: 20、27、27、47、48、52、62、63、82 人）、序盤に `PREMIUM` が 20〜27 人単位で 3 回連続して追い越した時点で、前方に並んでいた `STANDARD` の一群が一斉に上限 `K = 3` に達しました。上限に達した人が先頭側にいるあいだは後続 `PREMIUM` の追い越しが止まり、その人たちが順に処理されて列から抜けると、別の `PREMIUM` が後続の `STANDARD` を 47〜82 人まとめて追い越す波が繰り返されました。この仕組みによって飢餓は防げましたが、バースト序盤の `PREMIUM` が 17〜20ms で入場したのに対し、終盤まで待たされた `PREMIUM`（`SimGuest-Prem-003` / `004`）は 175〜186ms かかっており、`STANDARD` でも延べ 107 人（再試行を含め 296 回）が上限到達による保護対象になりました。
2. **優先による待機時間の差は、再試行を除いた「初回入場」で比べる必要がある。** すべての入場判断で平均を取ると `PREMIUM` 30.07ms、`STANDARD` 73.95ms でした。しかしこの平均には、CAS 競合のあと先頭へ戻された再試行（ほぼ待たずにすぐ順番が来るため平均 0.0〜0.3ms）が大量に混ざっています。再試行を除いて最初に並んだときの待ち時間だけで比べると、`PREMIUM` 73.8ms に対して `STANDARD` 148.8ms（約 2 倍の差）でした。競合リトライが多い処理では、初回と再試行を分けて集計しないと待ち時間の実態を見誤ります。
3. **コミット判断の半数（50.97%）が CAS 競合だった。** 414 件のコミット判断のうち 211 件が競合で、確定は 102 件でした。競合しても 409 にせず内部でやり直すため利用者からは見えませんが、同時実行数 4 の設定では、確定 1 件あたり約 2 回の空振りが起きています。もし単一カウンタの増減だけを守る設計であれば、`UPDATE` 文の条件に上限チェックを直接書く条件付き更新（`WHERE reserved_count < 上限`）のほうが、この空振りを減らせることがログから定量的に裏付けられました。
4. **200 件バーストだけでは、予備枠 10 件のうち 1 件しか使われなかった。** バースト内の `PREMIUM` 10 人のうち 9 人は優先処理によって正式枠（`BASE_CAPACITY` 100 枠）が埋まる前に入り、予備枠（`PREMIUM_BUFFER`）を使ったのは終盤に入場した 1 人（`SimGuest-Prem-004`）だけでした（ログ内のもう 1 件はバースト後に手動で追加した分です）。`PREMIUM` を優先して早く処理すると正式枠を先に消費するため、予備枠の出番が減ります。この負荷条件で「予備枠 10 件が多すぎないか」「本当に必要か」はツールやモデル検査では決められず、業務側で妥当性（Validation）を判断すべき論点です。
5. **集計ログと個別ログの突合で、記録漏れも検知できる。** バースト終了時の `simulation_completed` が報告した集計（確定 101、満席 89、重複 10、CAS 再試行 211）は、`DEBUG` の確定判断ログを 1 行ずつ集計した値と 4 項目すべてで一致しました。結果のサマリーだけでなく途中の判断ログも残して突き合わせられるようにすると、集計バグやログの欠落も事後に見つけられます。


---

## 5. 実験を通じて見えてきた「ブラウザ検証」と「UI 引き算」のリアルな落とし穴

形式手法やバックエンドのテストだけでは拾えない現実の罠もありました。

- **ブラウザの HTTP/1.1 同時接続数 6 の壁:** 初期 UI でブラウザの `fetch` から 10 件同時送信したところ、Chromium の同一オリジン 6 接続上限により `6 + 4` に直列化され、上限 6 の `backend-naive` でオーバーブッキングが再現しませんでした。v2 では 200 件バーストをサーバー側の `POST /api/events/{eventId}/simulate`（Java 25 Virtual Threads）へ委譲し、2 接続で完結する **同名 2 並列** だけをブラウザから直接投げる役割分担に整理しています。
- **「全部見せる UI」は見ていて疲れる（Summary から Drill-Down へ）:** 200 件の生リクエストをそのまま並べると画面が情報過多で視線が散ります。そこで v2 の比較 UI は、常時表示を上部の 3 ボタン（**200件バースト (5:95)**、**同名2並列**、**リセット**）、1 行の診断ストリップ（**?** の `HelpPopover` と **予備枠へ PREMIUM 1件** CTA 付き）、3 ゾーンの `CapacityGauge`、4 セルの不変条件ストリップ（`超過` / `重複` / `予備枠侵入` / `最大追い越し`）、2 行の `TierSummaryTable` に絞りました。詳細な一覧は既定で閉じた `<details>` のドリルダウン（`違反ケース`、`優先追い越し`、`409 拒否内訳`、`全件検索` の 4 タブ）と手動予約ドロワーへ逃がすことで、パッと見の静けさと深掘りしやすさを両立しています。

---

## 6. 残される 2 つの本質的な課題と、これからの方向性

TLA+ と Java の 5 層ゲートを組み合わせても、まだ解けていない大きな課題が 2 つ残ります。

### 課題 1: 「正しく作れたか（Verification）」と「作るべきものが正しいか（Validation）」は別問題

TLA+ と PITest は「定義した仕様通りに動くこと」を高い精度で担保してくれます。しかし、**「そもそも追い越し上限は `K = 3` でビジネス上妥当か」「予備枠を PREMIUM 限定にしてクレームにならないか」**という要件の妥当性そのものは、数式やテストツールだけでは決められません。ここを誤ると、「間違った仕様を完璧に実装したシステム」ができあがります。

### 課題 2: TLA+ を読める人が少ない問題と、動的生成によるユーザーレビュー

開発現場で PdM や業務担当者、あるいは TLA+ に馴染みのないチームメンバーに `.tla` ファイルを渡して「これで合っていますか」と聞いても、レビューは機能しません。かといって人間が手作業で別ドキュメントを二重管理すると、すぐに仕様とコードが乖離します。

今後の解決策として有望なのは、**形式仕様（TLA+）と不変条件テストを唯一の正（Single Source of Truth）に保ちつつ、そこから人間に読みやすい解説文・状態遷移図・対話型シミュレータを動的に生成してユーザーレビューを受ける仕組み**です。

- TLA+ の定数・不変条件・反例トレースをもとに、LLM が業務言葉のレビュー用サマリーやシナリオ例を自動生成する（LLM の強みである翻訳・説明に役割を集中させる）。
- 今回作成した比較 UI のように、関係者が自分の手でボタンを押して「200 人来たら PREMIUM と STANDARD がどう扱われるか」を体感しながら仕様の妥当性（Validation）を合意する。

この方針の実践として、本リポジトリには `.agents/skills/write-business-spec/` と検査ツール（`scripts/spec-tool.mjs`）を移植し、**合意用の読み物仕様書**を実際に整備しました（[docs/spec/README.md](./spec/README.md)）。TLA+ や Java を読めない人が、業務ルールと画面の挙動に合意できることを狙っています。

| 文書 | 合意する内容 |
| --- | --- |
| [データモデルと用語集](./spec/data-model.md) | 用語、ER 図、枠の使われ方、エラーカタログ（利用者に見せる文言を含む）、ログ方針 |
| [UC-01 予約受付と優先待機](./spec/UC-01_reservation-and-priority.md) | 予備枠、追い越し上限、重複防止、同時更新の衝突の扱い、7 つの不変条件 |
| [UI-01 画面仕様と操作マニュアル](./spec/UI-01_screen-spec-and-manual.md) | 実機スクリーンショット付きの画面仕様と操作手順 |

これらの文書は、コードや TLA+ から決定論的に抽出した事実（`mise run spec:extract`）をもとに書いています。各文書の 1 行目に元ファイルのハッシュを記録しているため、元のコードが変わると `mise run spec:check` が「この文書は古い」と知らせます。業務上の背景のように人間が固定したい注釈は、`human-freeze` ブロックとして残せます。AI が再生成しても、その本文は 1 文字も書き換わりません。

そして各文書の末尾には、**合意してほしい論点**を書き出しています。たとえば、先ほどのログ分析で見えた「予備枠 10 件は適切か」「追い越し上限 3 回は期待通りか」は、まさにここで業務担当者に問うべき論点です。検証の仕組みが「正しく作れたか」を保証し、読み物が「作るべきものが正しいか」の議論の材料を渡す、という分担です。

**合意と翻訳は自然言語と UI（＋LLM）で、正しさの保証は形式手法と決定論的ゲートで**という役割分担こそが、AI 時代の開発プロセスとして最も現実的で強い落としどころだと考えています。

---

## 7. まとめ

- 非構造化 Markdown 仕様と LLM 推論レビューだけでは、並行性・飢餓・境界条件の検証に限界がある。
- **TLA+（並行プロトコル）+ jqwik（性質）+ PITest（テストの検出力 98%）+ ArchUnit / Spotless（構造とエラーカタログ集約）+ 実 DB 200 並列テストと構造化ログ不変条件検証**の 5 層ゲートを組み合わせることで、確率的な推論ではなく決定論的な仕組みで品質を担保できる。
- エラー応答（`OverbookingErrorCode`）と構造化ログ（`OverbookingLogEvent`）もモデリング対象に含めると、本番ログの静けさを保ちながら `DEBUG` 判断スナップショットで実動トレースの不変条件まで事後検証できる。
- モデルとコードの乖離は「純粋ドメインの 1 対 1 写像」と「不変条件の自動テスト移植」で大幅に縮められる。
- テストが通るだけでなく、**実際に動かしたときのログも、`verify-log-trace` でモデルの不変条件に照らして事後検査できる**。実ログを分析すると、設計時には気づきにくい実態（1 回の追い越しで数十人まとめて進むため追い越し停止と再開の波が起きること、CAS 競合が確定の約 2 倍あり初回待機と再試行を分けて測る必要があること、バーストでは予備枠が 10 件中 1 件しか使われないこと）が見え、要件の妥当性を議論する材料になる。
- TLA+ を読めない人との合意は、コードから決定論的に抽出した事実を土台にした**業務用語の読み物**（[docs/spec/README.md](./spec/README.md)）と、実機スクリーンショット付きの操作マニュアルで行う。鮮度はハッシュで機械的に守る。
- 一方で「要件そのものの妥当性確認（Validation）」と「非専門家への仕様共有」は依然として人間の領域であり、形式仕様から読み物・図・動くシミュレータを動的生成してレビューする仕組みづくりが次のテーマになる。
