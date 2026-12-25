import { defineStore } from 'pinia';
import { get, post } from '@/api/http';

export const useAuthStore = defineStore('auth', {
  state: () => ({
    me: null as any,
    roles: {} as Record<string, string>,
    systemName: 'AI智能投标系统',
    llmEnabled: false,
    desktop: false,
    dataDir: '',
    companies: [] as any[],
    cid: 0,
    ready: false,
    booted: false,
  }),
  getters: {
    role: s => s.me?.role || '',
    roleName(): string { return this.roles[this.me?.role] || ''; },
  },
  actions: {
    async boot(force = false) {
      if (this.booted && !force) return this.me;
      try {
        const d = await get<any>('/api/auth/me', { allow401: true, quiet: true });
        this.me = d.user; this.roles = d.roles || {}; this.systemName = d.system_name || this.systemName;
        this.llmEnabled = !!d.llm_enabled; this.desktop = !!d.desktop; this.dataDir = d.data_dir || '';
        document.title = this.systemName;
        await this.loadCompanies();
      } catch (e) { this.me = null; }
      this.ready = true; this.booted = true;
      return this.me;
    },
    async login(username: string, password: string, captchaId: string, captchaCode: string) {
      await post('/api/auth/login', {
        username, password, captcha_id: captchaId, captcha_code: captchaCode,
      }, { allow401: true, quiet: true });
      this.booted = false;
      await this.boot(true);
    },
    async logout() {
      try { await post('/api/auth/logout'); } catch {}
      this.me = null; this.companies = []; this.booted = true; this.ready = true;
    },
    async loadCompanies() {
      try {
        const list = await get<any[]>('/api/companies', { quiet: true });
        this.companies = list || [];
      } catch { this.companies = []; }
      let saved = 0; try { saved = Number(localStorage.getItem('bid_cid') ?? '0') || 0; } catch {}
      if (!this.companies.some(c => c.id === this.cid)) {
        this.cid = this.companies.some(c => c.id === saved) ? saved : 0;
      }
      return this.companies;
    },
    setCompany(id: number) { this.cid = id; try { localStorage.setItem('bid_cid', String(id)); } catch {} },
    can(...roles: string[]): boolean {
      const r = this.me?.role;
      if (r === 'admin') return true;
      return roles.includes(r);
    },
    companyName(id: any): string {
      const c = this.companies.find(x => x.id === id);
      return c ? (c.short_name || c.name) : '';
    },
  },
});
