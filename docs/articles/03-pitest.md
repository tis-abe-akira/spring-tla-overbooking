# PITest: 「テストが通る」ではなく「テストがバグを見つけられる」を測る

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 3 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

テストが全部通っていても、そのテストが役に立つとは限りません。何も確かめていないテストでも通ります。行カバレッジ（テストが通った行の割合）も、通っただけで確かめていない行を数えます。

[PITest](https://pitest.org/) は、変異テスト（mutation testing）の道具です。やることは単純です。

1. プログラムのバイトコードに、わざと小さなバグ（**変異**）を 1 つ入れる。例: `<` を `<=` に変える、`return x` を `return 0` にする。
2. テストを実行する。
3. テストが**落ちれば「殺した（killed）」**、**全部通れば「生き残った（survived）」**。

生き残った変異は、「そこにバグが入っても、今のテストは気づかない」という穴の場所を教えてくれます。殺せた割合が高いほど、テストがバグを見つける力を持っています。

## Hello World

料金を返す小さなクラスです。13 歳未満は 500 円、65 歳以上は 700 円、それ以外は 1000 円とします。

```java
public final class Pricing {
    private Pricing() {}

    public static int fee(int age) {
        if (age < 13) return 500;
        if (age >= 65) return 700;
        return 1000;
    }
}
```

テストは、年齢 5、30、70 の 3 つだけ書きます。全部通ります。

```java
@Test void childPaysChildFee()   { assertEquals(500,  Pricing.fee(5));  }
@Test void adultPaysAdultFee()   { assertEquals(1000, Pricing.fee(30)); }
@Test void seniorPaysSeniorFee() { assertEquals(700,  Pricing.fee(70)); }
```

Gradle にプラグインを足します。

```kotlin
plugins {
    id("info.solidsoft.pitest") version "1.19.0"
}

pitest {
    pitestVersion.set("1.30.2")
    junit5PluginVersion.set("1.2.3")
    addJUnitPlatformLauncher.set(false)
    targetClasses.set(setOf("hello.domain.*"))
    targetTests.set(setOf("hello.PricingTest"))
}
```

`./gradlew pitest` の結果です。

```text
>> Generated 7 mutations Killed 5 (71%)
>> Line Coverage (for mutated classes only): 3/4 (75%)
```

生き残ったのは、次の 2 つです（レポートの `mutations.xml` から取り出しました）。

```text
SURVIVED line 7 changed conditional boundary    ← if (age < 13)  を  age <= 13 に変えても、テストは気づかない
SURVIVED line 8 changed conditional boundary    ← if (age >= 65) を  age > 65  に変えても、テストは気づかない
```

3 つのテストは、境界の外側（5、30、70）しか見ていませんでした。境界のテストを足します。

```java
@Test void childFeeEndsAt12AndAdultFeeStartsAt13() {
    assertEquals(500, Pricing.fee(12));
    assertEquals(1000, Pricing.fee(13));
}

@Test void adultFeeEndsAt64AndSeniorFeeStartsAt65() {
    assertEquals(1000, Pricing.fee(64));
    assertEquals(700, Pricing.fee(65));
}
```

```text
>> Generated 7 mutations Killed 7 (100%)
```

7 つとも殺せました。なお、行カバレッジが 3/4 のままなのは、`private Pricing() {}` の 1 行が一度も実行されないためです。カバレッジの数字と、バグを見つける力は別のものだと分かります。

## このリポジトリでの活用例

### 防いでいる問題: 「テストはあるのに、境界のバグを見逃す」こと

予約の判定は `<` と `<=` の違いが結果を変える処理ばかりです（定員ちょうどのときに通すか、追い越し上限ちょうどのときに止めるか）。ここを、PITest が機械的に突いてきます。設定は [backend-guarded/build.gradle.kts](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/build.gradle.kts) にあります。

- **対象**: ドメイン（`domain.*`）、例外、ログのカタログ、`RequestTraceFilter`、待機キュー（`PriorityAdmissionQueue*`）。
- **対象のテスト**: `*UnitTest`（実行を速く保つため、jqwik の性質テストと実 DB の並行テストは含めていません）。
- **合格の閾値**: 変異の殺傷率 85%（`mutationThreshold`）。下回るとビルドが失敗します。
- **CI**: [ci.yml](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.github/workflows/ci.yml) の `mutation` ジョブが、`./gradlew :backend-guarded:pitest` を毎回実行します。手元では `mise run mutation:guarded` です。

実測は、**162 件中 159 件を殺しました（98%）**。行カバレッジは 240/248（97%）です。生き残った 3 件は、待機中の割り込み処理にある `signalAll` の 1 件と、変えても結果が同じになる「等価変異」2 件でした。

実機で見つけた注意点もあります。Java 25 と Spring Boot 4.1.2（JUnit 6）の組み合わせでは、PITest のプラグインが古い `junit-platform-launcher` を引き込みます。`addJUnitPlatformLauncher.set(false)` を指定して解消しました。上の Hello World の設定にも入れてあります。

### AI エージェントとの相性

生き残った変異は「どの行の、どんな変更に、テストが気づかないか」を指します。AI エージェントに「この変異を殺すテストを足して」と頼めるので、修正の指示が曖昧になりません。

## 今後の課題

- **対象が一部に限られる**: DB を使うクラス（`ReservationCommitter`、`EventReservationService` など）と、jqwik や実 DB の並行テストは対象外です。ここで変異が殺せているかは測れていません。
- **並行コードの変異はタイムアウトが混じる**: ロックや待機の変異は、テストが止まって終わらなくなります。`timeoutConstInMillis` を 1000 に絞って区切っていますが、タイムアウトを「殺した」と数えてよいかは、変異ごとに見直す必要があります。
- **等価変異は人が判断する**: 生き残った変異が「バグではない（結果が変わらない）」ものかは、機械では決まりません。今回の 2 件も人が見て判断しました。
- **閾値 85% の根拠は薄い**: 今の 98% に対して余裕がある設定です。変更が増えたら、閾値を引き上げるかどうかを決める必要があります。

## 参考

- [PITest 公式](https://pitest.org/)
- [gradle-pitest-plugin](https://github.com/szpak/gradle-pitest-plugin)
