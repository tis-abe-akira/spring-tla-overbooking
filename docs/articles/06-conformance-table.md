# TLC の答えの表で、Java の判断ロジックを照合する（tla2java）

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 6 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) の層 7 にあたります。

## どういうものか

TLA+ のモデル（[解説記事 1](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md)）で確かめても、Java の実装がモデルと同じ判断をしているとは限りません。モデルの `NextEligibleIndex`（次に誰を入れるか）と、Java の同名のメソッドは、人が読んで合わせただけです。

そこで、**判断だけを行う部分（純粋な演算子）**に絞って、次の仕組みで機械的に照合します。

1. TLC に、小さな入力すべてについて演算子を評価させ、**答えの表**を出力させる。
2. Java のメソッドを、同じ入力で呼び、表の答えと一致するかを JUnit で確かめる。

「純粋な演算子」とは、引数だけを見て値を返し、状態を書き換えない演算子のことです。入力と答えだけで検査できるので、表にできます。

さらに本リポジトリでは、その Java 自体を TLA+ から**ルールで自動生成する試作（`tools/tla2java`）**も作りました。ただし、照合だけなら生成器は要りません。まず照合の部分から見ます。

## Hello World

料金を返す演算子を TLA+ で書きます。13 歳未満は 500、65 歳以上は 700、それ以外は 1000 です。

```text
---- MODULE Fee ----
EXTENDS Naturals, TLC
VARIABLE dummy

Fee(age) == IF age < 13 THEN 500 ELSE IF age >= 65 THEN 700 ELSE 1000

\* 小さい入力すべてについて、TLC の答えを 1 行ずつ出力する
ASSUME \A age \in 0..120 : PrintT(<<age, Fee(age)>>)

Init == dummy = 0
Next == UNCHANGED dummy
====
```

`Fee.cfg` は `INIT Init` と `NEXT Next` の 2 行です。TLC を動かし、`<<` で始まる行を集めると、121 行の表ができます。

```bash
java -cp tla2tools.jar tlc2.TLC -deadlock -config Fee.cfg Fee | grep '^<<' > fee-table.txt
```

```text
<<0, 500>>
<<12, 500>>
<<13, 1000>>
<<65, 700>>
<<120, 700>>
```

Java 側は、表を 1 行ずつ読み、自分の `fee` と比べるだけです。

```java
static int fee(int age) {
    if (age < 13) return 500;
    if (age >= 65) return 700;
    return 1000;
}

// fee-table.txt の各行 <<age, expected>> について fee(age) == expected を確かめる
```

結果は `121 cases, 0 mismatches` です。次に、Java の境界を 1 つだけ間違えます（`age >= 65` を `age > 65` に）。

```text
MISMATCH age=65 java=1000 tla=700
121 cases, 1 mismatches
```

境界の食い違いが、入力 65 の 1 行で見つかりました。人が選んだテストの入力には頼らず、「小さい範囲の全入力」で照合するのが特徴です。

## このリポジトリでの活用例

### 防いでいる問題: モデルと Java で「誰を先に入れるか」の判断がずれること

優先待機キューの判断 `NextEligibleIndex` を対象にしています。待っている人の並び、ランク（`PREMIUM` か `STANDARD`）、追い越された回数から、次に取り出す位置を返す演算子です。

- **表を出す**: [NextEligibleIndexTable.tla](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/conformance/NextEligibleIndexTable.tla) が `OverbookingSafe` を `INSTANCE` して、列の長さ、ランク、追い越し回数を全通り振り、TLC に答えを出させます。全部で **6,574 通り**です。[table.sh](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/conformance/table.sh) が表を `NextEligibleIndex.tlc.txt` に書き出します。
- **照合する**: [TlaConformanceUnitTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/TlaConformanceUnitTest.java) が、手書きの [PriorityScheduler.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/PriorityScheduler.java) と、自動生成した [GeneratedPriorityScheduler.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/domain/generated/GeneratedPriorityScheduler.java) の両方を、6,574 通りの表と突き合わせます。本番で動くのは手書きのほうで、生成コードは答え合わせ役です。

### ルールによる Java 生成（tla2java）

[tools/tla2java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/README.md) は、TLA+ の構文木をノードごとの固定ルールで Java の式に変換します（`q[i]` は `q.get(i - 1)`、`Len(q)` は `q.size()`、`\A` と `\E` は `allMatch` と `anyMatch`、など）。**ルールの無い構文に出会うと、推測せずにエラーで止まります**。推測で埋めた翻訳は、間違っていても気づけないからです。型や定数の写し先は [priority-scheduler.properties](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/priority-scheduler.properties) に書きます。

コマンドは 3 つです。

```bash
mise run tla2java:gen     # Java を生成する
mise run tla2java:table   # TLC の期待値の表を作り直す
mise run tla2java:check   # 生成物か表が古ければ失敗する（CI の spec ジョブで実行）
```

変換ルールをわざと 5 通り壊したところ、5 通りともこの照合で検出されました。

## 今後の課題

- **純粋な演算子しか対象にならない**: 状態を書き換えるステップ（ロックの中の処理、SQL）は表にできません。ステップの突き合わせは、実行記録の再生（[解説記事 7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）が担当します。
- **ルールがまだ足りない**: 関数の構築（`[w \in S |-> e]`）や、束縛変数を複数持つ量化子にはルールが無く、`UpdateOvertaken` は変換すると `no rule for operator $FcnConstructor` で止まります。表による照合のほうは、手書きの Java に対して使えます。
- **入力を数え上げられる範囲だけ**: 6,574 通りに収まるのは、列の長さと追い越し回数の範囲を小さくしているからです。入力が増えると、表が大きくなりすぎます。
- **照合は小さい範囲の保証**: 範囲の外の入力は照合されません。jqwik（[解説記事 2](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/02-jqwik.md)）の性質テストと組み合わせて、大きい範囲の入力も調べています。
- **試作段階**: tla2java は、1 つのリポジトリの 1 つの演算子で確かめただけの試作です。他のモデルで使えるかは、まだ分かりません。
