const CAP = 1, MAX = 2; // Capacity=1, OverbookingLimit=1 in the chart configs
const n = (o) => Object.keys(o).length;
const recs = (v) => Object.values(v.reservations);
const marks = (v) => {
  const r = recs(v);
  const guests = r.map((x) => x.guest);
  const m = [];
  if (r.length > MAX) m.push("上限超過");
  if (r.some((x, i) => i >= CAP && x.tier === "STANDARD")) m.push("予備枠に一般客");
  if (new Set(guests).size < guests.length) m.push("同じ人が重複");
  return m.length ? "【" + m.join("・") + "】" : "";
};
export { n, recs, marks, CAP, MAX };
