# 状態遷移図（居眠り床屋）

`spec/BarberBug.tla` と `spec/BarberSafe.tla` を、図用に小さくした定数（待合 1 脚、客 2 人、INVARIANT のみ）で TLC にかけ、`view.mjs` のラベルで Mermaid にしたもの。

| ファイル | 内容 |
| --- | --- |
| `BarberBug.chart.svg` | バグあり版の図（画像） |
| `BarberSafe.chart.svg` | 修正版の図（画像） |
| `BarberBug.chart.mmd` / `BarberBug.report.md` | バグあり版。`NoSleepingWithWaiting` が破れる経路（3 ステップ）を含む |
| `BarberSafe.chart.mmd` / `BarberSafe.report.md` | 修正版。5 つのルールがすべて成り立つ |
| `*.cfg` | 図用の TLC 設定（`spec/` の設定より小さい） |
| `view.mjs` | 状態と矢印の読みやすい名前 |

`NoDeadlock` の違反は、客が全員帰って床屋が寝る正しい終了状態を TLC が数えたもので、バグではない。

再生成は、statechart スキルのスクリプトで `--view view.mjs` を指定し、`.tla` は `../spec/` のものを同じフォルダに置いて実行する。
