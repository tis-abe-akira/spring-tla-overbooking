# 報告: 居眠り床屋（formalize-spec → implement-from-spec）

- メモ: `spec/README.md`（末尾に「補足」を追記）
- 作業者が決めたことと理由: `spec/DECISIONS.md`
- バインディング: `.agents/formal-binding.md`
- 台帳とラベル対応の詳細: `spec/LEDGER.md`
- モデル: `spec/BarberShop.tla` / `.cfg`（安全モデル）、`spec/BarberShopBug.tla` / `.cfg`（バグモデル）
- 実装: `src/main/java/barbershop/BarberShop.java`, `ShopRules.java`（Java 25、フレームワークなし、Gradle）
- テスト: `src/test/java/barbershop/BarberShopRulesTest.java`, `ShopRulesPropertyTest.java`, `ShopHarness.java`（JUnit 5）

## 1. ルール台帳（formalize-spec 手順 2）

| # | ルール | 置き場所 | モデル内の名前 |
|---|---|---|---|
| R1a | 来店: 空きがあれば座る、なければ帰る | ガード | ラベル `Enter`、演算子 `HasRoom(q, chairs)` |
| R1b | 待っている客は常に `Chairs` 以下 | 不変条件 | `QueueBounded` |
| R2a | 寝ている床屋を座った客が起こす | ガード | ラベル `Enter`、演算子 `MustWake(b)` |
| R2b | 寝ている間に待つ客がいない（起こし忘れの禁止） | 不変条件 | `NoSleepingWithWaiters` |
| R3a | 一番早く座った客を呼ぶ（先着順） | 不変条件 + ガード | `FifoOrder`; ラベル `Check`、演算子 `NextCustomer(q)`, `Without(q, c)` |
| R3b | 散髪中は同時に 1 人まで | 不変条件 | `AtMostOneInChair` |
| R4 | 待つ客がいなければ寝る | ガード | ラベル `Check`、演算子 `ShouldSleep(q)` |
| R5 | 座った客はいつか必ず散髪を終える | 時相性質 | `SeatedAreServed`（`Barber` プロセスの weak fairness が前提） |
| R6 | `Chairs` ≥ 1（補足） | モデル外: 入力の境界 | `ASSUME Chairs >= 1`、コンストラクタが `IllegalArgumentException` |
| R7 | 散髪は有限時間で終わる（補足、R5 の前提） | モデル外: 環境の前提 | `runBarber` に渡すコールバックが戻ること |

補助の不変条件（メモのルールではない）: `TypeOK`, `WaitingMatchesQueue`, `ChairMatches`。

## 2. ラベルと原子単位・実装の対応

原子単位はすべて `BarberShop` の 1 本の `ReentrantLock lock` の 1 回の保持。`await` で始まるラベルは保持の先頭の `while (!cond) condition.await()` ループに対応する（条件が偽の間は読むだけでロックを手放す＝スタッター）。

| ラベル | プロセス | 原子単位（実装） |
|---|---|---|
| `Check` | Barber | `BarberShop.callNextOrSleep()` の 1 保持: `while (barberAsleep) barberWake.await()` の後、寝る（R4）か、待合の先頭を椅子へ呼ぶ（R3） |
| `Cut` | Barber | `BarberShop.finishHaircut()` の 1 保持: 椅子の客を DONE、椅子を空に、`haircutDone.signalAll()`。散髪そのもの（コールバック）は `Check` と `Cut` の間でロックなしに走り、共有状態に触れない |
| `Enter` | Customer | `BarberShop.enter()` の 1 保持: 空き確認、整理券と待ち行列への追加、寝ていれば起こす（`barberWake.signal()`）、満席なら帰す |
| `Leave` | Customer | `BarberShop.awaitDone(ticket)` の 1 保持: `while (state != DONE) haircutDone.await()`、整理券を忘れる |

純粋演算子 → 実装（`ShopRules`）:

| 演算子 | メソッド |
|---|---|
| `HasRoom(q, chairs)` | `ShopRules.hasRoom(int waiting, int chairs)` |
| `MustWake(b)` | `ShopRules.mustWake(boolean barberAsleep)` |
| `ShouldSleep(q)` | `ShopRules.shouldSleep(SequencedCollection<?>)` |
| `NextCustomer(q)` | `ShopRules.nextCustomer(SequencedCollection<T>)` |
| `Without(q, c)` | `ArrayDeque.remove(c)`（客は重複しないので同じ） |

定数: `Chairs` → コンストラクタ引数 `BarberShop(int chairs)`。`N`（客の数）はモデルの境界のみで実装の定数ではない。
モデル変数: `queue` → `ArrayDeque<Long> queue`、`barber` → `boolean barberAsleep`、`chair` → `long chair`、`cstate` → `Map<Long, CState> states`、`seated` / `called` の履歴 → カウンタ `nextTicket` / `calledCount` とフラグ `calledInSeatingOrder`。各保持の終わりで `assert invariantsHold()` が安全モデルの 7 つの不変条件を言い直して確認する（テストではアサーション有効）。

翻訳器の規則表の外の演算子: 翻訳器がないため規則表はない。`SelectSeq`（`Without`）と `\o`（`FifoOrder`）を使用。

## 3. TLC の数字（`N` = 4, `Chairs` = 2）

| 実行 | 結果 |
|---|---|
| 安全モデル `spec/BarberShop.tla` | exit 0、違反なし。8,405 states generated、3,481 distinct states、深さ 18。時相性質の検査は 13,924 distinct states（4 branches） |
| バグモデル `spec/BarberShopBug.tla` | exit 12、`Invariant NoSleepingWithWaiters is violated`。反例は 7 状態（床屋が空の待合を見る → 客が座り、床屋が起きているので起こさない → 床屋が寝る）。最後の実行で 404 states generated / 294 distinct（並列探索なので実行ごとに多少変わる） |

## 4. ゲートの結果と件数（最終実行、その後コード・モデルの編集なし）

| ゲート | コマンド | 結果 |
|---|---|---|
| model check (safe) | `.agents/skills/formalize-spec/run-tlc.sh spec/BarberShop.tla` | 緑（exit 0、上の数字） |
| model check (bug) | `.agents/skills/formalize-spec/run-tlc.sh spec/BarberShopBug.tla` | 緑（exit 12、`NoSleepingWithWaiters`） |
| committed translation | `git diff --exit-code -- spec/` | 緑（exit 0） |
| build and tests | `./gradlew clean build` | 緑: 15 テスト、失敗 0（`BarberShopRulesTest` 11、`ShopRulesPropertyTest` 4）。並行テストの不安定さを見るため `./gradlew test --rerun` をさらに 3 回、すべて緑 |

## 5. 行った赤チェック

### モデル（formalize-spec 手順 6.2）: 1 か所を壊して安全モデルを検査し、元に戻した

| 対象 | 壊した箇所 | TLC の結果 |
|---|---|---|
| `QueueBounded` | `HasRoom` を `TRUE` に | exit 12、`QueueBounded` 違反 |
| `NoSleepingWithWaiters` | `Enter` の `barber := "awake"` を `skip` に | exit 12、`NoSleepingWithWaiters` 違反 |
| `FifoOrder` | `NextCustomer(q) == q[Len(q)]` に | exit 12、`FifoOrder` 違反 |
| `AtMostOneInChair` | `Check` で客を呼んだ後 `Cut` を飛ばして `Check` に戻す | exit 12、`AtMostOneInChair` 違反 |
| `WaitingMatchesQueue` | `Enter` の `cstate[self] := "waiting"` を `skip` に | exit 12、`WaitingMatchesQueue` 違反 |
| `ChairMatches` | `Cut` の `chair := NoOne` を `skip` に | exit 12、`ChairMatches` 違反 |
| `SeatedAreServed` | `fair process Barber` を `process Barber` に（公平性を外す） | exit 13、`SeatedAreServed` 違反 |

### 実装（implement-from-spec 手順 4）: 1 か所を壊して `./gradlew test` を実行し、元に戻した

| 対象 | 壊した箇所 | 失敗したテスト（15 件中） |
|---|---|---|
| R1a/R1b 空き確認 | `hasRoom` を `waiting <= chairs` に | 7 件: `rule1a_customerLeavesWhenWaitingRoomIsFull`, `rule1b_waitingCustomersNeverExceedChairs`, `hasRoomMatchesModelOnAllSmallInputs`, `memoExample` ほか |
| R2a 起こす | `enter()` の `barberAsleep = false; barberWake.signal();` を削除 | 11 件: `rule2a_seatedCustomerWakesSleepingBarber` ほか |
| R2b 起こし忘れ（バグモデルの競合） | `callNextOrSleep()` でフックの前後に `lock.unlock()` / `lock.lock()` を入れ、「空の確認」と「寝る」を 2 回の保持に分ける | 3 件: `rule2b_noForgottenWakeUpWhenCustomerArrivesAsBarberDecidesToSleep`（競合した客が永遠に待つ）, `rule5_...`, `rule3b_...` |
| R3a 先着順 | `nextCustomer` を `getLast()` に | 8 件: `rule3a_firstSeatedCustomerIsCalledFirst`, `shouldSleepAndNextCustomerMatchModelOnAllSmallQueues`, `randomRunsKeepEveryRule`, `memoExample` ほか |
| R3b 1 人ずつ | `runBarber` で散髪を別スレッドに出し、終わりを待たずに次を呼ぶ | 8 件: `rule3b_atMostOneCustomerInTheChair` ほか |
| R4 寝る | `barberAsleep = true;` を削除 | 1 件: `rule4_barberSleepsWhenNobodyWaits` |
| R5 必ず終わる | `finishHaircut()` の `haircutDone.signalAll()` を削除 | 10 件: `rule5_everySeatedCustomerIsEventuallyServed` ほか |
| R6 `Chairs` ≥ 1 | コンストラクタの検証を削除 | 1 件: `rule6_chairsMustBeAtLeastOne` |

食い違い（コードとモデルのどちらを直したか）: なし。ゲートが赤のまま残ったことはない。

## 6. 検査されていないゲート（バインディングで `none`）

以下はこのプロジェクトにないため **検査されていない（not covered）**:

- **trace validation**（step probe なし）: ラベルと原子単位の対応は事後に機械的に確かめられていない。代わりに、各原子単位の終わりで不変条件を `assert` し、バグモデルの反例の割り込みを決定的に再現するテスト（`rule2b_...`）を置いた。
- **translator current / regenerate translator output / conformance**（翻訳器なし）: 純粋演算子は小さな入力の全探索テストでのみ確認。
- **mutation**（変異テストなし）: 上の手作業の赤チェック 8 件のみ。
- **log verifier**（決定ログなし）: 本番ログを事後に確かめる手段はない。
- **reader-facing spec fresh**: なし。

その他の限界: TLC は `N` = 4、`Chairs` = 2 の範囲だけを網羅した。R7（散髪が有限時間で終わる）は環境の前提で、モデルにも実装にも検査はない。
