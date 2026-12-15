import { n, marks } from "./view-common.mjs";
export const title = "ガード付きの予約 一般2人とVIP1人";
export const state = (v) =>
  `予約 ${n(v.reservations)} 件、処理中 ${v.activeCommits} 人${marks(v)}`;
export const step = (a, f, t) => {
  if (a === "Terminating") return "（全員終了）";
  return { Enqueue: "客が待機列に並ぶ", Admit: "待機列から処理枠をもらう", Read: "残数を確認する", CasCommit: n(t.reservations) > n(f.reservations) ? "予約を確定する" : "断られる、または競合で再試行", Release: "処理枠を返す" }[a] ?? a;
};
