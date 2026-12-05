/* ============================================================
 * sync.js — 多端合并（纯函数，手机/电脑同步用）
 * 规则：能合并的合并（取更多/更晚），冲突时本地优先
 * ============================================================ */

function num(x, d = 0) {
  const n = Number(x);
  return Number.isFinite(n) ? n : d;
}

/** 截止任务：按 id 合并，完成状态优先，剩余量取更小（做得更多） */
function mergeDeadlines(a = [], b = []) {
  const map = new Map();
  const put = (d) => {
    if (!d || !d.id) return;
    const prev = map.get(d.id);
    if (!prev) { map.set(d.id, { ...d }); return; }
    const merged = { ...prev, ...d };
    merged.done = !!(prev.done || d.done);
    merged.remainingMin = merged.done ? 0 : Math.min(num(prev.remainingMin), num(d.remainingMin));
    merged.priority = Math.max(num(prev.priority, 3), num(d.priority, 3));
    merged.chunk = num(d.chunk) || num(prev.chunk) || 45;
    merged.updatedAt = Math.max(num(prev.updatedAt), num(d.updatedAt));
    map.set(d.id, merged);
  };
  a.forEach(put);
  b.forEach(put);
  return Array.from(map.values());
}

/** 每日记录：手机时长取有值的一方（都有一天优先本地），专注取 max，完成取 max，应用按时长 max */
function mergeCheckins(a = {}, b = {}) {
  const out = {};
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]);
  keys.forEach((k) => {
    const x = a[k] || {};
    const y = b[k] || {};
    const done = { ...(x.done || {}) };
    Object.keys(y.done || {}).forEach((id) => { done[id] = Math.max(num(done[id]), num(y.done[id])); });

    const apps = new Map();
    [...(x.apps || []), ...(y.apps || [])].forEach((app) => {
      if (!app || !app.name) return;
      const prev = apps.get(app.name);
      apps.set(app.name, { name: app.name, minutes: Math.max(num(prev && prev.minutes), num(app.minutes)) });
    });

    const phoneH = x.phoneH != null ? x.phoneH : (y.phoneH != null ? y.phoneH : null);
    out[k] = {
      phoneH,
      focusMin: Math.max(num(x.focusMin), num(y.focusMin)),
      done,
      apps: Array.from(apps.values()).sort((m, n) => n.minutes - m.minutes),
    };
  });
  return out;
}

/** 专注记录：按 日期+开始+标题 去重，取更长的一条 */
function mergeSessions(a = [], b = []) {
  const map = new Map();
  [...a, ...b].forEach((s) => {
    if (!s || !s.date) return;
    const key = `${s.date}|${s.start || ""}|${s.title || ""}`;
    const prev = map.get(key);
    if (!prev) { map.set(key, { ...s }); return; }
    if (num(s.minutes) > num(prev.minutes)) map.set(key, { ...prev, ...s });
    else if (!prev.note && s.note) map.set(key, { ...prev, note: s.note });
  });
  return Array.from(map.values()).sort((x, y) => (x.date + x.start).localeCompare(y.date + y.start));
}

/** 按天的自定义块：同一天本地优先 */
function mergeByDate(local = {}, remote = {}) {
  const out = { ...remote };
  Object.keys(local || {}).forEach((k) => {
    if ((local[k] || []).length) out[k] = local[k];
  });
  return out;
}

/** 主合并：local 优先 */
function mergeStates(local, remote) {
  const L = local || {};
  const R = remote || {};
  return {
    settings: { ...(R.settings || {}), ...(L.settings || {}) },
    deadlines: mergeDeadlines(R.deadlines || [], L.deadlines || []),
    checkins: mergeCheckins(R.checkins || {}, L.checkins || {}),
    history: { ...(R.history || {}), ...(L.history || {}) },
    sessions: mergeSessions(R.sessions || [], L.sessions || []),
    custom: mergeByDate(L.custom, R.custom),
    planBlocks: { ...(R.planBlocks || {}), ...(L.planBlocks || {}) },
    todayPlan:
      L.todayPlan && R.todayPlan && L.todayPlan.date === R.todayPlan.date
        ? (L.todayPlan.blocks || []).length >= (R.todayPlan.blocks || []).length ? L.todayPlan : R.todayPlan
        : (L.todayPlan || R.todayPlan || null),
    focus: null,
  };
}

const Sync = { mergeStates, mergeDeadlines, mergeCheckins, mergeSessions, mergeByDate };

if (typeof module !== "undefined" && module.exports) module.exports = Sync;
if (typeof window !== "undefined") window.Sync = Sync;
