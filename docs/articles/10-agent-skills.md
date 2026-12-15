# エージェントスキル: AI に任せる作業の「手順」と「終わる条件」を固定する

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 10 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) の「課題 3」にあたります。

## どういうものか

AI エージェントに「仕様メモから TLA+ を書いて」「TLA+ から Java を書いて」と毎回プロンプトで頼むと、やり方も、どこで終わりにするかも毎回変わります。同じ指示でも、あるときは不変条件の確認を飛ばし、あるときは最後のテストを回さずに終わります。

**スキル**は、この作業の**手順書**を、ファイル（`SKILL.md`）として切り出したものです。エージェントはそのファイルを読んで、書かれた手順どおりに進めます。スキルが固定するのは、次の 2 つです。

- **手順**: 何をどの順で行うか。
- **終わる条件**: どの検査が通ったら終わりにしてよいか。

スキルが固定しないのは、**中身の正しさ**です。中身は、AI の推論で書かれます。だから正しさは、スキルではなく、スキルが求める**ゲート**（TLC、テスト、トレース検証など）が保証します。「スキルは中身の正しさを揃えるものではなく、どのゲートを通したら終わりかを揃えるもの」というのが、本リポジトリの実験の結論です。

## Hello World: 最小のスキル

書き方の最小形です（動かして確認したのは、後述の本リポジトリの 2 つのスキルです。この例は書き方の説明用です）。

```markdown
---
name: add-validation-rule
description: Add an input validation rule to the signup form and prove it with tests. Use when a new rule for a field is requested.
---

# Add a validation rule

## Steps

### 1. State the rule

Write the rule in `docs/rules.md` in one sentence, with the accepted and rejected examples.
Done when a reader of the file alone could say which inputs the rule accepts and rejects.

### 2. Test first

Add one test per example from step 1. Run the tests and see each new test fail.
Done when every new test is red for the reason the rule gives.

### 3. Implement

Make the tests pass. Done when `./gradlew test` is green with no edits after the run.

## Report

Tell the user the rule, the tests added, and the test result.
```

ポイントは 3 つです。

1. **`description`**: エージェントが「このスキルを使うか」を決めるときに読む 1〜2 文。いつ使うかを書きます。
2. **各ステップの末尾の `Done when ...`**: 終わる条件。「確認する」のような曖昧な書き方ではなく、確かめられる条件にします。
3. **赤になることを確かめる**: テストや不変条件は、わざと壊したときに失敗して初めて、何かを守っていると言えます。

## このリポジトリでの活用例

### 防いでいる問題: 「どこまでやったら終わりか」が毎回変わること

2 つのスキルがあります。

- [formalize-spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/SKILL.md): 仕様メモのルールを、TLA+ のモデルにして TLC で証明する。ルールごとの置き場所の台帳を作る、ラベルを実装のロックや SQL の単位に合わせる、新しい不変条件はガードを外して赤になることを確かめる、を求めます。
- [implement-from-spec](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/implement-from-spec/SKILL.md): TLA+ から Java を実装して、突き合わせのゲート（[解説記事 6](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md)、[7](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md)）を通す。`trace:validate` を 3 回続けて通すことを含め、すべてのゲートが緑になるまで終わりません。

### 題材に依存しない書き方

最初のスキルは、このリポジトリのファイル名やコマンド名を本文に直書きしていて、別の業務アプリには持ち込めませんでした。今は、本文には「仕様メモ」「安全モデル」「アトミック単位」「ゲート」という**役割の名前**だけを書き、役割ごとの中身は、アプリごとの対応表（binding）に分けています。

- 本リポジトリの対応表: [.agents/formal-binding.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/formal-binding.md)
- ひな形: [binding-template.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/binding-template.md)

別のアプリでは、スキルをコピーして、ひな形から対応表を作ります。対応表で `none`（その道具がない）と書いたゲートは、スキルが報告で「未検査」として必ず出すので、足りない検査が毎回見えます。

### 効果を確かめた実験

- **スキルあり、なしの比較**（実験用ブランチ `exp/skill-effect` と `exp/skill-effect-control`）: 同じ課題を 1 回ずつ。出来上がったモデルも、全ゲートの結果もほぼ同じでした。差が出たのは終わる条件で、`trace:validate` を 3 回まわしたのはスキルありの側だけでした。ブランチ内の [docs/experiments/skill-effect.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/skill-effect/docs/experiments/skill-effect.md) に記録があります。
- **別の題材（居眠り床屋）**（実験用ブランチ `exp/sleeping-barber-v2`）: 改善後のスキルと仕様メモだけを、前提知識のないサブエージェント 2 体に別々に渡しました。判定基準を実行の前に固定し、ゲートの再実行と、2 体に教えないバグの仕込みで検査した結果、**12 項目すべてに 2 体とも合格**しました。TLC の状態数は 2 体で一致し（8,405 状態、うち異なる状態 3,481、深さ 18）、仕込んだバグ 5 種を 2 体とも 5 件すべて落としました。詳細は [exp/sleeping-barber-v2 の README](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber-v2/README.md) にあります。
- 先に予備実験（[exp/sleeping-barber](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/exp/sleeping-barber/barbershop/EXPERIMENT.md)）を行い、スキルの抜けが 5 つ見つかりました（1 つのリポジトリに対応表が 1 つしか置けない、TLC の実行手段がない、など）。これを直した版で、上の実験を行っています。

## 今後の課題

- **実行は 1〜2 回ずつ**: スキルあり、なしの比較は 1 回ずつ、居眠り床屋は 2 体です。差が偶然かどうかは、まだ言えません。
- **題材の幅が狭い**: 居眠り床屋は、DB もトランザクションもない小さな題材です。SQL やトランザクションが単位になる業務アプリで、同じ結果が出るかは確かめていません。
- **トレース検証がない場合は弱い**: 居眠り床屋では、対応表でトレース検証を `none` にしました。ラベルとロックの対応は、不変条件のアサートと、反例を再現するテストで補いましたが、機械的な照合ではありません。
- **対応表のずれ**: 対応表（binding）が、実際のコードやコマンドとずれても、スキルは気づきません。対応表の鮮度を保つ仕組みは、まだありません。
- **スキルを書く側の負担**: スキルを直すたびに、2 つのスキルと対応表のひな形を整合させる必要があります。

## 参考

- [flow.md](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/flow.md): 仕様メモから TLA+、Java、テストまでの全体の流れと、各成果物をスキル、ツール、プロンプトのどれで作るか
