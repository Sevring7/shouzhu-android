/* ============================================================
 * weekgrid.js — A4 八分格（1 格本周计划 + 7 格 周一~周日 × 早/中/晚）
 * 纯函数：周计算、空表、把规划落进表、任务增删改
 * ============================================================ */

const PERIODS = ["morning", "afternoon", "evening"];
const PERIOD_LABEL = { morning: "早", afternoon: "中", evening: "晚" };
const DOW_LABEL = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

function startOfWeek(d) {
  const x = new Date(d);
  x.setHours(0, 0, 0, 0);
  const dow = (x.getDay() + 6) % 7; // 周一=0
  x.setDate(x.getDate() - dow);
  return x;
}

function weekKey(d) {
  const s = startOfWeek(d);
  const y = s.getFullYear();
  const jan1 = new Date(y, 0, 1);
  const week = Math.floor(((s - startOfWeek(jan1)) / 86400000 + 7) / 7);
  return y + "-W" + String(week).padStart(2, "0");
}

function weekDays(d) {
  const s = startOfWeek(d);
  return DOW_LABEL.map((label, i) => {
    const x = new Date(s.getTime() + i * 86400000);
    return {
      key: ymd(x),
      dow: i,
      label,
      date: x,
    };
  });
}

function ymd(x) {
  const d = new Date(x);
  return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0");
}

function emptyWeek(d) {
  const days = {};
  weekDays(d).forEach((x) => {
    days[x.key] = { morning: [], afternoon: [], evening: [], important: false, notes: "" };
  });
  return { weekPlan: [], days };
}

let seq = 0;
function newTask(text, extra) {
  seq += 1;
  return Object.assign({ id: "t" + Date.now().toString(36) + seq.toString(36), text: String(text || ""), done: false, minutes: null, auto: false }, extra || {});
}

/** 把 plan() 里某周的块落进表：同一天按顺序分到早/中/晚 */
function materializeWeek(planMap, d, opts) {
  const w = emptyWeek(d);
  const blockMinutes = (opts && opts.blockMinutes) || null;
  weekDays(d).forEach((day) => {
    const blocks = (planMap && planMap[day.key]) || [];
    blocks.forEach((b, i) => {
      const period = i === 0 ? "morning" : i === 1 ? "afternoon" : "evening";
      w.days[day.key][period].push(
        newTask(b.title, { minutes: b.minutes || blockMinutes, auto: true, deadlineId: b.deadlineId, blockUid: b.uid || null })
      );
    });
  });
  return w;
}

/** 统计：完成数 / 未完成（过期未完成） */
function weekStats(w, todayKey) {
  let done = 0, total = 0, overdue = 0;
  (w.weekPlan || []).forEach((t) => { total++; if (t.done) done++; });
  Object.keys(w.days || {}).forEach((k) => {
    const day = w.days[k];
    PERIODS.forEach((p) => {
      (day[p] || []).forEach((t) => {
        total++;
        if (t.done) done++;
        else if (k < todayKey) overdue++;
      });
    });
  });
  return { done, total, overdue };
}

const WeekGrid = {
  PERIODS, PERIOD_LABEL, DOW_LABEL,
  startOfWeek, weekKey, weekDays, emptyWeek, newTask, materializeWeek, weekStats, ymd,
};

if (typeof module !== "undefined" && module.exports) module.exports = WeekGrid;
if (typeof window !== "undefined") window.WeekGrid = WeekGrid;
