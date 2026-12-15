# 構造化ログと事後検査: 本番の形式のログが、モデルの約束を破っていないかを調べる

> [技術要素ごとの解説記事](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/articles/README.md)の 8 本目です。本編は [LLM の推論レビューだけに頼らない開発（Qiita）](https://qiita.com/akiraabe/items/b2fec2e5ac38369d60b9) の層 6 にあたります。

## どういうものか

自動テストが通っても、それは「テストを走らせた瞬間」の保証です。動いているシステムが出したログが、モデルの約束と矛盾していないかは別の問題です。

これを調べる方法が、**ログを機械が読める形（構造化ログ）で出し、あとから検査する**ことです。

- **構造化ログ**: 1 行を JSON にして、`event`（何が起きたか）や `reservedCount`（その時の予約数）のような項目を、文章ではなく項目として出すログ。Spring Boot 3.4 以降は、設定だけで標準の JSON 形式（Logstash など）で出せます。
- **事後検査**: ログファイルを読み込み、各行が（1）決めた項目を備えているか、（2）モデルの不変条件に反していないかを、プログラムで確かめる。

「書いたコード」ではなく「実際に起きたこと」を、モデルの約束に照らします。

## Hello World

### 1. 構造化ログを出す

`application.yml` に 1 つ設定を足します。

```yaml
logging:
  structured:
    format:
      console: logstash
```

SLF4J のキーと値（`addKeyValue`）で項目を足します。

```java
log.atInfo()
        .addKeyValue("event", "reservation_confirmed")
        .addKeyValue("guestName", guest)
        .addKeyValue("reservedCount", reservedCount)
        .addKeyValue("capacity", 2)
        .log("Reservation confirmed");
```

実際に動かすと、1 行の JSON になります（実測。長いので一部を省略しています）。

```json
{"@timestamp":"2026-12-15T10:13:26.939386+09:00","message":"Reservation confirmed","logger_name":"hello.HelloLog","level":"INFO","event":"reservation_confirmed","guestName":"alice","reservedCount":1,"capacity":2}
```

`addKeyValue` で足した項目が、JSON の最上位の項目として出ています。

### 2. 事後検査する

「確定したあとの予約数は、定員を超えない」というモデルの不変条件（`WithinAllowedLimit` に相当）を検査する、20 行ほどの Node スクリプトです。

```javascript
import fs from 'node:fs'

const REQUIRED = ['event', 'guestName', 'reservedCount', 'capacity']
const violations = []
const lines = fs.readFileSync(process.argv[2], 'utf8').split('\n').filter(Boolean)

lines.forEach((line, i) => {
  const e = JSON.parse(line)
  if (e.event !== 'reservation_confirmed') return
  for (const f of REQUIRED) {
    if (!(f in e)) violations.push(`line ${i + 1}: missing field ${f}`)
  }
  if (e.reservedCount > e.capacity) {
    violations.push(`line ${i + 1}: WithinCapacity violated (reservedCount=${e.reservedCount} > capacity=${e.capacity})`)
  }
})

console.log(`log-trace: ${violations.length === 0 ? 'OK' : 'NG'} (${lines.length} lines, ${violations.length} violation(s))`)
violations.forEach((v) => console.log('  ' + v))
process.exit(violations.length === 0 ? 0 : 1)
```

アプリに、定員 2 に対して 3 人目を確定させる（バグを模した）ログを混ぜて、検査しました。

```text
log-trace: NG (3 lines, 1 violation(s))
  line 3: WithinCapacity violated (reservedCount=3 > capacity=2)
```

違反のあるログから 3 行目だけを除くと `log-trace: OK (2 lines, 0 violation(s))` になります。**違反がある行を行番号つきで報告できる**ことが大事です。「違反 0 件」だけでは、検査が緩いだけかもしれないので、わざと破ったログで NG が出ることも確かめます。

## このリポジトリでの活用例

### 防いでいる問題: モデルの約束が、実運用の形式のログで破られていないかの見落とし

**ログの種類を型で決める**: [OverbookingLogEvent.java](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/backend-guarded/src/main/java/com/example/overbooking/guarded/logging/OverbookingLogEvent.java) が、全 7 種のイベントについて、名前、スコープ、ログレベル、必須項目を定義します。

- **`PRODUCTION`（5 種）**: 本番既定の `INFO` 以上で出す業務イベント（`reservation_confirmed`、`reservation_rejected`、`problem_detail_returned`、`simulation_completed`、`event_reset`）。
- **`DIAGNOSTIC_DEBUG`（2 種）**: `DEBUG` のときだけ出す、判断のスナップショット（`admission_decision_trace`、`commit_decision_trace`）。

イベント定義のコンストラクタが、「診断用なのに `DEBUG` 以外のレベル」のような誤った組み合わせを例外で拒否します。本番既定では、高頻度の判断スナップショットは **0 件**に抑えられます。

**ログを検査する**: [scripts/verify-log-trace.mjs](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/scripts/verify-log-trace.mjs)（依存ライブラリなしの Node スクリプト）が、次の 2 点を検査します。

1. **項目**: 各イベントが、`OverbookingLogEvent` に定めた必須項目をすべて備え、診断用のイベントが `DEBUG` 以外で出ていないか。
2. **不変条件**: 入場の判断ログから「追い越しは `K` 回まで」と 5 種の入場理由の整合を、確定の判断ログから、合計上限、予備枠は `PREMIUM` だけ、重複禁止、予約数と版番号が 1 ずつ進むこと、を調べます。さらに、バースト完了時の集計ログと、個別の判断ログの数え上げが一致するかも照合します。

```bash
mise run logs:verify -- --file docs/evidence/debug-trace-burst-200.jsonl --require-debug
```

200 件のバーストなどを実行して取った `DEBUG` ログ（1,035 件のドメインイベント、[証跡のファイル](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/docs/evidence/debug-trace-burst-200.jsonl)）の検査結果は、違反 0 件で、集計ログとの照合 4 項目がすべて一致しました。

```text
log-trace: OK (1035 JSON lines, 1035 domain events, 0 non-JSON lines, 0 violation(s))
summary cross-checks: 4/4 matched
```

**検査ツールが働くかの確認**: 検査ツール自身の単体テスト（[verify-log-trace.test.mjs](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/scripts/verify-log-trace.test.mjs)）に加えて、実ログの 1 行だけを意図的に書き換えた 3 つのログで、ツールが違反を検出することを確かめました（入場理由の書き換え、予備枠の確定ランクの書き換え、判断ログ 1 行の削除）。

### ログから分かったこと

実ログを読んで、設計意図と実際の動きの違いが見えました。たとえば、コミット判断の 50.97%（414 件中 211 件）が CAS 競合だったことや、200 件のバーストでは予備枠 10 件のうち 1 件しか使われなかったことです（詳しくは本編の層 6）。「予備枠 10 席は多すぎないか」は、検査ツールではなく、業務側で決める論点です。

## 今後の課題

- **ログの定義が 2 か所にある**: 必須項目の一覧が、Java の `OverbookingLogEvent` と、JS の `LOG_EVENTS`（検査ツール）にそれぞれ書かれています。片方だけ直すとずれます。ずれを検出する仕組みは、まだありません。
- **ログの量**: 判断のスナップショットは、`DEBUG` を有効にしたときだけ出す設計ですが、200 件のバーストで 1,000 行を超えます。常時出すことは想定していません。
- **取れた範囲しか調べない**: 検査できるのは、実行して取ったログの範囲です。取らなかった状況のことは分かりません。
- **ログの欠落は集計との照合でしか分からない**: 個別のログが 1 行消えたことは、集計ログとの突き合わせで気づけますが、集計ログのない種類のイベントでは気づけません。

## 参考

- [Spring Boot: Structured Logging](https://docs.spring.io/spring-boot/reference/features/logging.html#features.logging.structured)
