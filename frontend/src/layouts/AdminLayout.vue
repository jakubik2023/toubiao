<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessageBox } from 'element-plus';
import { Bell, Collection, DataAnalysis, Document, FolderOpened, HomeFilled, Monitor, OfficeBuilding, Setting, User, ArrowLeft, ArrowRight, ArrowDown, ArrowRight as ChevronRight, Tickets } from '@element-plus/icons-vue';
import { useAuthStore } from '@/stores/auth';
import { get } from '@/api/http';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();

const modules = computed(() => {
  const list: any[] = [
    { key: 'dashboard', label: '工作台', icon: HomeFilled, to: '/dashboard' },
    { key: 'notices', label: '标讯中心', icon: Tickets, to: '/notices', badge: 'matches' },
    { key: 'projects', label: '投标项目', icon: FolderOpened, to: '/projects' },
    { key: 'library', label: '企业资料', icon: OfficeBuilding, to: '/library' },
    { key: 'stats', label: '数据看板', icon: DataAnalysis, to: '/stats' },
    { key: 'sources', label: '采集来源', icon: Monitor, to: '/sources' },
    { key: 'settings', label: '系统设置', icon: Setting, to: '/settings/llm', roles: ['admin'] },
  ];
  return list.filter(m => !m.roles || auth.can(...m.roles));
});
const childrenMap: Record<string, any[]> = {
  dashboard: [ { label: '工作台', to: '/dashboard' }, { label: '通知中心', to: '/notifications' }, { label: '我的账号', to: '/account' } ],
  notices: [ { label: '全部标讯', to: '/notices' } ],
  projects: [ { label: '投标项目', to: '/projects' } ],
  library: [ { label: '资料库', to: '/library' }, { label: '企业主体', to: '/companies' }, { label: '订阅规则', to: '/subscriptions' }, { label: '平台账号与 CA', to: '/accounts' } ],
  stats: [ { label: '数据看板', to: '/stats' } ],
  sources: [ { label: '采集来源', to: '/sources' } ],
  settings: [ { label: 'AI 模型', to: '/settings/llm' }, { label: '采集与提醒', to: '/settings/crawl' }, { label: '群机器人推送', to: '/settings/notify' }, { label: '用户与角色', to: '/settings/users' }, { label: '操作日志', to: '/settings/audit' } ],
};
const moduleKey = computed(() => (route.meta.module as string) || 'dashboard');
const moduleLabel = computed(() => modules.value.find(m => m.key === moduleKey.value)?.label || '工作台');
const children = computed(() => childrenMap[moduleKey.value] || []);
const showPanel = computed(() => ['library', 'settings'].includes(moduleKey.value));

const collapsed = ref(localStorage.getItem('tg_panel_collapsed') === '1');
watch(collapsed, v => localStorage.setItem('tg_panel_collapsed', v ? '1' : '0'));
const branchOpen = reactive<Record<string, boolean>>({});
watch(moduleKey, k => { if (branchOpen[k] === undefined) branchOpen[k] = true; }, { immediate: true });

const title = computed(() => (route.meta.title as string) || moduleLabel.value || '');
const unread = ref(0);
const matchesNew = ref(0);
let timer: any = null;
async function refreshBell() {
  try { const d = await get<any>('/api/notifications?unread=1', { quiet: true }); unread.value = d.unread || 0; } catch {}
  try { const d = await get<any>('/api/stats/dashboard', { quiet: true }); matchesNew.value = d.matches_new || 0; } catch {}
}
onMounted(() => { refreshBell(); timer = setInterval(refreshBell, 60000); });
onUnmounted(() => { if (timer) clearInterval(timer); });
watch(() => route.fullPath, refreshBell);

function go(path: string) { router.push(path); }
function active(path: string) {
  if (path === '/notices') return route.path === '/notices' || route.path.startsWith('/notices/');
  if (path === '/projects') return route.path === '/projects' || route.path.startsWith('/projects/');
  if (path === '/library') return route.path === '/library' || route.path.startsWith('/library/');
  if (path === '/companies') return route.path === '/companies' || route.path.startsWith('/companies/');
  if (path === '/subscriptions') return route.path.startsWith('/subscriptions');
  if (path === '/accounts') return route.path.startsWith('/accounts');
  if (path === '/sources') return route.path === '/sources' || route.path.startsWith('/sources/');
  if (path === '/settings/llm') return route.path === '/settings/llm' || route.path === '/settings';
  return route.path === path;
}
async function logout() {
  try {
    await ElMessageBox.confirm('退出后需要重新登录。', '退出登录', { confirmButtonText: '退出登录', cancelButtonText: '取消', type: 'warning' });
  } catch { return; }
  await auth.logout();
  router.push('/login');
}
</script>

<template>
  <div class="app-shell">
    <aside class="rail" aria-label="主导航">
      <div class="rail-brand" title="AI智能投标系统">标</div>
      <button v-for="m in modules" :key="m.key" class="rail-item" :class="{ active: moduleKey === m.key }" :title="m.label" @click="go(m.to)">
        <el-icon><component :is="m.icon" /></el-icon>
        <span>{{ m.label }}</span>
        <span v-if="m.badge === 'matches' && matchesNew > 0" style="position:absolute;margin-left:34px;margin-top:-30px;background:var(--tg-danger);color:#fff;border-radius:9px;font-size:10px;line-height:16px;min-width:16px;padding:0 4px;text-align:center">{{ matchesNew > 99 ? '99+' : matchesNew }}</span>
      </button>
      <div class="rail-foot">
        <el-icon title="通知" @click="go('/notifications')"><Bell /></el-icon>
        <el-icon title="我的账号" @click="go('/account')"><User /></el-icon>
      </div>
    </aside>

    <aside v-if="showPanel" class="subpanel" :class="{ collapsed }">
      <template v-if="!collapsed">
        <div class="subpanel-title">{{ moduleLabel }}</div>
        <div v-if="children.length > 1">
          <button class="subgroup-head" :aria-expanded="branchOpen[moduleKey] !== false" @click="branchOpen[moduleKey] = branchOpen[moduleKey] === false">
            <span>功能菜单</span>
            <el-icon><component :is="branchOpen[moduleKey] === false ? ChevronRight : ArrowDown" /></el-icon>
          </button>
          <template v-if="branchOpen[moduleKey] !== false">
            <router-link v-for="c in children" :key="c.to" class="subitem" :class="{ active: active(c.to) }" :to="c.to">{{ c.label }}</router-link>
          </template>
        </div>
        <template v-else>
          <router-link v-for="c in children" :key="c.to" class="subitem" :class="{ active: active(c.to) }" :to="c.to">{{ c.label }}</router-link>
        </template>
      </template>
      <el-icon v-else title="展开导航" style="cursor:pointer;margin-top:4px" @click="collapsed = false"><ArrowRight /></el-icon>
    </aside>

    <div class="main-col">
      <header class="topbar">
        <el-button v-if="!showPanel" link @click="go('/dashboard')"><el-icon><HomeFilled /></el-icon></el-button>
        <el-button v-else-if="collapsed" link title="展开导航" @click="collapsed = false"><el-icon><ArrowRight /></el-icon></el-button>
        <span class="page-title">{{ title }}</span>
        <span class="spacer" />
        <span class="bell" title="通知" @click="go('/notifications')"><el-icon><Bell /></el-icon><span>通知</span><span v-if="unread > 0" class="badge">{{ unread > 99 ? '99+' : unread }}</span></span>
        <el-dropdown trigger="click">
          <el-button text>{{ auth.me?.display_name || auth.me?.username }}（{{ auth.roleName }}）<el-icon class="el-icon--right"><ArrowDown /></el-icon></el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item @click="go('/account')">我的账号</el-dropdown-item>
              <el-dropdown-item divided @click="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </header>
      <main class="content">
        <div class="content-inner">
          <router-view />
        </div>
      </main>
    </div>
  </div>
</template>
