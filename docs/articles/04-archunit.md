# ArchUnit: 「設計のルール」をテストにして、あとから構造が崩れるのを止める

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 4 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

「Controller から Repository を直接呼ばない」「`@Transactional` は Service 層だけに付ける」のような設計のルールは、たいてい README やレビューの口頭の約束です。人が気をつけるあいだは守られますが、AI エージェントが大量にコードを足すようになると、ルールは静かに破られます。

[ArchUnit](https://www.archunit.org/) は、こうした**アーキテクチャのルールを、JUnit のテストとして書ける**ライブラリです。コンパイル済みのクラス（バイトコード）を読み込み、「パッケージ A のクラスは、パッケージ B のクラスに依存してはいけない」のような規則を、依存関係から検査します。ルールが破られるとテストが落ちるので、ビルドで止まります。

押さえておく言葉は 3 つです。

- **`@AnalyzeClasses`**: どのパッケージのクラスを検査するか。
- **`@ArchTest` と `ArchRule`**: 検査する規則。`noClasses().that()...should()...` のように、文章に近い形で書けます。
- **`.because(...)`**: 規則に添える理由。破られたときのメッセージに出るので、直し方まで書いておけます。

## Hello World

`domain` パッケージ（純粋な計算）は、`service` パッケージを知ってはいけない、というルールを書きます。

```kotlin
dependencies {
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
}
```

```java
@AnalyzeClasses(packages = "hello", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainMustNotDependOnService = noClasses()
            .that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAPackage("..service..")
            .because("The domain is pure: it must not know about the service layer. "
                    + "Fix: pass what you need in as an argument instead of calling hello.service.");
}
```

わざとルールを破るクラスを足してみます。

```java
package hello.domain;

import hello.service.PriceService;

public final class Report {
    public String line(int age) {
        return "fee=" + new PriceService().quote(age);
    }
}
```

`./gradlew test` は失敗し、次のメッセージを出しました（実測）。

```text
java.lang.AssertionError: Architecture Violation [Priority: MEDIUM] - Rule 'no classes that reside in a package '..domain..'
should depend on classes that reside in a package '..service..', because The domain is pure: it must not know about
the service layer. Fix: pass what you need in as an argument instead of calling hello.service.' was violated (2 times):
Method <hello.domain.Report.line(int)> calls constructor <hello.service.PriceService.<init>()> in (Report.java:7)
Method <hello.domain.Report.line(int)> calls method <hello.service.PriceService.quote(int)> in (Report.java:7)
```

破っているクラス名、メソッド名、行番号、ルールの理由と直し方がそろっています。`Report.java` を消すとテストは通りました。

## このリポジトリでの活用例

### 防いでいる問題: 例外・エラー定義・トランザクションの散らばり

[ArchitectureTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/ArchitectureTest.java) に 5 つのルールがあります。

| ルール | 防いでいること |
| --- | --- |
| `noFieldInjection` | `@Autowired` のフィールド注入を禁止し、コンストラクタ注入を求める |
| `controllersShouldNotAccessRepositoriesOrJdbcDirectly` | Controller が Repository や `JdbcClient` を直接呼んで、トランザクション境界を迂回する |
| `transactionalOnlyInServiceLayer` | `@Transactional` が `..service..` の外に付く |
| `noGenericExceptionsThrown` | `RuntimeException` や `IllegalStateException` を直接投げて、RFC 9457 のエラー応答の仕組みを迂回する |
| `errorMetadataCentralizedInErrorCatalog` | HTTP ステータスやエラーの `type` URI を、個々の例外や Controller に直書きする |

特に `transactionalOnlyInServiceLayer` は、トランザクション境界を `..service..` に集めます。本リポジトリは、待機キュー（[PriorityAdmissionQueue.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/PriorityAdmissionQueue.java)）を非トランザクションにし、DB を更新する単発の CAS（[ReservationCommitter.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/ReservationCommitter.java)）だけに `@Transactional` を付けています。ロック待ちのあいだ DB コネクションを握り続ける、という実務上のバグを避ける設計です。ただし「キューを非トランザクションに保つ」こと自体は、このルールでは検査していません（課題に書きました）。

### `.because()` が AI への修正指示になる

本リポジトリのルールは、`.because()` に**具体的な直し方**を書いています。たとえば `noGenericExceptionsThrown` には、「`DomainException` の具体的なサブクラス（`EventNotFoundException` など）を投げる。そうすれば `GlobalExceptionHandler` が `ProblemDetail` に変換する」と、クラス名まで書いてあります。

AI エージェントがルールを破ってテストが落ちると、メッセージに直し方がそのまま出ます。「構造を直して」という曖昧な指摘ではなく、直す先のクラス名が分かる指示になります。

## 今後の課題

- **静的な構造しか調べない**: ArchUnit が見るのは「どのクラスがどのクラスに依存しているか」です。実行時の挙動（ロックの順序や、並行処理の正しさ）は調べられません。それは TLA+ と実行記録の再生の担当です。
- **守りたい構造のうち、書けていないものがある**: 上のとおり、「待機キューのクラスに `@Transactional` を付けない」は、今のルールでは検査されません。`..service..` の中なので許されてしまいます。ルールを足す余地です。
- **ルールが長くなる**: `CompositeArchRule` でルールを重ねると、1 つのルールが長くなります。`.because()` の文章も長く、保守が必要です。
- **例外の抜け道**: `allowEmptyShould(true)` を使っている箇所があります（対象のクラスが 1 つもなくても通る設定）。ルールが空振りしていても気づけません。
- **ルールの追加を決める人が要る**: 何を規則にするかは、人が決めます。AI が増やしたコードで新しい崩れ方が見つかったら、規則を足す運用が必要です。

## 参考

- [ArchUnit 公式](https://www.archunit.org/)
- [ArchUnit のユーザーガイド](https://www.archunit.org/userguide/html/000_Index.html)
