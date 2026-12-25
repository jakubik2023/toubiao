<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { Check, Refresh } from '@element-plus/icons-vue';
import { get, post } from '@/api/http';
import { fmtDateTime, short } from '@/utils/format';
import PageHeader from '@/components/PageHeader.vue';

interface NoteItem {
  id: number;
  title: string;
  body?: string;
  link?: string;
  kind?: string;
  read?: number | boolean;
  created_at?: string;
}

const KIND_LABELS: Record<string, string> = {
  match: '匹配通知',
  digest: '每日早报',
  deadline: '节点提醒',
  expire: '到期提醒',
  bond: '保证金提醒',
  assign: '指派通知',
  review: '审核通知',
  warning: '预警通知',
  info: '系统通知',
};

const router = useRouter();
const items = ref<NoteItem[]>([]);
const unread = ref(0);
const filterMode = ref<string>('all');
const loading = ref(false);
const loaded = ref(false);
const failed = ref(false);
const markingAll = ref(false);
let timer: ReturnType<typeof setInterval> | null = null;

function kindText(kind?: string): string {
  if (!kind) return '';
  return KIND_LABELS[kind] || kind;
}

async function load(silent = false) {
  if (!silent) { loading.value = true; failed.value = false; }
  try {
    const d = await get<any>('/api/notifications' + (filterMode.value === 'unread' ? '?unread=1' : ''), { quiet: silent });
    items.value = d.items || [];
    unread.value = Number(d.unread) || 0;
    loaded.value = true;
    failed.value = false;
  } catch {
    if (!silent && !loaded.value) failed.value = true;
  } finally {
    if (!silent) loading.value = false;
  }
}

function applyRead(n: NoteItem) {
  n.read = 1;
  unread.value = Math.max(0, unread.value - 1);
  if (filterMode.value === 'unread') items.value = items.value.filter(x => x.id !== n.id);
}

async function markOne(n: NoteItem) {
  if (n.read) return;
  try {
    await post('/api/notifications/read', { ids: [n.id] });
    applyRead(n);
  } catch { /* 错误已由 http 层提示 */ }
}

async function openNote(n: NoteItem) {
  if (!n.read) {
    try {
      await post('/api/notifications/read', { ids: [n.id] });
      applyRead(n);
    } catch { /* 错误已由 http 层提示 */ }
  }
  if (n.link) {
    const link = String(n.link).replace(/^#/, '');
    router.push(link.startsWith('/') ? link : '/' + link);
  }
}

async function markAll() {
  if (markingAll.value || unread.value === 0) return;
  markingAll.value = true;
  try {
    await post('/api/notifications/read', {});
    unread.value = 0;
    if (filterMode.value === 'unread') items.value = [];
    else items.value.forEach(n => { n.read = 1; });
    ElMessage.success('已全部标为已读');
    await load(true);
  } catch { /* 错误已由 http 层提示 */ } finally {
    markingAll.value = false;
  }
}

function onVisibility() {
  if (!document.hidden) load(true);
}

watch(filterMode, () => load());
onMounted(() => {
  load();
  timer = setInterval(() => { if (!document.hidden) load(true); }, 60000);
  document.addEventListener('visibilitychange', onVisibility);
});
onUnmounted(() => {
  if (timer) clearInterval(timer);
  document.removeEventListener('visibilitychange', onVisibility);
});
</script>

<template>
  <div>
    <PageHeader title="通知中心" sub="系统提醒、每日早报与到期预警，点击通知可直接跳转到对应页面">
      <el-button :loading="loading" @click="load()"><el-icon><Refresh /></el-icon>刷新</el-button>
      <el-button type="primary" :loading="markingAll" :disabled="unread === 0" @click="markAll">全部已读</el-button>
    </PageHeader>

    <div class="toolbar">
      <el-radio-group v-model="filterMode">
        <el-radio-button value="all">全部</el-radio-button>
        <el-radio-button value="unread">未读（{{ unread }}）</el-radio-button>
      </el-radio-group>
      <span class="hint">共 {{ items.length }} 条</span>
      <span class="spacer" />
      <span class="hint">{{ filterMode === 'unread' ? '仅显示未读通知' : '显示最近 60 条通知' }}</span>
    </div>

    <div v-if="!loaded && loading" class="page-card"><div class="empty-box">加载中…</div></div>
    <div v-else-if="!loaded && failed" class="page-card">
      <div class="empty-box">
        <b>加载失败</b>
        <div class="mt"><el-button @click="load()">重试</el-button></div>
      </div>
    </div>
    <div v-else-if="items.length" class="page-card" style="padding-top:2px;padding-bottom:2px">
      <div v-for="n in items" :key="n.id" class="notice-row note-item" :class="{ unread: !n.read }" @click="openNote(n)">
        <span class="dot" :class="{ blue: !n.read }" style="margin-top:8px;flex:none" />
        <div class="grow" style="min-width:0">
          <div class="notice-title">{{ n.title }}</div>
          <div v-if="n.body" class="note-body">{{ short(n.body, 240) }}</div>
          <div class="notice-meta">
            <span>{{ fmtDateTime(n.created_at) }}</span>
            <span v-if="kindText(n.kind)">{{ kindText(n.kind) }}</span>
            <span v-if="!n.read" class="unread-mark">未读</span>
            <span v-if="n.link" class="link-mark">点击查看</span>
          </div>
        </div>
        <div class="note-actions" @click.stop>
          <el-button v-if="!n.read" size="small" text type="primary" @click="markOne(n)"><el-icon><Check /></el-icon>标为已读</el-button>
          <el-button v-if="n.link" size="small" text @click="openNote(n)">查看</el-button>
        </div>
      </div>
    </div>
    <div v-else class="page-card">
      <div class="empty-box">
        <b>{{ filterMode === 'unread' ? '没有未读通知' : '没有通知' }}</b>
      </div>
    </div>
  </div>
</template>

<style scoped>
.note-item { cursor: pointer; }
.note-item.unread .notice-title { font-weight: 600; }
.note-body { margin-top: 4px; font-size: 12px; line-height: 20px; color: var(--tg-text-3); white-space: pre-wrap; word-break: break-word; }
.unread-mark { color: var(--tg-blue); }
.note-actions { flex: none; display: flex; align-items: center; gap: 4px; }
</style>
