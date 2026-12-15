# オーバーブッキング予約の状態遷移図

予約の判断を、「ガードなし（確認と確定が別ステップ）」と「ガード付き（現在の設計）」の 2 つのモデルで状態遷移図にしたものです。ガードなし版は、どの順で何が起きると、どのルールが破れるかを示します。

- ガードなしのモデル: [spec/OverbookingBug.tla](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/OverbookingBug.tla)
- ガード付きのモデル: [spec/OverbookingSafe.tla](https://github.com/tis-abe-akira/spring-tla-overbooking/blob/main/spec/OverbookingSafe.tla)
- 図の作り方と再生成: 末尾の「再生成」

## 図の条件

図に収めるため、本番の検査より小さい構成にしています（本番の `OverbookingSafe` は 233,220 状態で、図の上限 500 を超えます）。

| 項目 | 図の構成 | 本番の検査の構成 |
| --- | --- | --- |
| 正式枠 `Capacity` | 1 | 2 |
| 予備枠 `OverbookingLimit` | 1 | 1 |
| 申込者 | 一般 2 人（同名）と VIP 1 人 | 一般 3 人（うち 2 人は同名）と VIP 2 人 |

## ガードなし版

![ガードなし版の状態遷移図](./OverbookingBug.chart.svg)

TLC は 104 状態を調べ、3 つのルールが破れました。図の赤い状態が破れた状態、青い枠がその経路です。最短の経路は次のとおりです。

| 破れたルール | 意味 | 最短の経路 |
| --- | --- | --- |
| `NoDuplicateGuest` | 同じ人が 2 回予約できてはいけない | 4 ステップ。2 人が残数を確認し（予約 0 件のまま）、1 人が確定し、もう 1 人が古い残数のまま確定する |
| `BufferReservedForPremium` | 予備枠は VIP だけ | 同じ 4 ステップで、2 件目の一般客が予備枠に入る |
| `WithinAllowedLimit` | 合計は上限（2 件）以下 | 6 ステップ。一般 2 人が確認、1 人が確定、VIP が確認、もう 1 人の一般客が確定、VIP が確定して 3 件になる |

3 つとも、「残数の確認」と「予約の確定」が別のステップで、その間に他の人が確定できることが原因です。図の「確認済みで未確定 N 人」の状態が、その隙間を表します。

```mermaid
stateDiagram-v2
  state "Legend" as legend {
    lg0: Breaks BufferReservedForPremium or NoDuplicateGuest or WithinAllowedLimit
    lg1: Path to the BufferReservedForPremium or NoDuplicateGuest or WithinAllowedLimit bug
  }
  class lg0 breaks
  class lg1 bugPath
  s0: 予約 0 件#12289;確認済みで未確定 0 人
  s1: 予約 0 件#12289;確認済みで未確定 1 人
  s2: 予約 1 件#12289;確認済みで未確定 0 人
  s3: 予約 0 件#12289;確認済みで未確定 2 人
  s4: 予約 1 件#12289;確認済みで未確定 1 人
  s5: 予約 0 件#12289;確認済みで未確定 3 人
  s6: 予約 2 件#12289;確認済みで未確定 0 人
  s7: 予約 2 件#12289;確認済みで未確定 0 人#12304;予備枠に一般客#12305;
  s8: 予約 1 件#12289;確認済みで未確定 2 人
  s9: 予約 2 件#12289;確認済みで未確定 0 人#12304;予備枠に一般客#12539;同じ人が重複#12305;
  s10: 予約 2 件#12289;確認済みで未確定 1 人
  s11: 予約 2 件#12289;確認済みで未確定 1 人#12304;予備枠に一般客#12305;
  s12: 予約 2 件#12289;確認済みで未確定 1 人#12304;予備枠に一般客#12539;同じ人が重複#12305;
  s13: 予約 3 件#12289;確認済みで未確定 0 人#12304;上限超過#12539;予備枠に一般客#12539;同じ人が重複#12305;
  [*] --> s0
  s0 --> s1: 誰かが残数を確認する
  s1 --> s2: 誰かが確認時の残数のまま予約を確定する
  s1 --> s3: 誰かが残数を確認する
  s2 --> s4: 誰かが残数を確認する
  s3 --> s4: 誰かが確認時の残数のまま予約を確定する
  s3 --> s5: 誰かが残数を確認する
  s4 --> s7: 誰かが確認時の残数のまま予約を確定する
  s4 --> s8: 誰かが残数を確認する
  s4 --> s2: 誰かが確認時の残数で断られる
  s4 --> s6: 誰かが確認時の残数のまま予約を確定する
  s5 --> s8: 誰かが確認時の残数のまま予約を確定する
  s4 --> s9: 誰かが確認時の残数のまま予約を確定する
  s6 --> s10: 誰かが残数を確認する
  s7 --> s11: 誰かが残数を確認する
  s8 --> s11: 誰かが確認時の残数のまま予約を確定する
  s8 --> s4: 誰かが確認時の残数で断られる
  s8 --> s10: 誰かが確認時の残数のまま予約を確定する
  s8 --> s12: 誰かが確認時の残数のまま予約を確定する
  s9 --> s12: 誰かが残数を確認する
  s10 --> s13: 誰かが確認時の残数のまま予約を確定する
  s11 --> s13: 誰かが確認時の残数のまま予約を確定する
  s11 --> s7: 誰かが確認時の残数で断られる
  s12 --> s13: 誰かが確認時の残数のまま予約を確定する
  s12 --> s9: 誰かが確認時の残数で断られる
  s10 --> s6: 誰かが確認時の残数で断られる
  classDef breaks fill:#ffecee,stroke:#e72e3b,stroke-width:2.5px,color:#cd2834
  class s0 bugPath
  class s1 bugPath
  class s3 bugPath
  class s4 bugPath
  class s7 breaks
  class s8 bugPath
  class s9 breaks
  class s9 bugPath
  class s11 breaks
  class s12 breaks
  class s12 bugPath
  class s13 breaks
  class s13 bugPath
```

## ガード付き版

![ガード付き版の状態遷移図](./OverbookingSafe.chart.svg)

TLC は、この構成の全 954 状態を調べ、8 つのルール（`WithinAllowedLimit`、`BufferReservedForPremium`、`NoDuplicateGuest`、`BoundedOvertakes` など）がすべて成り立つことを確認しました。図に赤い状態はなく、予約は最大 2 件（上限）までしか増えません。

```mermaid
stateDiagram-v2
  s0: 予約 0 件#12289;処理中 0 人
  s1: 予約 0 件#12289;処理中 1 人
  s2: 予約 1 件#12289;処理中 1 人
  s3: 予約 0 件#12289;処理中 2 人
  s4: 予約 1 件#12289;処理中 0 人
  s5: 予約 1 件#12289;処理中 2 人
  s6: 予約 2 件#12289;処理中 2 人
  s7: 予約 2 件#12289;処理中 1 人
  s8: 予約 2 件#12289;処理中 0 人
  [*] --> s0
  s0 --> s1: 待機列から処理枠をもらう
  s1 --> s3: 待機列から処理枠をもらう
  s1 --> s2: 予約を確定する
  s2 --> s4: 処理枠を返す
  s2 --> s5: 待機列から処理枠をもらう
  s3 --> s5: 予約を確定する
  s4 --> s2: 待機列から処理枠をもらう
  s5 --> s2: 処理枠を返す
  s5 --> s6: 予約を確定する
  s2 --> s7: 予約を確定する
  s6 --> s7: 処理枠を返す
  s7 --> s8: 処理枠を返す
  s7 --> s6: 待機列から処理枠をもらう
  s8 --> s7: 待機列から処理枠をもらう
```

## 図が省いていること

- 図は「誰が」を区別しません。ガードなし版は、一般客と VIP を同じ「誰か」と書いています。
- 状態が変わらないステップは描きません（ガードなし版で 25 ステップ、ガード付き版で 240 ステップ）。
- ガード付き版は、図を読める大きさにするため、TLC の `VIEW` で「誰がどの段階か」と予約、待機列、処理中の数だけを区別して 237 状態にまとめています（`overbooking-src/SafeChart.tla`）。矢印は、まとめた代表の状態に向かうことがあります。ルールの検査は、まとめない全 954 状態で行った結果です。
- ガード付き版の図には、CAS 競合による再試行や、重複・満席の拒否は表れません（図の状態が同じままで、矢印が描かれないため）。
- ガードなし版のバグ経路を、Java で再現するテストは書いていません。図は TLA+ のモデルから作ったもので、Java の挙動の確認は別の作業です。

## 再生成

[overbooking-src/](https://github.com/tis-abe-akira/spring-tla-overbooking/tree/main/docs/statecharts/overbooking-src) に、図用の TLC 設定（定数は図用の小さい値）と、状態と矢印の表示ルール（`view-*.mjs`）があります。図は、pstack の statechart スキルのスクリプトで作りました。`spec/` のモデルと設定を同じフォルダに集めて実行します。

```bash
mkdir -p /tmp/sc && cp spec/OverbookingBug.tla spec/OverbookingSafe.tla docs/statecharts/overbooking-src/* /tmp/sc/ && cd /tmp/sc
sh <skill dir>/scripts/statechart OverbookingBug.tla --config OverbookingBug.cfg --view view-bug.mjs --out out-bug
sh <skill dir>/scripts/statechart SafeChart.tla --config SafeChart.cfg --view view-safe.mjs --out out-safe
```

SVG は、npm の `pele@1.9.0` で各 `chart.mmd` から作りました。
