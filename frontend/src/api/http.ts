import axios, { AxiosError, type AxiosRequestConfig } from 'axios';
import { ElMessage } from 'element-plus';

export interface RequestOptions extends AxiosRequestConfig { quiet?: boolean; allow401?: boolean; raw?: boolean; }

const client = axios.create({ baseURL: '', withCredentials: true, timeout: 120000 });

export function errorMessage(e: unknown): string {
  const err = e as AxiosError<any>;
  const d = err?.response?.data;
  if (d && typeof d === 'object' && d.detail) return typeof d.detail === 'string' ? d.detail : JSON.stringify(d.detail);
  if (typeof d === 'string' && d.trim()) return d;
  if (err?.code === 'ECONNABORTED') return '请求超时，请稍后重试';
  if (err?.message) return err.message;
  return '请求失败';
}

export async function request<T = any>(method: string, url: string, body?: any, opts: RequestOptions = {}): Promise<T> {
  const cfg: RequestOptions = { method, url, ...opts };
  if (body !== undefined && body !== null) { cfg.data = body; }
  try {
    const r = await client.request(cfg);
    if (opts.raw) return r as any;
    return r.data as T;
  } catch (e) {
    const err = e as AxiosError<any>;
    if (err.response?.status === 401 && !opts.allow401) {
      window.dispatchEvent(new CustomEvent('auth-expired'));
    }
    if (!opts.quiet) ElMessage.error({ message: errorMessage(e), duration: 5000 });
    throw new Error(errorMessage(e));
  }
}
export const get = <T = any>(u: string, o?: RequestOptions) => request<T>('GET', u, null, o);
export const post = <T = any>(u: string, b: any = {}, o?: RequestOptions) => request<T>('POST', u, b, o);
export const put = <T = any>(u: string, b: any = {}, o?: RequestOptions) => request<T>('PUT', u, b, o);
export const del = <T = any>(u: string, o?: RequestOptions) => request<T>('DELETE', u, null, o);

export function qs(obj: Record<string, any>): string {
  const p: string[] = [];
  Object.entries(obj || {}).forEach(([k, v]) => {
    if (v !== '' && v !== null && v !== undefined) p.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)));
  });
  return p.length ? '?' + p.join('&') : '';
}

export async function upload(file: File, kind = '') {
  const fd = new FormData();
  fd.append('file', file);
  fd.append('kind', kind);
  return request<any>('POST', '/api/files', fd);
}

export async function download(url: string, filename?: string) {
  const r = await request<any>('GET', url, null, { raw: true, responseType: 'blob' });
  const cd = r.headers?.get?.('content-disposition') || '';
  const m = cd.match(/filename\*=utf-8''([^;]+)/i) || cd.match(/filename="?([^";]+)"?/i);
  let name = filename || '下载文件';
  if (m) { try { name = decodeURIComponent(m[1]); } catch { name = m[1]; } }
  const a = document.createElement('a');
  a.href = URL.createObjectURL(r.data); a.download = name; document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
}

export async function pickFiles(multiple = false, accept = ''): Promise<File[]> {
  return new Promise(resolve => {
    const inp = document.createElement('input');
    inp.type = 'file'; inp.multiple = multiple; inp.accept = accept;
    inp.addEventListener('change', () => resolve(Array.from(inp.files || [])));
    inp.click();
  });
}
