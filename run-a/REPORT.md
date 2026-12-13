# REPORT: 居眠り床屋（formalize-spec → implement-from-spec）

- メモ: `spec/README.md`（あいまいな点は「補足」節に追記）
- バインディング: `.agents/formal-binding.md`
- 自分で決めたことと理由: `spec/DECISIONS.md`
- モデル: `spec/Barbershop.tla` / `.cfg`（安全モデル）、`spec/BarbershopBug.tla` / `.cfg`（バグモデル）
- 実装: `src/main/java/barbershop/`（Java 25、フレームワークなし、Gradle）
- テスト: `src/test/java/barbershop/`（JUnit 5）

## 1. ルール台帳（formalize-spec Step 2）

| # | ルール（メモ） | 置き場所 | 名前 |
|---|---|---|---|
| 1a | 待合に空きがあれば座る、なければ散髪せずに帰る | ガード | `Arrive` 内の `HasRoom(queue, Chairs)` |
| 1b | 待っている客の数は常に `Chairs` 以下 | 不変条件 | `WaitingWithinCapacity` |
| 2a | 寝ている床屋は、座った客が起こす | ガード | `Arrive` 内の `MustWake(barber)` |
| 2b | 床屋が寝ている間に待っている客がいない（起こし忘れの禁止） | 不変条件 | `NoSleepWhileWaiting`（バグモデルでも検査） |
| 3a | 一番早く座った客を呼ぶ（先着順） | 不変条件（ゴースト変数 `seated` / `called`）＋純粋演算子 | `FirstComeFirstServed`、`NextCustomer` |
| 3b | 散髪中の客は同時に 1 人まで | 不変条件 | `AtMostOneCutting` |
| 4 | 待っている客がいなければ床屋は寝る | ガード＋時間的性質 | `Pick` 内の `ShouldSleep(queue)`、`IdleBarberSleeps` |
| 5 | 座った客はいつか必ず散髪を終えて帰る | 時間的性質（弱い公平性） | `SeatedEventuallyLeave` |
| – | 型 | 不変条件 | `TypeOK` |
| – | `Chairs >= 0`、客 ID は正、同じ客は 1 回だけ来店 | **モデル外**（入力の境界） | `BarberShop` のコンストラクタと `arrive` が `IllegalArgumentException` / `IllegalStateException` を投げる |
| – | 客が何人でも、待合が何脚でも成り立つこと | **モデル外**（規模。TLC は `Chairs = 2`、`NumCustomers = 4` だけを検査） | ランダムなプロパティテストで椅子 0〜3、客 1〜7 を確認 |

## 2. ラベルと原子単位、実装との対応（formalize-spec Hand-off / implement-from-spec Step 1）

原子単位はすべて `BarberShop` の 1 本の `ReentrantLock lock` の保持 1 回。`Condition.await` で保持が切れる。

| ラベル | 原子単位（実装） |
|---|---|
| `Arrive` | `BarberShop.arrive(int)`：メソッド本体全体を 1 回のロック保持で実行 |
| `Leave` | `BarberShop.awaitHaircut(int)`：`haircutDone.await()` から戻って自分が `DONE` だと分かった保持（または最初から `DONE` だったときの `lock()` 後の保持） |
| `Pick` | `BarberShop.pickNext()`：床屋が起きている状態で始まる保持（`lock()` 後、または `barberWake.await()` から戻った後）。客を呼んで `return` するか、寝て次の `barberWake.await()` に入るところで終わる |
| `Finish` | `BarberShop.finishHaircut()`：メソッド本体全体 |
| （散髪そのもの） | `Barber.run()` の `Hooks.haircut(c)`。ロックの外で、`Pick` と `Finish` の間に実行される |
| `Sleep`（バグモデルのみ） | 実装には存在しない。確認と就寝を別の保持に分けた場合に相当（赤チェック J7 で再現） |

| 純粋演算子 | 実装 |
|---|---|
| `HasRoom(q, n)` | `BarberRules.hasRoom(int waiting, int chairs)`（`waiting = Len(q)`） |
| `MustWake(b)` | `BarberRules.mustWake(BarberState)` |
| `ShouldSleep(q)` | `BarberRules.shouldSleep(Collection<?>)` |
| `NextCustomer(q)` | `BarberRules.nextCustomer(SequencedCollection<T>)` |
| `RestAfterCall(q)` | `pickNext()` 内の `queue.removeFirst()` |
| `IsPrefix(s, t)` | `BarberRules.isPrefix(List<?>, List<?>)` |

| 定数・変数 | 実装 |
|---|---|
| `Chairs` | コンストラクタ引数 `BarberShop(int chairs, …)` |
| `NumCustomers` | 呼び出し側が使う客 ID `1..n` の個数（保持しない） |
| `NoOne` | `BarberShop.NO_ONE = 0` |
| `queue` / `barber` / `chair` / `cust` | `ArrayDeque<Integer> queue` / `BarberState barber` / `int chair` / `Map<Integer, CustomerState> cust` |
| `seated` / `called`（ゴースト） | `List<Integer> seated` / `called`（各単位の最後に `FirstComeFirstServed` を `assert` するために持つ） |

各原子単位は、ロックを持ったまま最後に `assert invariantsHold()` で安全モデルの不変条件 4 つ（`WaitingWithinCapacity`、`NoSleepWhileWaiting`、`FirstComeFirstServed`、`AtMostOneCutting`）を確かめる。テストではアサーションを有効にしている（`enableAssertions = true`）。

翻訳器のルール表の外にある演算子: なし（このプロジェクトには翻訳器がない）。

## 3. TLC の数字（formalize-spec Step 6）

| ゲート | コマンド | 結果 |
|---|---|---|
| モデル検査（安全） | `.agents/skills/formalize-spec/run-tlc.sh spec/Barbershop.tla` | exit 0。違反なし。生成状態 8,405、異なる状態 3,481、深さ 18（`Chairs = 2`、`NumCustomers = 4`。時間的性質 2 つも検査済み） |
| モデル検査（バグ） | `.agents/skills/formalize-spec/run-tlc.sh spec/BarbershopBug.tla` | exit 12。`NoSleepWhileWaiting` 違反。反例の長さは 7 状態（`Arrive(1)` → `Pick` → `Finish` → `Pick`（誰もいないと確認） → `Arrive(2)`（床屋はまだ起きているので起こさない） → `Sleep`）。並列 BFS のため、打ち切り時点の状態数は実行ごとに少し変わる（最終実行: 生成 431、異なる状態 302、深さ 8） |
| 翻訳がコミット済み | `git diff --exit-code -- spec/` | exit 0 |

## 4. ゲートの結果と件数（implement-from-spec Step 5）

最後に、全ゲートを編集をはさまずに 1 回で実行した結果:

| ゲート | 結果 |
|---|---|
| モデル検査（安全） | 緑（exit 0、上の数字のとおり） |
| モデル検査（バグ） | 期待どおり赤（exit 12、`NoSleepWhileWaiting`） |
| 翻訳がコミット済み | 緑（exit 0） |
| ビルドとテスト `./gradlew clean build` | 緑。16 テスト、失敗 0、エラー 0、スキップ 0（`BarberRulesTest` 5、`BarberShopRulesTest` 9、`LostWakeupTest` 1、`BarberShopPropertyTest` 1。このプロパティテストは 1 件で 300 回のランダムな並行実行を行う）。`-Xlint:all -Werror` |

テストの内訳:

- ルールごとの単体テスト（ルール名つき）: `rule1_…`×2、`rule2_…`×2、`rule3_…`×2、`rule4_…`、`rule5_…`、メモの例 `memoExample_chairs2`
- 純粋演算子のプロパティテスト（小さい入力を全件）: `BarberRulesTest` 5 件
- 並行プロパティテスト: `BarberShopPropertyTest`（椅子 0〜3、客 1〜7、到着と散髪の時間をランダムにした 300 回の実行）
- バグモデルの反例どおりのインターリーブを強制する決定的テスト: `LostWakeupTest`（継ぎ目 `BarberShop.Hooks.beforeSleep()` が `Pick` の保持の中で遅れてきた客のスレッドを起動し、そのスレッドがロック待ちで止まる（または壊れたコードでは座り終える）まで待つ）

## 5. 行った赤チェック

### TLC（formalize-spec Step 6.2）: 1 か所だけ壊し、安全モデルを検査し、`git checkout` で戻した

| 対象 | 壊した 1 か所 | TLC の報告 |
|---|---|---|
| `WaitingWithinCapacity` | `HasRoom(q, n) == TRUE` | `Invariant WaitingWithinCapacity is violated`（exit 12） |
| `NoSleepWhileWaiting` | `MustWake(b) == FALSE` | `Invariant NoSleepWhileWaiting is violated`（exit 12） |
| `FirstComeFirstServed` | `NextCustomer(q) == q[Len(q)]` | `Invariant FirstComeFirstServed is violated`（exit 12） |
| `AtMostOneCutting` | `Finish` で `cust[chair] := "done"` を外す（不変条件を回復させる手順） | `Invariant AtMostOneCutting is violated`（exit 12） |
| `SeatedEventuallyLeave` | 客プロセスの `fair` を外す | `Temporal property SeatedEventuallyLeave was violated`（exit 13） |
| `IdleBarberSleeps` | `Pick` で `barber := "asleep"` を `skip` に変える | `Temporal property IdleBarberSleeps was violated`（exit 13） |

### Java（implement-from-spec Step 4）: 1 か所だけ壊し、`./gradlew test` を実行し、`git checkout` で戻した

| # | 壊した 1 か所 | 赤になったテスト |
|---|---|---|
| J1 | `hasRoom`: `waiting < chairs` → `waiting <= chairs` | 6 件: `hasRoom_matchesModel_…`、`rule1_customerSitsWhenThereIsRoom_…`、`rule1_noWaitingChairsMeansEveryoneLeaves`、`rule5_…`、`memoExample_chairs2`、`allRulesHoldForRandomVisits` |
| J2 | `arrive` で `barber = AWAKE` を外す（起こし忘れ） | 10 件（`rule2_seatedCustomerWakesSleepingBarber`、`rule2_wokenBarberServesTheCustomer`、`LostWakeupTest` などを含む） |
| J3 | `nextCustomer`: `getFirst()` → `getLast()` | 6 件: `nextCustomer_isTheOneWhoSatFirst`、`rule3_barberCallsTheCustomerWhoSatFirst`、`rule3_atMostOneCustomerIsHavingAHaircut`、`rule5_…`、`memoExample_chairs2`、`allRulesHoldForRandomVisits` |
| J4 | `finishHaircut` で `cust.put(chair, DONE)` を外す | 8 件（`rule3_atMostOneCustomerIsHavingAHaircut` を含む） |
| J5 | `pickNext` で `barber = ASLEEP` を外す（床屋が寝ない） | 6 件（`rule4_barberSleepsWhenNobodyWaits` を含む。床屋が空回りしてロックを離さないので、各テストは 60 秒のタイムアウトで赤になる） |
| J6 | `finishHaircut` で `haircutDone.signalAll()` を外す | 6 件（`rule5_everySeatedCustomerEventuallyLeaves` を含む） |
| J7 | `Pick` の保持を分ける: `hooks.beforeSleep()` の前後で `lock.unlock()` / `lock.lock()`（バグモデルと同じ形） | `LostWakeupTest.rule2_customerArrivingWhileBarberFallsAsleep_isNotLost`（1 回目の実行では他にもう 1 件が赤。2 回目はこのテストだけ。この決定的テストだけが、どの実行でも確実にこの競合を捕まえる） |

どの赤チェックでも、ルールを守っているテストのうち少なくとも 1 件が赤になった。戻したあとは緑。

## 6. 意見の違いの解決

コードとモデルの不一致は見つからなかった（解決したものはなし）。

## 7. 検査されていないゲート（バインディングで `none`）

以下は **not covered**（検査されていない）:

- **trace validation**: なし。ラベルと原子単位の対応は、実行後には検査されていない。代わりに、各単位の最後での `assert invariantsHold()`、およびバグモデルの反例を再現する決定的テスト（`LostWakeupTest`）で補っている。
- **translator current / regenerate translator output / conformance table**: なし。純粋演算子はモデルの定義と照らすプロパティテスト（`BarberRulesTest`、小さい入力を全件）だけで検査している。TLC が出す表とは照合していない。
- **step probe**: なし。
- **decision log / log verifier**: なし。本番のログを後から検査する仕組みはない。
- **mutation**: なし。代わりに手作業で行った赤チェック（上の J1〜J7）だけがある。
- **reader-facing spec fresh**: なし。

その他の限界:

- TLC が検査したのは `Chairs = 2`、`NumCustomers = 4`、客は 1 人 1 回来店する場合だけ。
- ルール 5 は弱い公平性（スレッドがいつまでも止まったままにならないこと）を前提にしている。Java のテストでは 5 秒のタイムアウトで確かめているだけで、証明ではない。
