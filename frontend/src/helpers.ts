export const money = (n: number | undefined) => new Intl.NumberFormat('ru-KG', {maximumFractionDigits:2}).format(n ?? 0) + ' сом';
export const day = () => new Intl.DateTimeFormat('sv-SE', {timeZone:'Asia/Bishkek'}).format(new Date());
export const dateTime = (s?: string | null) => s ? new Intl.DateTimeFormat('ru-RU', {dateStyle:'short',timeStyle:'short',timeZone:'Asia/Bishkek'}).format(new Date(s)) : '—';
export const dateOnly = (s?: string | null) => s ? s.split('-').reverse().join('.') : '—';
export const orderDue = (s: string) => s ? s+':00+06:00' : null;
export const params = (v: Record<string,string|number>) => '?' + new URLSearchParams(Object.entries(v).map(([k,n])=>[k,String(n)])).toString();
export function route(value: string): [string,number?] {
  const [path,id] = value.replace(/^#\/?/,'').split('/');
  const n=Number(id);
  return [ ['sales','stock','catalog','customers','report','staff'].includes(path) ? path : 'stock', Number.isSafeInteger(n)&&n>0?n:undefined ];
}
