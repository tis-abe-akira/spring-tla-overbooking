# 別の業務アプリでゼロから試すときの始め方

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 11 本目です。本編（[Qiita](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9)）では、ここまでの層を 1 つの題材（予約システム）で組み合わせました。この記事は、それを別の業務アプリでやり直すときの、着手の順番です。

このリポジトリは層が多く、全部を一度に真似る必要はありません。効果が大きく、後から足しにくいものから順に入れるのがおすすめです。

## 0. 題材を選ぶ

形式手法が効くのは、**複数の制約が同時に絡み、並行して状態が変わる**業務です。在庫や座席の確保、承認フロー、ポイントの付与と取り消し、予約とキャンセルなどが向いています。

「上限を超えない」だけなら、SQL 1 文の条件付き更新（`UPDATE ... WHERE reserved_count < ?`）で足ります。最初に「この業務で、同時に起きると困る組み合わせは何か」を 3 つ挙げられるかを確かめてください。挙げられないなら、形式手法の出番はまだありません。

## 1. 仕様メモを 1 枚書く（数十行）

業務ルール、具体的な数字、「どの瞬間も必ず成り立つ約束（不変条件）」を箇条書きにします。網羅的な仕様書ではなく、モデルの元になるメモです。このリポジトリでは [spec/README.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/README.md) の 77 行がこれに当たります。居眠り床屋の例は、[exp/sleeping-barber-v2 の仕様メモ](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber-v2/run-a/spec/README.md)にあります（ルール 5 つと例だけです）。

## 2. TLA+ で「壊れるモデル」と「守れるモデル」を書く

詳しくは [解説記事 1（TLA+ / PlusCal / TLC）](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md)です。

- 小さな定数（枠 2〜3、ワーカー 4〜5 人）で書きます。大きくすると探索が終わりません。
- まずガードの無い「壊れるモデル」を書き、TLC が違反を見つけることを確かめます。違反が出なければ、不変条件が何も守っていません。
- 次にガードを入れた「守れるモデル」を書き、TLC を通します。不変条件を 1 つ足すたびに、ガードを外すと TLC がその不変条件の違反を報告することを確かめます（本編 4 章の「書いただけで守っていない不変条件」の対策です）。
- 判断の計算（誰を通すか、空きがあるか）は、状態を書き換えない純粋な演算子にまとめます。

## 3. ステップを、実装のロックや SQL の単位で切る

今回いちばん高くついた学びです。PlusCal のラベル 1 つを、Java のロック 1 回、SQL 1 文、またはトランザクション 1 つに対応させてから書きます。モデルでは一度にやっていることを、実装では 2 回に分けていた、というずれが 4 つ見つかり、そのうち 1 つは実バグでした（[解説記事 7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）。モデルを書く段階で「このラベルは Java のどこになるか」を 1 行ずつ書き出しておくと防げます。

## 4. Java の土台とゲートを最初に入れる

- ドメインの計算はフレームワークに依存しないクラスに置き、TLA+ の演算子と 1 対 1 にします。
- CI には最初から Spotless（[解説記事 5](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/05-spotless.md)）、ArchUnit（[解説記事 4](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/04-archunit.md)）、jqwik（[解説記事 2](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/02-jqwik.md)）を入れます。後から入れると既存コードの修正が大量に出ます。
- PITest（[解説記事 3](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/03-pitest.md)）は少し遅れて入れても構いません。

## 5. モデルと実装の突き合わせを入れる

- **純粋な演算子:** TLC に小さな入力すべての答えを表として出力させ、Java の実装をその表と JUnit で照合します（[解説記事 6](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md)）。このリポジトリの `tools/tla2java` は TLA+ から Java を生成する試作ですが、照合だけなら生成器は要りません。
- **並行処理の手順:** ラベルに対応する箇所で Java の手順を記録し、TLC に再生させます（[解説記事 7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）。手間がかかるので、最初は並行テストを多数回まわすか、Fray（[解説記事 9](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/09-fray.md)）のようなスレッド実行順の探索ツールで約束をアサートする方法から始めても構いません。どちらにしても、**数十回では足りません**。今回のずれの 1 つは、7% の確率でしか起きませんでした。
- トレース検証がない場合は、各ロック保持の終わりに、モデルの不変条件をアサートします。さらに、モデルの反例と同じ割り込み方を、決定的に再現するテストを書きます（居眠り床屋の実験で、これが起こし忘れのバグを確実に落としました）。

## 6. 業務担当向けの文書は最後に生成する

TLA+ と Java ができてから、そこから業務担当向けの読み物を生成し、元ファイルの指紋で古さを検知します。最初から仕様書を手で書き込むと、モデルと二重管理になります。ログからも、実運用の形式で約束を破っていないかを検査できます（[解説記事 8](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/08-structured-log-verification.md)）。

## 7. AI に任せる部分は手順書（スキル）にする

仕様メモから TLA+、TLA+ から Java の各段階は、結局 AI の推論で書きます。プロンプトで毎回指示すると、手順も終わる条件も毎回変わります。このリポジトリでは `.agents/skills/` に [formalize-spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/SKILL.md)（仕様メモ → TLA+）と [implement-from-spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/implement-from-spec/SKILL.md)（TLA+ → Java）を置き、「どのゲートが通れば終わりか」を固定しました（[解説記事 10](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/10-agent-skills.md)）。

スキル本体には題材固有のパスやコマンドを書かず、役割の名前だけを使います。役割ごとの中身は、アプリごとの対応表 `.agents/formal-binding.md` に書きます。別のアプリでは、`.agents/skills/` をそのままコピーし、ひな形 [binding-template.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/binding-template.md) から対応表を作ります。TLC を動かす手段がまだなければ、スキルに同梱の [run-tlc.sh](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/run-tlc.sh) が使えます。最初は対応表の多くの行が `none`（変換ツールもトレース検証もない）で構いません。スキルは `none` のゲートを「未検査」と報告するので、何が足りないかが毎回見えます。

居眠り床屋という別の題材で、スキルをコピーして使った結果は、[exp/sleeping-barber-v2 の README](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber-v2/README.md) にあります。

## 最初の 1 週間でやること

全部をそろえる前に、次の 3 つだけで効果は確かめられます。

1. 仕様メモ 1 枚と、「壊れるモデル」「守れるモデル」の TLA+ 2 本（TLC が前者で違反を出し、後者で通ること）
2. 純粋な演算子と 1 対 1 の Java クラスと、TLC が出した答えの表との照合テスト
3. 本番に近い並行テスト 1 本を、数百回まわす CI ジョブ

## 今後の課題

- **題材の選び方に決まった型がない**: 「同時に起きると困る組み合わせを 3 つ挙げる」は経験則です。挙げられない題材に、形式手法を入れるべきでない目安は、まだ数字にできていません。
- **最初の 1 週間の手順は、このリポジトリで試した順番**: 別のアプリで、この順番が最適かは確かめていません。居眠り床屋（DB なし）で、スキルの部分だけを確かめました。
