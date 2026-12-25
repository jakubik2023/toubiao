export function fmtAmount(v: any): string {
  if (v === null || v === undefined || v === '') return '';
  const n = Number(v); if (Number.isNaN(n)) return '';
  if (Math.abs(n) >= 10000) return (n / 10000).toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + ' 万元';
  return n.toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + ' 元';
}

export function toDate(s: any): Date | null {
  if (!s) return null;
  const m = String(s).match(/(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2}))?/);
  if (!m) return null;
  return new Date(+m[1], +m[2] - 1, +m[3], m[4] ? +m[4] : 23, m[5] ? +m[5] : 59);
}

export function daysLeft(s: any): number | null {
  const d = toDate(s); if (!d) return null;
  const now = new Date();
  const a = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const b = new Date(d.getFullYear(), d.getMonth(), d.getDate());
  const days = Math.round((b.getTime() - a.getTime()) / 86400000);
  if (days === 0 && d < now) return -0.5;
  return days;
}

export function short(s: any, n: number): string { s = s || ''; return String(s).length > n ? String(s).slice(0, n) + '…' : String(s); }
export function nowStr(): string { const d = new Date(); const p = (n: number) => n < 10 ? '0' + n : '' + n; return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes()); }
export function fmtDateTime(s: any): string { return s ? String(s).slice(0, 16) : '—'; }
export function fmtMd(s: any): string { return s ? String(s).slice(5, 16) : '—'; }
