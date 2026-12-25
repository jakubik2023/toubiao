<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { errorMessage, get, post, put, qs } from '@/api/http';
import { fmtMd, nowStr, short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';

const auth = useAuthStore();
const jobs = useJobsStore();
const router = useRouter();

const TYPE_FALLBACK: Record<string, string> = {
  ccgp_list: '中国政府采购网·栏目列表',
  ccgp_search: '中国政府采购网·关键词搜索（低频）',
  ggzy: '全国公共资源交易平台（实验性）',
  custom_list: '自定义列表页（省市交易中心/企业采购平台）',
};

const loading = ref(false);
const loaded = ref(false);
const error = ref('');
const meta = ref<any>({});
const sources = ref<any[]>([]);
const runCounts = ref<Record<string, number | null>>({});
const togglingId = ref<number | null>(null);
const resumingId = ref<number | null>(null);
const runningId = ref<number | null>(null);
const runningAll = ref(false);

const runs = ref<any[]>([]);
const runsLoading = ref(false);
const runsLoaded = ref(false);
const runsError = ref('');
const runSourceId = ref<any>('');
const runLimit = ref(20);
const limitOptions = [20, 50, 100];

const canRun = computed(() => auth.can('manager', 'sales'));

function typeLabel(s: any) {
  return s.type_name || meta.value?.types?.[s.type] || TYPE_FALLBACK[s.type] || s.type || '—';
}

function isPaused(s: any) {
  return !!s.paused_until && String(s.paused_until).slice(0, 16) > nowStr();
}

function statusTag(s: any): { text: string; type: 'info' | 'danger' | 'success' } {
  if (!s.enabled) return { text: '未启用', type: 'info' };
  if (isPaused(s)) return { text: '已暂停至 ' + fmtMd(s.paused_until), type: 'danger' };
  return { text: '启用中', type: 'success' };
}

function runStatusType(st: any): 'success' | 'primary' | 'danger' | 'info' {
  if (st === 'ok') return 'success';
  if (st === 'running') return 'primary';
  if (!st) return 'info';
  return 'danger';
}

function runCountText(id: any) {
  const n = runCounts.value[String(id)];
  if (n === undefined) return '…';
  if (n === null) return '—';
  return n >= 1000 ? '1000+' : String(n);
}

function firstLine(msg: any) {
  return String(msg || '').split('\n')[0];
}

function configSummary(s: any) {
  const c = s.config || {};
  if (s.type === 'ccgp_list') {
    const keys = Array.isArray(c.channels) ? c.channels : [];
    const labels = keys.map((k: string) => meta.value?.ccgp_channels?.[k]?.label || k);
    return `栏目：${labels.length ? labels.join('、') : '默认栏目'}；翻页 ${c.max_pages ?? '—'}；近 ${c.lookback_days ?? '—'} 天；间隔 ${c.interval ?? '—'} 秒；详情上限 ${c.max_details ?? '—'}`;
  }
  if (s.type === 'ccgp_search') {
    return `近 ${c.days ?? '—'} 天；每词 ${c.pages ?? '—'} 页；最多 ${c.max_keywords ?? '—'} 个关键词；间隔 ${c.interval ?? '—'} 秒`;
  }
  if (s.type === 'ggzy') {
    const map: Record<string, string> = { '02,01': '政府采购 + 工程建设', '02': '仅政府采购', '01': '仅工程建设' };
    const key = Array.isArray(c.classify) ? c.classify.join(',') : String(c.classify || '');
    return `业务类型：${map[key] || key || '—'}；每类 ${c.max_pages ?? '—'} 页；间隔 ${c.interval ?? '—'} 秒${c.keyword ? '；关键词：' + c.keyword : ''}`;
  }
  if (s.type === 'custom_list') {
    return `地址：${c.list_url || '—'}；翻页 ${c.pages ?? '—'}；间隔 ${c.interval ?? '—'} 秒${c.item_selector ? '；选择器：' + c.item_selector : ''}${c.link_pattern ? '；链接规则：' + c.link_pattern : ''}${c.region ? '；地区：' + c.region : ''}`;
  }
  const keys = Object.keys(c);
  if (!keys.length) return '—';
  return keys.map(k => `${k}: ${typeof c[k] === 'object' ? JSON.stringify(c[k]) : c[k]}`).join('；');
}

async function loadRunCounts() {
  const next: Record<string, number | null> = {};
  await Promise.all(sources.value.map(async (s: any) => {
    try {
      const rows = await get<any[]>('/api/crawl/runs' + qs({ source_id: s.id, limit: 1000 }), { quiet: true });
      next[String(s.id)] = Array.isArray(rows) ? rows.length : 0;
    } catch {
      next[String(s.id)] = null;
    }
  }));
  runCounts.value = next;
}

async function loadSources() {
  loading.value = true;
  error.value = '';
  try {
    const d = await get('/api/sources', { quiet: true });
    meta.value = d || {};
    sources.value = Array.isArray(d?.sources) ? d.sources : [];
    loaded.value = true;
    await loadRunCounts();
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    loading.value = false;
  }
}

async function loadRuns() {
  runsLoading.value = true;
  runsError.value = '';
  try {
    const sid = Number(runSourceId.value) || 0;
    const rows = await get<any[]>('/api/crawl/runs' + qs({ source_id: sid, limit: runLimit.value }), { quiet: true });
    runs.value = Array.isArray(rows) ? rows : [];
    runsLoaded.value = true;
  } catch (e) {
    runsError.value = errorMessage(e);
    runs.value = [];
  } finally {
    runsLoading.value = false;
  }
}

function refreshAll() {
  return Promise.all([loadSources(), loadRuns()]);
}

async function toggleSource(s: any) {
  if (togglingId.value !== null) return;
  togglingId.value = s.id;
  try {
    await put('/api/sources/' + s.id, { enabled: s.enabled ? 0 : 1 });
    ElMessage.success(s.enabled ? '已停用' : '已启用');
    await refreshAll();
  } catch {
    // 错误已由请求层提示
  } finally {
    togglingId.value = null;
  }
}

async function resumeSource(s: any) {
  if (resumingId.value !== null) return;
  resumingId.value = s.id;
  try {
    await put('/api/sources/' + s.id, { resume: true });
    ElMessage.success('已解除暂停');
    await refreshAll();
  } catch {
    // 错误已由请求层提示
  } finally {
    resumingId.value = null;
  }
}

async function runSource(s: any) {
  if (runningId.value !== null) return;
  runningId.value = s.id;
  try {
    const job = await jobs.run('采集：' + s.name, () => post('/api/sources/' + s.id + '/run'));
    const r = job?.result || {};
    ElMessage.success(r.message || r.skipped || '完成');
  } catch {
    // 错误已由请求层或任务层提示
  } finally {
    runningId.value = null;
    await refreshAll();
  }
}

async function runAll() {
  if (runningAll.value) return;
  runningAll.value = true;
  try {
    const job = await jobs.run('采集全部来源', () => post('/api/crawl/run_all'));
    const res = Array.isArray(job?.result) ? job.result : [];
    const text = res.map((r: any) => (r.source || '') + '：' + (r.message || r.skipped || r.status)).join('；') || '采集完成';
    ElMessage({ type: 'success', message: text, duration: 8000, showClose: true });
  } catch {
    // 错误已由请求层或任务层提示
  } finally {
    runningAll.value = false;
    await refreshAll();
  }
}

onMounted(() => {
  loadSources();
  loadRuns();
});
</script>

<template>
  <div>
    <PageHeader title="采集来源" sub="配置公告采集来源，查看运行状态与最近抓取记录">
      <el-button v-if="canRun" :loading="runningAll" @click="runAll">立即采集全部</el-button>
      <el-button v-if="auth.can('admin')" type="primary" @click="router.push('/sources/new')">添加自定义来源</el-button>
    </PageHeader>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="mb-16"
      title="合规采集：只采集公开发布的公告；遵守 robots.txt；每个网站限速；遇到「访问过于频繁」或验证码会立即停止并暂停该来源，系统不会识别或绕过验证码，也不使用代理换 IP。"
    />

    <div v-if="error" class="page-card mb-16">
      <el-alert type="error" :closable="false" show-icon :title="'加载采集来源失败：' + error" class="mb" />
      <el-button :loading="loading" @click="loadSources">重试</el-button>
    </div>

    <div v-if="loaded || !error" v-loading="loading" class="page-card mb-16" style="min-height: 120px">
      <div class="flex-between mb-16">
        <div class="section-title" style="margin: 0">来源列表</div>
        <el-button :loading="loading" @click="loadSources">刷新</el-button>
      </div>
      <template v-if="loaded">
        <el-table v-if="sources.length" :data="sources" style="width: 100%">
          <el-table-column label="来源" min-width="210">
            <template #default="{ row }">
              <div>
                <el-button v-if="auth.can('admin')" link type="primary" @click="router.push('/sources/' + row.id)">{{ row.name }}</el-button>
                <span v-else>{{ row.name }}</span>
              </div>
              <div v-if="row.description" class="small muted">{{ row.description }}</div>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="220">
            <template #default="{ row }">
              <el-tag effect="plain" class="cell-tag" :title="typeLabel(row)">{{ typeLabel(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="145">
            <template #default="{ row }">
              <el-tag :type="statusTag(row).type" class="cell-tag" :title="statusTag(row).text">{{ statusTag(row).text }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="配置摘要" min-width="200">
            <template #default="{ row }">
              <el-tooltip :content="configSummary(row)" placement="top" :show-after="300">
                <span class="small">{{ short(configSummary(row), 62) }}</span>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column label="公告 / 运行" min-width="192">
            <template #default="{ row }">
              <div class="small">已入库 <b>{{ row.notice_count ?? 0 }}</b> 条</div>
              <div class="small muted">运行 {{ runCountText(row.id) }} 次
                <template v-if="row.last_run_at"> · 上次 {{ fmtMd(row.last_run_at) }}</template>
                <template v-else> · 尚未运行</template>
              </div>
              <div class="small muted" :title="row.last_message || ''">
                上次状态：
                <el-tag size="small" :type="runStatusType(row.last_status)">{{ row.last_status || '未运行' }}</el-tag>
                <span v-if="row.last_message" :class="row.last_status && row.last_status !== 'ok' ? 'text-danger' : ''"> {{ short(row.last_message, 26) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="250" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <template v-if="auth.can('admin')">
                  <el-button link type="primary" @click="router.push('/sources/' + row.id)">编辑</el-button>
                  <el-button link :loading="togglingId === row.id" @click="toggleSource(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
                  <el-button v-if="isPaused(row)" link type="warning" :loading="resumingId === row.id" @click="resumeSource(row)">解除暂停</el-button>
                </template>
                <el-button v-if="canRun" link type="primary" :loading="runningId === row.id" :disabled="runningId !== null && runningId !== row.id" @click="runSource(row)">立即运行</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="empty-box">
          <b>还没有采集来源</b>
          <span>点击右上角「添加自定义来源」创建第一个采集来源。</span>
        </div>
      </template>
    </div>

    <div v-loading="runsLoading" class="page-card">
      <div class="flex-between mb-16" style="flex-wrap: wrap; gap: 10px">
        <div class="section-title" style="margin: 0">最近运行记录</div>
        <div class="toolbar" style="margin: 0">
          <el-select v-model="runSourceId" placeholder="全部来源" clearable style="width: 200px" @change="loadRuns">
            <el-option v-for="s in sources" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
          <el-select v-model="runLimit" style="width: 120px" @change="loadRuns">
            <el-option v-for="n in limitOptions" :key="n" :label="'最近 ' + n + ' 条'" :value="n" />
          </el-select>
          <el-button :loading="runsLoading" @click="loadRuns">刷新</el-button>
        </div>
      </div>
      <el-alert v-if="runsError" type="error" :closable="false" show-icon :title="'加载运行记录失败：' + runsError" class="mb" />
      <el-table v-if="runs.length" :data="runs" style="width: 100%">
        <el-table-column label="开始" width="120">
          <template #default="{ row }"><span class="nowrap">{{ fmtMd(row.started_at) }}</span></template>
        </el-table-column>
        <el-table-column label="来源" min-width="160">
          <template #default="{ row }">{{ row.source_name || '—' }}</template>
        </el-table-column>
        <el-table-column label="结果" width="105">
          <template #default="{ row }">
            <el-tag size="small" :type="runStatusType(row.status)">{{ row.status || '—' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="列表 / 新增 / 详情" width="150">
          <template #default="{ row }">
            <span class="nowrap">{{ row.list_count ?? 0 }} / {{ row.new_count ?? 0 }} / {{ row.detail_count ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="请求数" width="85">
          <template #default="{ row }">{{ row.request_count ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="日志" min-width="240">
          <template #default="{ row }">
            <details v-if="row.message" class="run-log">
              <summary class="small">{{ short(firstLine(row.message), 40) }}</summary>
              <pre class="log-pre">{{ row.message }}</pre>
            </details>
            <span v-else class="small muted">—</span>
          </template>
        </el-table-column>
      </el-table>
      <div v-else-if="runsLoaded && !runsError" class="empty-box">
        <b>还没有运行记录</b>
      </div>
    </div>
  </div>
</template>

<style scoped>
.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px 0;
}
.row-actions .el-button + .el-button {
  margin-left: 10px;
}
.cell-tag {
  max-width: 100%;
}
.cell-tag :deep(.el-tag__content) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.text-danger {
  color: var(--tg-danger);
}
.run-log summary {
  cursor: pointer;
  color: var(--tg-text-2);
}
.log-pre {
  margin: 6px 0 0;
  padding: 8px 10px;
  max-height: 240px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--tg-fill);
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--tg-text-3);
}
</style>
