---- MODULE SafeChart ----
EXTENDS OverbookingSafe
\* 図用: 読み取り途中のローカル変数は同じ状態にまとめる。誰がどの段階かは残す
ChartView == <<pc, reservedCount, reservations, waitQueue, activeCommits>>
====
