# 全体の流れ: 仕様メモから実装、答え合わせまで

このリポジトリの成果物は、ざっくり言えば「仕様メモ → TLA+ → Java」の順に作ります。ただし実際の流れは一方向ではありません。次の 3 本の流れが組み合わさっています。

1. **下る流れ**: 仕様メモを TLA+ モデルにし、それをもとに Java を実装します。仕様メモは人が AI にプロンプトで指示して書きます。TLA+ と Java は、AI がスキル（手順書）に従って書きます。
2. **答え合わせ**: TLA+ と Java が同じことを言っているかを機械で確かめます。
3. **戻る流れ**: 業務担当が読む仕様書（`docs/spec/`）は、出来上がった TLA+、Java、画面から逆向きに生成します。

## 一枚絵

```mermaid
flowchart TD
    memo["① 仕様メモ（自然言語）<br/>spec/README.md"]
    tla["② 形式モデル（TLA+ / PlusCal）<br/>spec/OverbookingSafe.tla<br/>spec/OverbookingBug.tla"]
    tlc{{"TLC モデル検査<br/>Safe: 全状態で不変条件と無飢餓が成り立つ<br/>Bug: 違反が見つかる"}}
    java["③ 実装（手書き）<br/>backend-guarded"]
    javagates{{"Java だけで完結するゲート<br/>JUnit / jqwik / ArchUnit / Spotless / PITest"}}
    match{{"④ 答え合わせ（TLA+ と Java の突き合わせ）<br/>a. 純粋演算子: tools/tla2java<br/>b. 並行処理の手順: trace validation<br/>c. 実行ログ: logs:verify"}}
    biz["⑤ 業務仕様書（読み物）<br/>docs/spec/"]
    drift{{"spec:check<br/>元ファイルが変わったら「古い」と知らせる"}}

    memo -->|スキル formalize-spec| tla
    tla --> tlc
    tla -->|スキル implement-from-spec| java
    java --> javagates
    tla --> match
    java --> match
    tla -->|write-business-spec で生成| biz
    java -->|同上| biz
    biz --> drift
```

## 各段階の中身

### ① 仕様メモ（自然言語）: `spec/README.md`

出発点です。人と AI がプロンプトのやり取りで書いています。枠の数（正式枠 100、予備枠 10）、ランクごとのルール、追い越し上限 `K`、重複予約の禁止、エラーカタログ、構造化ログの仕様が書かれています。

### ② 形式モデル（TLA+ / PlusCal）: `spec/*.tla`

仕様メモのルールを、モデル検査できる形に書き直したものです。AI がスキル [`formalize-spec`](../.agents/skills/formalize-spec/SKILL.md) に従って書きます。スキルは、ルールごとに置き場所（不変条件、ガードなど）を決めること、PlusCal のラベルを Java のロックや SQL の単位と 1 対 1 にすること、新しい不変条件はガードを外すと TLC が違反を報告することを確かめることを求めます。

- `OverbookingSafe.tla`: 守るべき正しい設計です。正式枠 2、予備枠 1、5 人という小さな規模で、TLC が起こりうる全ての実行順を調べます。安全性の不変条件と無飢餓（`Termination`）が成り立つことを確かめます（`mise run tlc:safe`）。
- `OverbookingBug.tla`: ガードのない設計です。TLC が違反を見つけることを確かめます（`mise run tlc:bug`）。

モデルには 2 種類の部品があります。

- **純粋な演算子**: `NextEligibleIndex`（次に誰を入れるか）のように、入力から答えを返すだけの計算です。状態を書き換えません。
- **ステップ**: `Enqueue` / `Admit` / `Read` / `CasCommit` / `Release` のように、共有の状態を書き換え、複数のワーカーが入り乱れて実行する手順です。Java のロックやトランザクションの範囲と 1 対 1 に揃えています。

### ③ 実装: `backend-guarded`

TLA+ モデルをもとに、AI がスキル [`implement-from-spec`](../.agents/skills/implement-from-spec/SKILL.md) に従って書く Java です。ツールによる生成ではありません。スキルは、演算子・ラベル・定数ごとに Java の置き場所を対応づけること、`StepProbe` と対応表を更新すること、下の④の答え合わせが通るまで終わらないこと（`trace:validate` は 3 回続けて 0 件の拒否）を求めます。

- `domain/`: ルールの計算部分（`PriorityScheduler`、`OverbookingPolicy` など）
- `service/`: 並行処理の手順（`PriorityAdmissionQueue`、`ReservationCommitter`、`EventReservationService`）

`backend-naive` と `frontend` は比較用です。`backend-naive` はガードのない実装で、`frontend` は 2 つのバックエンドの挙動を並べて見る画面です。

Java だけで完結するゲートは次のとおりです（どれも `./gradlew :backend-guarded:check` と PITest で動きます）。

| ゲート | 確かめること |
|---|---|
| JUnit（`ConcurrencyTest` など） | 実際の規模（110 枠、200 件同時）で不変条件が破れないこと |
| jqwik | 任意の入力に対してルールが成り立つこと |
| ArchUnit / Spotless | パッケージ依存のルールとコード整形 |
| PITest | コードをわざと壊したときに、テストが気づくこと |

### ④ 答え合わせ: TLA+ と Java の突き合わせ

③ の Java は AI の推論で書いたもので、ツールで変換したものではありません。そのため、② の TLA+ と食い違っていないかを機械で確かめます。対象ごとに方法が違います。

| 対象 | 方法 | コマンド |
|---|---|---|
| a. 純粋な演算子 | `tools/tla2java` が TLA+ から Java をルールで生成します。TLC に 6,574 通りの入力で答えを計算させ、生成した Java と手書きの `PriorityScheduler` がその答えと一致するかを確かめます。本番で動くのは手書きのほうで、生成コードは答え合わせにだけ使います。 | `mise run tla2java:check` と `TlaConformanceUnitTest` |
| b. 並行処理の手順 | Java を実際に並行で動かし、`StepProbe` で手順を記録します。その記録を TLA+ のステップに写して、TLC が仕様どおりの実行として再生できるかを確かめます。 | `mise run trace:validate` |
| c. 実行ログ | 本番の構造化ログ（DEBUG の判断スナップショット）を、TLA+ の不変条件に照らして事後に検査します。 | `mise run logs:verify -- --file <ログ>` |

b を作る過程で、TLA+ と Java の原子性のズレが 3 つ見つかり、そのうち 1 つは実際のバグでした。詳しくは README の「実験 5」と [tools/tla2java/README.md](../tools/tla2java/README.md) を見てください。

### ⑤ 業務仕様書（読み物）: `docs/spec/`

TLA+ もコードも読まない人が、業務ルールと画面を確認して合意するための文書です。① の仕様メモとは向きが逆で、出来上がった TLA+、Java、画面から AI のスキル（`.agents/skills/write-business-spec`）で生成します。

- 各文書の 1 行目に、元になったファイルの指紋（ハッシュ）が入っています。元のファイルが変わると `mise run spec:check` が「この文書は古い」と知らせます。
- コードから読み取れない背景や判断理由は、人が `human-freeze` ブロックに書きます。再生成しても書き換わりません。

## 誰が、どうやって作るか

作り方は 3 種類あります。

- **プロンプト**: 人が AI に指示し、AI が推論で書きます。同じ指示でも毎回同じ結果になるとは限らず、再現性はありません。
- **スキル**: AI が手順書（`.agents/skills/` の `SKILL.md`）に従って書きます。手順と、終わる条件（どのゲートが通れば終わりか）が毎回同じになります。手順は固定されますが、中身は推論なので、結果は毎回同じとは限りません。

2 つのスキル（`formalize-spec`、`implement-from-spec`）は題材に依存しません。ファイルのパス、ロックや SQL の置き場所、ゲートのコマンドは、スキルの中には書かず、役割の名前（仕様メモ、安全モデル、アトミック単位、ゲートなど）で呼びます。役割ごとの中身は、リポジトリごとの対応表 [`.agents/formal-binding.md`](../.agents/formal-binding.md) に書きます。別の業務アプリでは、ひな形 [`binding-template.md`](../.agents/skills/formalize-spec/binding-template.md) から対応表を作れば、スキルはそのまま使えます。
- **ツール**: 決まった入力から決まった出力を作ります。何度実行しても同じ結果になります。

| 成果物 | 作り方 | 機械による検査 |
|---|---|---|
| `spec/README.md`（仕様メモ） | プロンプト | なし（ここが出発点） |
| `spec/*.tla` | スキル（`formalize-spec`。PlusCal から TLA+ への翻訳はツール） | TLC |
| `backend-guarded` の Java | スキル（`implement-from-spec`） | Java だけのゲート、④ の答え合わせ |
| `tools/tla2java/*.properties`（TLA+ と Java の対応表） | スキル（`implement-from-spec`） | ④ の答え合わせが通るか |
| `domain/generated/` の Java | ツール（`tools/tla2java`） | `tla2java:check`（最新か）、`TlaConformanceUnitTest` |
| `docs/spec/` | スキル（`write-business-spec`） | `spec:check` |
| `docs/spec/` の `human-freeze` ブロック | 人が直接書く | `spec:check`（元が変わったら見直しを求める） |

スキルにしても、中身を書くのは AI の推論なので、出来上がるものは毎回同じとは限りません。スキルで揃うのは、手順と終わる条件です。出来上がったものは TLC、Java のゲート、④ の答え合わせで機械的に検査し、通らないものは受け入れません。同じ課題をスキルありとスキルなしの AI エージェントにやらせた実験（`exp/skill-effect` と `exp/skill-effect-control`）では、出来上がったモデルも、ゲートの結果もほぼ同じでした。スキルで揃ったのは終わる条件で、たとえば `trace:validate` を 3 回まわしたのはスキルありの側だけでした。スキルなしの側だけが構造化ログの検査も更新したので、その手順を `implement-from-spec` に足しています。1 回ずつの実行なので、差が偶然かどうかはまだ分かりません。

## ルールを 1 つ変えるときの順番

1. `spec/README.md` の仕様メモを直します（プロンプト）。
2. スキル `formalize-spec` で TLA+ モデルを直し、TLC のゲートを通します。
3. スキル `implement-from-spec` で Java を直し、Java のゲートと④の答え合わせを通します。
4. スキル `write-business-spec` で `docs/spec/` を作り直し、`mise run spec:check` を通します。

## CI での対応

| CI ジョブ | 見ている段階 |
|---|---|
| `spec` | ②（`tlc:safe`、`OverbookingBug` の違反、PlusCal の翻訳）、④a（`tla2java:check`）、⑤（`spec:check`）、④c の検査ツール自体のテスト（`logs:verify:test`） |
| `backend` | ③ の Java ゲート、④a の `TlaConformanceUnitTest`、④b（trace validation） |
| `mutation` | ③ の PITest |
| `frontend` | 比較用画面の型チェックとテスト |

④c の実行ログ検査は、CI では検査ツール自体のテストだけを動かします。実際のログの検査は手動です（例: `docs/evidence/debug-trace-burst-200.jsonl`）。
