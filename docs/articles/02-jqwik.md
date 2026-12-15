# jqwik: 「この入力で動いた」ではなく「どんな入力でも成り立つ」を検査する

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 2 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

普通の単体テストは、人が選んだ入力（例: 年齢 5、30、70）に対して、期待する答えを書きます。選んだ入力の外にバグがあっても気づけません。

[jqwik](https://jqwik.net/) は、Java のプロパティベーステスト（PBT）のライブラリです。入力ではなく**性質**を書きます。「どんな年齢でも料金は 3 種類のどれかになる」のような約束です。jqwik が入力を何百通りも自動で作り、性質が破れる入力を探します。

押さえておく言葉は 3 つです。

- **`@Property` と `@ForAll`**: 性質を書くメソッドと、自動生成する引数の印。
- **Arbitrary（生成器）**: 入力の作り方。範囲（`@IntRange`）、長さ（`@Size`）、偏り（`Arbitraries.frequency`）を指定できます。
- **縮小（shrinking）**: 性質が破れる入力が見つかると、jqwik はそれを「破れる最小の入力」まで小さくして報告します。バグの原因が読み取りやすくなります。

## Hello World

Gradle の依存を足します（JUnit Platform 上で動きます）。

```kotlin
dependencies {
    testImplementation("net.jqwik:jqwik:1.10.2")
}

tasks.test {
    useJUnitPlatform()
}
```

まず、わざと破れる性質を書きます。「絶対値は 0 以上」です。

```java
class AbsPropertyTest {

    @Property
    boolean absIsNeverNegative(@ForAll int x) {
        return Math.abs(x) >= 0;
    }
}
```

`./gradlew test` を実行すると、jqwik は 103 回目で破れる入力を見つけ、次のように報告しました。

```text
Property [AbsPropertyTest:absIsNeverNegative] failed with sample {0=-2147483648}

tries = 103                   | # of calls to property
generation = RANDOMIZED       | parameters are randomly generated
edge-cases#mode = MIXIN       | edge cases are mixed in
seed = -6701837843317112102   | random seed to reproduce generated values

Sample
------
  arg0: -2147483648
```

`-2147483648`（`int` の最小値）は、`Math.abs` でも正にならない有名な落とし穴です。人が手で選ぶ入力には、まず入りません。`seed` を指定すれば、同じ入力列を再現できます。

次に、通る性質を 2 つ書きます。範囲は `@IntRange` で絞ります。

```java
class PricingPropertyTest {

    @Property
    boolean feeIsAlwaysOneOfTheThreePrices(@ForAll @IntRange(min = 0, max = 150) int age) {
        int fee = Pricing.fee(age);
        return fee == 500 || fee == 700 || fee == 1000;
    }

    @Property
    boolean seniorsNeverPayMoreThanAdults(
            @ForAll @IntRange(min = 65, max = 150) int senior, @ForAll @IntRange(min = 13, max = 64) int adult) {
        return Pricing.fee(senior) <= Pricing.fee(adult);
    }
}
```

この 2 つは通りました。なお、jqwik は入力をランダムに作るので、`fee` の境界（12 歳と 13 歳、64 歳と 65 歳）にぴったり当たるとは限りません。境界は、[PITest の解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/03-pitest.md)の方法で補います。

## このリポジトリでの活用例

### 防いでいる問題: 「ありえない入力の並び」で枠が壊れること

予約の判定ロジックは、Spring に依存しない純粋なクラスに切り出してあります（[OverbookingPolicy.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/OverbookingPolicy.java)、[PriorityScheduler.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/PriorityScheduler.java)）。これを、TLA+ で確かめた不変条件を移した性質で検査します。[OverbookingPolicyPropertyTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/OverbookingPolicyPropertyTest.java) には性質が 2 つあります。

1. **`weightedTierAndDuplicateStreamsPreserveAllSafetyInvariants`**: 定員（1〜120）、予備枠（1〜30）、1〜200 件の申込の列を自動で作ります。申込ごとに、古い版番号（20%）、ランク（`PREMIUM` 5%、`STANDARD` 95%）、前後に空白のある同名（`"  Guest-5  "`）が混ざります。どんな列でも、毎回次が成り立つことを確かめます。
   - 予約数は `定員 + 予備枠` を超えない（`WithinAllowedLimit`）
   - 重複した申込者は 0 人（`NoDuplicateGuest`）
   - 予備枠に入った `STANDARD` は 0 人（`BufferReservedForPremium`）
2. **`prioritySchedulerEnforcesBoundedOvertakesAcrossArbitraryArrivals`**: 待機キューへの追加と取り出しを 1〜150 回、ランダムな順で行い、追い越された回数が上限 `K` を超えず、入れた人がすべて 1 回ずつ出てくることを確かめます（`BoundedOvertakes`）。

偏りは生成器で作っています。

```java
@Provide
Arbitrary<ApplicantTier> weightedTiers() {
    return Arbitraries.frequency(Tuple.of(5, ApplicantTier.PREMIUM), Tuple.of(95, ApplicantTier.STANDARD));
}
```

本番の比率（5:95）に合わせた入力で、「PREMIUM がほとんど来ない列」と「PREMIUM が偏って来る列」の両方を試せます。

### TLA+ との分担

TLA+ は「並行して動く手順」の約束を、小さな範囲で全探索します。jqwik は「1 つずつの判断」の約束を、大きな範囲（200 件、定員 120）でランダムに探索します。範囲の取り方が逆なので、どちらかがもう一方の代わりにはなりません。同じ名前の不変条件を、両方で検査しています。

## 今後の課題

- **並行処理は調べない**: jqwik の性質は 1 本のスレッドで順番に呼ぶ形です。割り込みの組み合わせは TLA+ と、実行記録の再生（[解説記事 7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）が担当しています。
- **生成器に前提が入り込む**: 「重複は 5 の倍数の ID だけ空白付き」のような偏りは、書いた人の想定です。想定の外は調べません。
- **PITest の対象に入っていない**: 変異テスト（[解説記事 3](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/03-pitest.md)）は、実行時間の都合で `*UnitTest` だけを対象にしており、この jqwik のテストは含めていません。性質のテストが変異を殺せているかは、まだ測っていません。
- **不変条件が仕様と一緒に動く**: 予約キャンセルを足したとき、`version = reservedCount` という不変条件が成り立たなくなりました（実験用ブランチ `exp/formal-cancel`、本編の 5 章）。性質も仕様と一緒に直す必要があります。

## 参考

- [jqwik 公式](https://jqwik.net/)
