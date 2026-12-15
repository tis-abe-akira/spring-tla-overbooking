# Spotless: コードの書き方の揺れを、ビルドで止める

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 5 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

インデントやカッコの位置、使っていない `import` が人や AI エージェントごとにばらつくと、レビューの差分が「中身の変更」と「整形だけの変更」で埋まります。本当に見るべき変更が埋もれます。

[Spotless](https://github.com/diffplug/spotless) は、コードの整形を**ビルドの一部として検査し、自動で直せる**ようにする Gradle（と Maven）のプラグインです。

- `spotlessCheck`: 整形のルールに合っていなければビルドを失敗させる（`./gradlew check` に含まれる）。
- `spotlessApply`: ルールに合わせて、ファイルを書き換えて直す。

整形のルールは、フォーマッタ（例: google-java-format、palantir-java-format）を選んで指定します。人が好みで議論する部分を、道具に任せます。

## Hello World

```kotlin
plugins {
    java
    id("com.diffplug.spotless") version "8.12.0"
}

spotless {
    java {
        palantirJavaFormat()
        removeUnusedImports()
        forbidWildcardImports()
    }
}
```

わざと崩して書いたクラスです。使っていない `import` もあります。

```java
package hello.domain;
import java.util.List;
public final class Pricing {
  private Pricing(){}
  public static int fee(int age){
    if(age<13) return 500;
    if(age>=65) return 700;
    return 1000;
  }
}
```

`./gradlew spotlessCheck` は失敗し、直すべき差分をそのまま出しました（実測）。

```text
The following files had format violations:
    src/main/java/hello/domain/Pricing.java
        @@ -1,10 +1,11 @@
         package·hello.domain;
        -import·java.util.List;
        +
         public·final·class·Pricing·{
        -··private·Pricing(){}
        -··public·static·int·fee(int·age){
        -····if(age<13)·return·500;
        +····private·Pricing()·{}
        ...
Run './gradlew spotlessApply' to fix all violations.
```

`./gradlew spotlessApply` を実行すると、ファイルが整形され、`import java.util.List;`（未使用）も消え、`spotlessCheck` が通ります。

## このリポジトリでの活用例

### 防いでいる問題: AI が書いたコードの「整形だけの差分」と、取り込みの揺れ

設定は [backend-guarded/build.gradle.kts](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/build.gradle.kts) にあります。

```kotlin
spotless {
    java {
        targetExclude("src/main/java/**/generated/**")
        palantirJavaFormat()
        removeUnusedImports()
        forbidWildcardImports()
    }
}
```

- **`palantirJavaFormat()`**: 整形の基準を 1 つに決めます。
- **`removeUnusedImports()` と `forbidWildcardImports()`**: 使っていない import と、`import x.*;` を許しません。何に依存しているかが import から読み取れます。
- **`targetExclude(... generated ...)`**: [`tools/tla2java`](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/README.md) が TLA+ から生成する Java は、整形の対象から外しています。生成物が古くなっていないかは、別の検査（[解説記事 6](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md)）が見ます。

CI は `./gradlew check` で `spotlessCheck` も走らせます（[ci.yml](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.github/workflows/ci.yml) の `backend` ジョブ）。AI エージェントが整形の揺れたコードを出しても、`spotlessApply` で直せば終わります。整形のレビューコメントを人が書く必要はありません。

## 今後の課題

- **Java だけが対象**: フロントエンド（TypeScript）は Spotless の対象外で、`tsc --noEmit` の型検査と単体テストで見ています。整形の統一は別の道具で行う必要があります。
- **整形は意味を見ない**: Spotless が保証するのは見た目だけです。正しさや設計の崩れは、TLA+、テスト、ArchUnit（[解説記事 4](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/04-archunit.md)）が担当します。
- **フォーマッタのバージョン固定**: `palantirJavaFormat()` の版を明示していません。版が上がって整形の結果が変わると、全ファイルに差分が出ます。版を固定するかどうかは、決めていません。

## 参考

- [Spotless（GitHub）](https://github.com/diffplug/spotless)
