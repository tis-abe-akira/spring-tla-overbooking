# 技術要素ごとの解説記事

本編 [LLM の推論レビューだけに頼らない開発。TLA+ と Java の決定論的ゲートで並行バグを潰す実験記録（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) は、TLA+、jqwik、PITest、ArchUnit など多くの技術を 1 本に詰め込んだため、1 つ 1 つの説明が薄くなりました。このフォルダは、技術要素ごとに解説を補う記事です。

どの記事も次の 4 部構成です。

1. どういうものか
2. Hello World（実際に動かして出力を確かめた最小の例）
3. このリポジトリでの活用例（どんな問題を、どう防いでいるか）
4. 今後の課題

## 記事の一覧

| # | 記事 | 本編との対応 | 一言 |
| --- | --- | --- | --- |
| 1 | [TLA+ / PlusCal / TLC](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/01-tla-plus.md) | 層 1 | 並行処理のバグを「全部の割り込み方」で探す |
| 2 | [jqwik](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/02-jqwik.md) | 層 2 | 「どんな入力でも成り立つ」性質を検査する |
| 3 | [PITest](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/03-pitest.md) | 層 3 | 「テストがバグを見つけられるか」を測る |
| 4 | [ArchUnit](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/04-archunit.md) | 層 4 | 設計のルールをテストにして、構造の崩れを止める |
| 5 | [Spotless](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/05-spotless.md) | 層 4 | コードの書き方の揺れを、ビルドで止める |
| 6 | [TLC の答えの表による照合（tla2java）](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/06-conformance-table.md) | 層 7 | モデルと Java の判断ロジックを機械で突き合わせる |
| 7 | [Trace validation](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/07-trace-validation.md) | 層 7 | Java の実行記録を TLC に再生させる |
| 8 | [構造化ログと事後検査](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/08-structured-log-verification.md) | 層 6 | 本番の形式のログが、モデルの約束を破っていないかを調べる |
| 9 | [Fray](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/09-fray.md) | 番外 | スレッドの切り替えを制御して並行バグを探す（実験用ブランチ） |
| 10 | [エージェントスキル](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/10-agent-skills.md) | 課題 3 | AI に任せる作業の手順と終わる条件を固定する |
| 11 | [別の業務アプリでゼロから試すときの始め方](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/11-start-from-zero.md) | — | 着手の順番 |

読む順番は、初めてなら 1 → 2 → 3 → 4 → 11 がおすすめです。モデルと Java の突き合わせに興味があるなら 6 → 7 → 8 に進んでください。

## 例のコードについて

各記事の Hello World は、リポジトリの外の作業用フォルダで実際に動かして、出力を貼っています。ただし、例のコードそのものはこのリポジトリに入れていません。次のものは、記事のコードをそのまま写して動かせます。

- TLA+ の例（記事 1、6、7）: 記事のコードを `.tla` と `.cfg` に保存し、[run-tlc.sh](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/.agents/skills/formalize-spec/run-tlc.sh) か `java -cp tla2tools.jar tlc2.TLC` で実行します。
- Gradle の例（記事 2〜5、9）: 記事の依存とプラグインの版は、このリポジトリで使っているものと同じです。Java 25 が要ります。

記事 10 の最小のスキルは、書き方の説明用です（動かして確認していません）。

## リンクについて

ファイルへのリンクは、すべて GitHub 上のファイルを指しています（`main` ブランチ。実験用ブランチのファイルは、そのブランチ名を指します）。
