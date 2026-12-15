import { n, marks } from "./view-common.mjs";
export const title = "ガードなしの予約 一般2人とVIP1人";
export const state = (v) => {
  const waiting = Object.values(v.pc).filter((p) => p === "CommitReservation").length;
  return `予約 ${n(v.reservations)} 件、確認済みで未確定 ${waiting} 人${marks(v)}`;
};
export const step = (a, f, t) => {
  const w = Object.keys(f.pc).find((k) => f.pc[k] !== t.pc[k]);
  if (!w) return "（全員終了）";
  const who = "誰か";
  if (t.pc[w] === "CommitReservation") return `${who}が残数を確認する`;
  return n(t.reservations) > n(f.reservations) ? `${who}が確認時の残数のまま予約を確定する` : `${who}が確認時の残数で断られる`;
};
