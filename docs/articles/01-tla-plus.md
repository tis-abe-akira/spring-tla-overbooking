# TLA+ / PlusCal / TLC: 並行処理のバグを「全部の割り込み方」で探す

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 1 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) にあります。

## どういうものか

並行処理のバグは、「たまにしか起きない割り込み方」のときだけ起きます。テストを何百回まわしても、その割り込み方に当たらなければ見つかりません。TLA+ は、この問題を「割り込み方を全部数え上げる」ことで解く道具です。

| 名前 | 役割 |
| --- | --- |
| [TLA+](https://lamport.azurewebsites.net/tla/tla.html) | システムの「状態」と「状態の変わり方」を数式で書く仕様記述言語（Leslie Lamport が考案） |
| PlusCal | 手続き的なアルゴリズムの書き方で書くと、TLA+ に翻訳してくれる言語。プログラマにはこちらのほうが読みやすい |
| TLC | モデル検査器。小さな定数でモデルを動かし、あり得る状態をすべて探索して、約束（不変条件）が破れていないかを調べる |

押さえておく言葉は 4 つです。

- **ラベル**: PlusCal の `Read:` や `Write:` のこと。**ラベル 1 つが、それ以上割り込まれない 1 ステップ**になります。ラベルとラベルのあいだで、他のプロセスに切り替わり得ます。
- **不変条件（INVARIANT）**: どの瞬間にも成り立つはずの約束。「予約数は上限を超えない」のようなものです。
- **時相性質（PROPERTY）**: 「いつか必ず終わる」のような、時間をまたぐ約束です。これを調べるときは、プロセスが放置されないという仮定（`fair`、弱公平）が要ります。
- **反例トレース**: 約束が破れたとき、TLC が出す「初期状態から破れるまでの手順」。バグの再現手順そのものです。

TLC は有限の範囲しか調べません（定数を小さくします）。証明ではなく、小さな範囲での網羅的な検査です。

## Hello World: 更新が消えるバグを見つける

2 つのスレッドが、共有カウンタを「読んでから、1 足して書く」処理を 1 回ずつ行います。終わったらカウンタは 2 のはずです。

```text
---- MODULE LostUpdate ----
EXTENDS Naturals

(* --algorithm LostUpdate
variables counter = 0;

process worker \in {1, 2}
variables tmp = 0;
begin
  Read:  tmp := counter;
  Write: counter := tmp + 1;
end process;
end algorithm; *)

\* 全員が終わったら、カウンタは 2 になっているはず
BothCounted == (\A w \in {1, 2} : pc[w] = "Done") => counter = 2
====
```

設定ファイル `LostUpdate.cfg` には、仕様と調べる不変条件を書きます。

```text
SPECIFICATION Spec
INVARIANT BothCounted
```

実行します。PlusCal から TLA+ への翻訳（`pcal.trans`）と TLC をまとめて実行するスクリプトとして、本リポジトリの [run-tlc.sh](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/run-tlc.sh) を使いました（`tla2tools.jar` は初回に自動でダウンロードされます）。

```bash
run-tlc.sh LostUpdate.tla
```

TLC は終了コード `12`（不変条件の違反）で止まり、反例を出しました。

```text
Error: Invariant BothCounted is violated.
State 1: <Initial predicate>
/\ counter = 0
/\ pc = <<"Read", "Read">>
State 2: <Read(2) ...>
/\ counter = 0
/\ pc = <<"Read", "Write">>
State 3: <Read(1) ...>
/\ counter = 0
/\ pc = <<"Write", "Write">>
State 4: <Write(1) ...>
/\ counter = 1
/\ pc = <<"Done", "Write">>
State 5: <Write(2) ...>
/\ counter = 1
/\ pc = <<"Done", "Done">>

17 states generated, 13 distinct states found, 0 states left on queue.
The depth of the complete state graph search is 5.
```

読み方です。2 つのスレッドがどちらも `counter = 0` を読んでから書いたので、2 回足したのに結果は 1 です（State 4 と 5）。「更新が消える」バグの、最短の再現手順が 5 ステップで出ました。

次に、読み書きを 1 つのラベルにまとめます（ロックで守った状態にあたります）。

```text
  Increment: counter := counter + 1;
```

同じ検査が終了コード `0`、`6 states generated, 4 distinct states found` で通ります。**「壊れるモデル」で TLC が違反を出し、「守れるモデル」で通る**ことを両方確かめるのが、この道具の基本の型です。違反が出ないモデルは、約束が何も守られていない可能性があります。

## このリポジトリでの活用例

### 防いでいる問題: 同じ人の二重予約と、枠の超過

予約の「確認して、書く」を 2 ステップに分けたとき、確認と書き込みのあいだに別のリクエストが割り込めます。上の Hello World と同じ形のバグです。

- [OverbookingBug.tla](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/OverbookingBug.tla): ガードなしのモデル。`CheckEligibility`（読む）と `CommitReservation`（書く）の 2 ラベルだけで、TLC は 5 状態の反例を出します。同じ名前 `"alice"` の 2 リクエストが、未予約だと確認した直後に両方確定する手順です。
- [OverbookingSafe.tla](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/OverbookingSafe.tla): ガードあり（優先待機キュー、楽観ロックの CAS、重複チェック）のモデル。8 つの不変条件（`WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、`BoundedOvertakes` など）と、全員がいつか終わる性質（`Termination`）を、233,220 状態（異なる状態は 99,440、深さ 26）で全探索して約 5 秒で通ります。設定は [OverbookingSafe.cfg](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/OverbookingSafe.cfg) です。

実行は `mise run tlc:safe`（期待は終了コード 0）と `mise run tlc:bug`（期待は終了コード 12）です。CI の `spec` ジョブが毎回これを確かめ、PlusCal の翻訳結果がコミット済みかも `git diff --exit-code -- spec/` で確かめます（[ci.yml](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.github/workflows/ci.yml)）。

### 使い方の工夫

- **判断は純粋な演算子にする**: 「次に誰を入れるか」（`NextEligibleIndex`）のように、状態を書き換えずに答えを返す部分を演算子に切り出します。Java 側の実装との照合に使えるからです（[解説記事 6](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md)）。
- **ラベルは実装の原子単位に合わせる**: ラベル 1 つを、Java のロック 1 回、SQL 1 文、トランザクション 1 つに対応させます。ずれていると、TLC は「実装より原子的なシステム」を証明してしまいます。実際にずれが 4 つ見つかり、1 つは実バグでした（[解説記事 7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）。
- **新しい不変条件は、ガードを外して赤になることを確かめる**: 書いただけで何も守っていない不変条件（恒真）を作ってしまった失敗が、実際にありました。手順は [formalize-spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/SKILL.md) に書いてあります。

## 今後の課題

- **状態数が爆発する**: 予約キャンセルを足したとき、TLC の全探索は 24,594 状態・約 1 秒から、1,322,126 状態・約 50 秒へ増えました（実験用ブランチ `exp/formal-cancel`、本編の 5 章）。抽象化を怠ると、すぐに終わらなくなります。
- **小さな範囲しか調べない**: 枠 2、ワーカー 5 人で調べて、本番の 100 席・200 並列を保証したわけではありません。小さな範囲で見つからないバグが大きな範囲で起きる可能性は残ります。
- **「正しい仕様か」は別問題**: TLC が保証するのは、書いた約束がモデルで守られることだけです。「追い越し上限 3 回は業務上妥当か」は決められません。
- **読める人が少ない**: `.tla` を業務担当者に見せても確認になりません。本リポジトリは、モデルから業務向けの読み物を生成して合意を取る方向を試しています（[docs/spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/spec/README.md)）。
- **モデルと Java の一致は別に確かめる**: TLC が調べるのはモデルだけです。Java が同じ手順を踏んでいることは、[解説記事 6](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md) と [7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md) の仕組みで確かめています。

## 参考

- [Learn TLA+](https://learntla.com/): 入門サイト（PlusCal から始められます）
- [TLA+ 公式](https://lamport.azurewebsites.net/tla/tla.html)
