import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import AdminLayout from '@/layouts/AdminLayout.vue';

// 旧版前端使用 hash 路由，入口页先把 #/xxx 转成 history 路径，兼容旧链接与通知跳转。
if (window.location.hash.startsWith('#/')) {
  const raw = window.location.hash.slice(1);
  window.history.replaceState(null, '', raw);
}

const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: () => import('@/pages/Login.vue'), meta: { public: true } },
  {
    path: '/', component: AdminLayout, redirect: '/dashboard',
    children: [
      { path: 'dashboard', name: 'dashboard', component: () => import('@/pages/Dashboard.vue'), meta: { title: '工作台', module: 'dashboard' } },
      { path: 'notifications', name: 'notifications', component: () => import('@/pages/Notifications.vue'), meta: { title: '通知中心', module: 'dashboard' } },
      { path: 'account', name: 'account', component: () => import('@/pages/Account.vue'), meta: { title: '我的账号', module: 'dashboard' } },

      { path: 'notices', name: 'notices', component: () => import('@/pages/Notices.vue'), meta: { title: '标讯中心', module: 'notices' } },
      { path: 'notices/:id', name: 'notice-detail', component: () => import('@/pages/NoticeDetail.vue'), meta: { title: '标讯详情', module: 'notices' } },

      { path: 'projects', name: 'projects', component: () => import('@/pages/Projects.vue'), meta: { title: '投标项目', module: 'projects' } },
      { path: 'projects/new', name: 'project-new', component: () => import('@/pages/ProjectEdit.vue'), meta: { title: '新建投标项目', module: 'projects' } },
      { path: 'projects/:id', name: 'project-detail', component: () => import('@/pages/ProjectDetail.vue'), meta: { title: '项目概览', module: 'projects' } },
      { path: 'projects/:id/edit', name: 'project-edit', component: () => import('@/pages/ProjectEdit.vue'), meta: { title: '编辑项目', module: 'projects' } },
      { path: 'projects/:id/tender', name: 'project-tender', component: () => import('@/pages/TenderDocs.vue'), meta: { title: '招标文件与清单', module: 'projects' } },
      { path: 'projects/:id/checklist', name: 'project-checklist', component: () => import('@/pages/Checklist.vue'), meta: { title: '投标清单', module: 'projects' } },
      { path: 'projects/:id/bid', name: 'project-bid', component: () => import('@/pages/BidEditor.vue'), meta: { title: '标书编写', module: 'projects' } },
      { path: 'projects/:id/check', name: 'project-check', component: () => import('@/pages/Compliance.vue'), meta: { title: '合规体检', module: 'projects' } },
      { path: 'projects/:id/submit', name: 'project-submit', component: () => import('@/pages/Submit.vue'), meta: { title: '审核与投递', module: 'projects' } },

      { path: 'library', name: 'library', component: () => import('@/pages/Library.vue'), meta: { title: '企业资料库', module: 'library' } },
      { path: 'library/new', name: 'library-new', component: () => import('@/pages/LibraryEdit.vue'), meta: { title: '新增资料', module: 'library' } },
      { path: 'library/:id', name: 'library-detail', component: () => import('@/pages/LibraryDetail.vue'), meta: { title: '资料详情', module: 'library' } },
      { path: 'library/:id/edit', name: 'library-edit', component: () => import('@/pages/LibraryEdit.vue'), meta: { title: '编辑资料', module: 'library' } },
      { path: 'companies', name: 'companies', component: () => import('@/pages/Companies.vue'), meta: { title: '企业主体', module: 'library' } },
      { path: 'companies/new', name: 'company-new', component: () => import('@/pages/CompanyEdit.vue'), meta: { title: '新建主体', module: 'library' } },
      { path: 'companies/:id', name: 'company-detail', component: () => import('@/pages/CompanyDetail.vue'), meta: { title: '主体概览', module: 'library' } },
      { path: 'companies/:id/edit', name: 'company-edit', component: () => import('@/pages/CompanyEdit.vue'), meta: { title: '编辑主体', module: 'library' } },
      { path: 'subscriptions', name: 'subscriptions', component: () => import('@/pages/Subscriptions.vue'), meta: { title: '订阅规则', module: 'library' } },
      { path: 'subscriptions/new', name: 'subscription-new', component: () => import('@/pages/SubscriptionEdit.vue'), meta: { title: '新增订阅规则', module: 'library' } },
      { path: 'subscriptions/:id/edit', name: 'subscription-edit', component: () => import('@/pages/SubscriptionEdit.vue'), meta: { title: '编辑订阅规则', module: 'library' } },
      { path: 'accounts', name: 'accounts', component: () => import('@/pages/Accounts.vue'), meta: { title: '平台账号与 CA', module: 'library' } },
      { path: 'accounts/new', name: 'account-new', component: () => import('@/pages/AccountEdit.vue'), meta: { title: '新增平台账号', module: 'library' } },
      { path: 'accounts/:id/edit', name: 'account-edit', component: () => import('@/pages/AccountEdit.vue'), meta: { title: '编辑平台账号', module: 'library' } },

      { path: 'stats', name: 'stats', component: () => import('@/pages/Stats.vue'), meta: { title: '数据看板', module: 'stats' } },
      { path: 'sources', name: 'sources', component: () => import('@/pages/Sources.vue'), meta: { title: '采集来源', module: 'sources' } },
      { path: 'sources/new', name: 'source-new', component: () => import('@/pages/SourceEdit.vue'), meta: { title: '新增采集来源', module: 'sources' } },
      { path: 'sources/:id', name: 'source-edit', component: () => import('@/pages/SourceEdit.vue'), meta: { title: '编辑采集来源', module: 'sources' } },

      { path: 'settings', redirect: (to) => { const map: Record<string, string> = { ai: 'llm', crawl: 'crawl', notify: 'notify', users: 'users', audit: 'audit' }; return '/settings/' + (map[String(to.query.tab || 'ai')] || 'llm'); } },
      { path: 'settings/llm', name: 'settings-llm', component: () => import('@/pages/SettingsLlm.vue'), meta: { title: 'AI 模型', module: 'settings', admin: true } },
      { path: 'settings/crawl', name: 'settings-crawl', component: () => import('@/pages/SettingsCrawl.vue'), meta: { title: '采集与提醒', module: 'settings', admin: true } },
      { path: 'settings/notify', name: 'settings-notify', component: () => import('@/pages/SettingsNotify.vue'), meta: { title: '群机器人推送', module: 'settings', admin: true } },
      { path: 'settings/users', name: 'settings-users', component: () => import('@/pages/SettingsUsers.vue'), meta: { title: '用户与角色', module: 'settings', admin: true } },
      { path: 'settings/audit', name: 'settings-audit', component: () => import('@/pages/SettingsAudit.vue'), meta: { title: '操作日志', module: 'settings', admin: true } },
    ],
  },
  { path: '/:pathMatch(.*)*', name: 'not-found', component: () => import('@/pages/NotFound.vue'), meta: { public: true } },
];

const router = createRouter({ history: createWebHistory(), routes, scrollBehavior: () => ({ top: 0 }) });

const settingsTab: Record<string, string> = { ai: 'llm', crawl: 'crawl', notify: 'notify', users: 'users', audit: 'audit' };
const projectTab: Record<string, string> = { overview: '', tender: '/tender', doc: '/bid', check: '/check', submit: '/submit' };

router.beforeEach(async (to) => {
  // 旧链接重定向：/settings?tab=xxx 与 /projects/:id?tab=xxx
  if (to.path === '/settings') {
    const t = String(to.query.tab || 'ai');
    return { path: '/settings/' + (settingsTab[t] || 'llm') };
  }
  const pm = to.path.match(/^\/projects\/(\d+)$/);
  if (pm && to.query.tab) {
    const t = String(to.query.tab);
    if (t !== 'overview' && projectTab[t]) return { path: '/projects/' + pm[1] + projectTab[t] };
    return { path: to.path };
  }
  const auth = useAuthStore();
  if (to.meta.public) {
    if (to.path === '/login') { await auth.boot(); if (auth.me) return { path: '/dashboard' }; }
    return true;
  }
  await auth.boot();
  if (!auth.me) return { path: '/login', query: to.fullPath !== '/dashboard' ? { redirect: to.fullPath } : {} };
  if (to.meta.admin && !auth.can('admin')) return { path: '/dashboard' };
  return true;
});

export default router;
