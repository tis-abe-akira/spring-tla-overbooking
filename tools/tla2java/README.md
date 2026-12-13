# tla2java

`spec/OverbookingSafe.tla` の純粋な演算子を、決まったルールで Java に変換する試作ツール。

## 流れ

1. `Tla2Java.java` が SANY（`tla2tools.jar` 同梱のパーサ）で TLA+ を意味木にし、ノードごとの固定ルールで Java の式に変換する。
2. 型や定数の写し先は対応表に書く。`priority-scheduler.properties` が `NextEligibleIndex`（`GeneratedPriorityScheduler`）、`overbooking-policy.properties` が満席判定の `HasRoom`（`GeneratedOverbookingPolicy`）を受け持つ。ここに無い構文や記号に出会ったら、変換器は推測せずにエラーで止まる。
3. `conformance/NextEligibleIndexTable.tla` と `conformance/HasRoomTable.tla` が `OverbookingSafe` を INSTANCE して、小さい入力すべてについて TLC に `NextEligibleIndex` と `HasRoom` を評価させ、期待値テーブルを出力する。
4. `TlaConformanceUnitTest` が、生成コードと手書きの `PriorityScheduler` / `OverbookingPolicy.hasCapacity` の両方を、そのテーブルと突き合わせる。

## コマンド

```bash
mise run tla2java:gen     # Java を生成する
mise run tla2java:table   # TLC の期待値テーブルを作り直す
mise run tla2java:check   # 生成物かテーブルが古ければ失敗する（CI の spec ジョブで実行）
```

## 変換ルール

| TLA+ | Java |
|---|---|
| ユーザー定義の演算子 | `static` メソッド（引数の型ごとに単相化） |
| 先頭の `LET` | ローカル変数 |
| `q[i]`（`Seq`） | `q.get(i - 1)` |
| `f[x]`（`Fcn` に java テンプレートがある場合） | テンプレートに `x` を埋めた式（関数そのものは消す） |
| `Len(q)` | `q.size()` |
| `a..b` | `range(a, b)` |
| `{x \in S : P}` | `S.stream().filter(x -> P)` |
| `\A` / `\E` | `allMatch` / `anyMatch` |
| `CHOOSE x \in S : P` | `chooseUnique`（条件を満たす値がちょうど1つでなければ例外） |
| `S = {}` | `S.isEmpty()` |
| 文字列と enum 型の値の比較 | enum 定数（対応表に無い値ならエラー） |
| `+` / `-` | `Math.addExact` / `Math.subtractExact` |

関数の構築（`[w \in S |-> e]`）や、束縛変数を複数持つ量化子にはまだルールが無い。そのため `UpdateOvertaken` は変換すると `no rule for operator $FcnConstructor` で止まる。

## 並行処理の対応（trace validation）

純粋演算子と違い、PlusCal のステップは Java のコードに変換しない。代わりに、実際に動かした Java が仕様どおりのステップを踏んでいるかを TLC に判定させる。

1. Java の `StepProbe` が、`OverbookingSafe` のラベルと 1 対 1 に対応する箇所で記録を残す。レーンのステップはロックを持ったまま記録するので、記録の順番が実際の順番になる。
2. `TraceRecordingTest` が小さいイベント（正式枠 2、予備枠 1、追い越し上限 1）に 8 件を同時に投げ、満席になったあとに 2 件を 1 件ずつ投げて（待機キュー前の早期満席判定 `PreCheck` を通す）、30 回分を `backend-guarded/build/traces/` に書き出す。
3. `trace/trace2tla.mjs` が記録を仕様で再生できる順番に並べる。根拠に使うのは、レーンのステップの記録順、ワーカーごとの実行順、DB のステップ（`db.precheck`、`tx.read`、`tx.decide`）が読んだ・書いた `version` だけ。
4. `trace/trace-mapping.properties` の対応表で、各記録を TLA+ のアクションと次の状態への制約にし、TLC に再生させる。全ステップを再生できたら受理。

対応表をわざと間違えると TLC が弾くことも確かめてある（`CAS_CONFLICT` を `"full"` に写す、`Capacity` の写し先を間違える、など）。
