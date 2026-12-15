const n = (q) => Object.keys(q).length;
const bpc = (v) => v.pc.barber;
export const title = "居眠り床屋 待合1脚 客2人";
export const state = (v) => {
  const w = n(v.queue);
  const wait = w ? `待合に ${w} 人` : "待合は空";
  const b = { Check: "床屋は待合を確認中", GoToSleep: "床屋は寝ようとしている", Sleep: v.barber === "sleeping" ? "床屋は寝ている" : "床屋は起こされた", Finish: "散髪中" }[bpc(v)];
  return `${b}、${wait}`;
};
export const group = (v) => (bpc(v) === "Finish" ? "working" : bpc(v) === "Sleep" || bpc(v) === "GoToSleep" ? "sleeping" : "idle");
export const step = (a, f, t) => {
  if (a.startsWith("Customer") || a.startsWith("Arrive")) return t.cust && Object.values(t.cust).filter((x) => x === "left").length > Object.values(f.cust).filter((x) => x === "left").length ? "客が来るが満席で帰る" : "客が来て座る";
  return { Check: n(f.queue) ? "床屋が先頭の客を呼ぶ" : "待合が空だと確認する", GoToSleep: "床屋が寝る", Sleep: n(f.queue) ? "起こされて客を呼ぶ" : "起きたが待合は空、また寝る", Finish: "散髪が終わる" }[a] ?? (a === "Terminating" ? "（終了）" : a);
};
export const colors = { idle: "blue", sleeping: "purple", working: "teal" };
