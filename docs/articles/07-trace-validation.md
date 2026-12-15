# Trace validation: Java の実行記録を TLC に「再生」させて、モデルとの食い違いを見つける

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 7 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) の層 7 にあたります。

## どういうものか

TLA+ のモデル（[解説記事 1](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md)）は、実装の抽象です。モデルでは「1 ステップ」でやっていることを、実装では 2 回に分けていると、モデルは実装より安全なシステムを証明してしまいます。この食い違いは、TLC にも Java のテストにも見えません。

**Trace validation** は、この食い違いを見つける方法です。

1. 実装を実際に動かし、**各ステップで起きたこと**（どの処理が、どの状態になったか）を記録する。
2. その記録が、**モデルの動き（ビヘイビア）の 1 つとして説明できるか**を、TLC に調べさせる。モデルが 1 ステップずつ、記録のとおりに再生できれば合格です。

再生できない記録は、「実装がモデルにない動きをした」ことを示します。

## Hello World

モデルは、「カウンタが 0 から 1、2 と、1 ずつ増えるだけ」とします（2 で止まります）。

```text
---- MODULE Counter ----
EXTENDS Naturals
VARIABLE counter

Init == counter = 0
Next == counter < 2 /\ counter' = counter + 1
====
```

Java が各ステップのあとにカウンタの値を記録した、とします。この記録を TLC に再生させるモジュールを書きます。

```text
---- MODULE TraceCheck ----
EXTENDS Naturals, Sequences
VARIABLES counter, i

\* Java が記録した、各ステップ直後のカウンタ値
Observed == <<0, 1, 2>>

M == INSTANCE Counter

Init == M!Init /\ counter = Observed[1] /\ i = 1
Next == i < Len(Observed) /\ i' = i + 1 /\ M!Next /\ counter' = Observed[i + 1]
Spec == Init /\ [][Next]_<<counter, i>>

\* 最後まで再生できたら、この不変条件がわざと破れる
NotFullyMatched == i < Len(Observed)
====
```

`Next` は「モデルの `Next` で進むこと」と「進んだ先が記録の次の値と一致すること」の両方を求めます。最後まで進めたとき、不変条件 `NotFullyMatched` が破れます。**破れたら合格**、というところが少しややこしいので注意してください。

記録を変えて、3 回実行しました（設定は `SPECIFICATION Spec` と `INVARIANT NotFullyMatched`）。

| 記録（`Observed`） | TLC の結果 | 判定 |
| --- | --- | --- |
| `<<0, 1, 2>>` | 終了コード 12、`Invariant NotFullyMatched is violated`、深さ 3 | **合格**（最後まで再生できた） |
| `<<0, 2>>` | 終了コード 0、エラーなし、深さ 1 | 不合格（0 から 2 へ一度に進む動きは、モデルにない） |
| `<<0, 1, 1>>` | 終了コード 0、エラーなし、深さ 2 | 不合格（1 から 1 に変わらない動きは、モデルにない） |

不合格のときは、TLC がたどり着けた深さ（状態の数）が手がかりになります。`<<0, 2>>` は深さ 1（初期状態だけ）で止まったので、最初のステップが再生できなかったと分かります。本リポジトリの `validate.sh` は、この深さから「どの記録のステップで食い違ったか」を表示します。

実際の Java では、手で書く代わりに、各ステップで値を JSON の行として記録します（次の例は、イメージです）。

```java
probe.record("increment", Map.of("counterAfter", counter.incrementAndGet()));
```

## このリポジトリでの活用例

### 防いでいる問題: モデルより細かいステップで動く Java が、上限を破ること

仕組みは次のとおりです（[tools/tla2java/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/README.md)）。

1. **記録する**: Java の [StepProbe.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/service/StepProbe.java) が、`OverbookingSafe` のラベルと 1 対 1 に対応する箇所で記録を残します（`lane.enqueue`、`lane.admit`、`tx.read`、`tx.decide`、`lane.release`）。待機キューのステップは、ロックを持ったまま記録するので、記録の順が本物の順になります。本番では何も接続しません。
2. **取る**: [TraceRecordingTest.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/test/java/com/example/overbooking/guarded/TraceRecordingTest.java) が、小さなイベント（正式枠 2、予備枠 1、追い越し上限 1）に 8 件を同時に投げ、**30 回分の記録**を取ります。
3. **並べ直す**: [trace2tla.mjs](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/trace/trace2tla.mjs) が、記録を仕様で再生できる順に並べます。根拠に使うのは、待機キューのステップの記録順、ワーカーごとの実行順、DB のステップが読んだ・書いた `version` だけです。
4. **再生する**: [trace-mapping.properties](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/trace/trace-mapping.properties) の対応表で、記録を TLA+ のアクションと次の状態の制約に写し、TLC に再生させます。上の Hello World と同じ `NotFullyMatched` の方式です（[validate.sh](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/tools/tla2java/trace/validate.sh)）。

実行は `mise run trace:validate` で、CI の `backend` ジョブでも毎回動きます。

### 見つかった 4 つのずれ

このゲートを作る過程で、**モデルと Java の「どこまでを一度にやるか」のずれが 4 つ**見つかりました。

1. モデルでは「キューから出る」と「DB を読む」が 1 ステップでしたが、Java では別々でした。
2. CAS 競合のあと、Java は「コミット枠を返す」と「キューの先頭に戻る」を別々のロックで行っていました。**これは実バグでした。** その隙間に待機中の `PREMIUM` が入ると、追い越し回数に数えられないまま `STANDARD` を追い越せて、上限 `K` が破れます。モデルを Java に合わせて分けると TLC がすぐに反例を出し、Java は 2 つを 1 回のロックで行うように直しました。
3. 確定時の判定順（重複の確認と CAS の確認のどちらが先か）が逆でした。
4. モデルの `Read` はイベントの行と「その人が予約済みか」を一度に読みますが、Java は 2 回のクエリでした。**CI で約 7% の確率でしか起きず**（手元で 180 本中 12 本）、ゲートを入れてしばらくしてから見つかりました。1 本の SQL にまとめ、300 本の記録で 0 件になることを確かめています。

### ゲート自体が働くかの確認

- ずれ 2 が残った古い Java に戻すと、30 本すべてが不合格になりました。
- 対応表をわざと 9 通り間違えた検査では、5 通りを弾きました。3 通りは正しい対応表と同じ意味でした。残る 1 通りは、記録時の追い越し上限を 1 にすることで検出できるようにしました。

## 今後の課題

- **記録した範囲しか調べない**: 30 回の記録で見つかるずれは、起きる割合が高いものです。7% のずれが 1 回目の実行で見つかるとは限らず、スキル（[解説記事 10](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/10-agent-skills.md)）は `trace:validate` を **3 回続けて通す**ことを終わる条件にしています。
- **並べ直しは推論の一種**: 並行して起きたステップを 1 本に並べる処理には、制約から決める部分があります。並べ方が誤っていると、本当は正しい記録を不合格にします。
- **対応表は人と AI が書く**: 別のエージェントに答えを見せずに書かせたところ、手で書いたものと同じものが出ました。ただし、ツールを読めば答えがほぼ決まる問題でした。対応表の誤りは、上のように「わざと間違えた表を弾けるか」で確かめています。
- **記録の仕掛けが要る**: モデルのラベルごとに `StepProbe` を差し込む必要があります。ラベルを増やすたびに、記録の箇所と対応表も直します。
- **試作段階**: このリポジトリの 1 つのモデルでしか確かめていません。
