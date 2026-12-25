<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { get, post, download } from '@/api/http';
import { fmtAmount, short } from '@/utils/format';
import DeadlineSeal from '@/components/DeadlineSeal.vue';

type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

const route = useRoute();
const router = useRouter();
const pid = computed(() => Number(route.params.id));
const p = ref<any>(null);
const checklist = ref<any>({ items: [], key_info: {} });
const loading = ref(true);
const statusBusy = ref(false);
const exporting = ref(false);

const STATUSES: [string, string][] = [
  ['evaluating', '待评估'],
  ['preparing', '准备中'],
  ['reviewing', '审核中'],
  ['ready', '待投递'],
  ['submitted', '已投递'],
  ['opened', '已开标'],
  ['won', '已中标'],
  ['lost', '未中标'],
  ['abandoned', '已放弃'],
];
const TABS = [
  { name: 'overview', label: '概览与节点' },
  { name: 'tender', label: '招标文件与清单' },
  { name: 'bid', label: '标书编写' },
  { name: 'check', label: '合规体检' },
  { name: 'submit', label: '审核与投递' },
];
const STATUS_TONE: Record<string, TagType> = {
  '已具备': 'success',
  '系统生成': 'primary',
  '需人工确认': 'warning',
  '缺失': 'danger',
  '已过期': 'danger',
  '等级不足': 'danger',
};

const deadline = computed(() => {
  if (!p.value) return '';
  return ['submitted', 'opened'].includes(p.value.status) ? p.value.open_time : p.value.deadline;
});
const metaLine = computed(() => {
  const q = p.value;
  if (!q) return '';
  return [
    q.company_name,
    q.project_no ? '编号 ' + q.project_no : '',
    q.purchaser,
    q.budget ? '预算 ' + fmtAmount(q.budget) : '',
    q.deadline ? '截止 ' + q.deadline : '',
    q.open_time ? '开标 ' + q.open_time : '',
  ].filter(Boolean).join('　');
});

function goTab(name: string | number) {
  const map: Record<string, string> = { overview: '', tender: '/tender', bid: '/bid', check: '/check', submit: '/submit' };
  const target = '/projects/' + pid.value + (map[String(name)] || '');
  if (router.currentRoute.value.path !== target) router.push(target);
}
function statusTone(s: string): TagType {
  return STATUS_TONE[s] || 'info';
}
function itemsText(items: any[]) {
  return (items || []).map((x: any) => String(x.name || '') + (x.valid_to ? '（至 ' + x.valid_to + '）' : '')).join('；') || '—';
}
function keyInfoRows(ki: any) {
  const k = ki || {};
  const rows: [string, any][] = [
    ['投标截止', k.deadline],
    ['开标时间', k.open_time],
    ['澄清截止', k.clarify_deadline],
    ['保证金', k.bond || (k.bond_amount ? fmtAmount(k.bond_amount) : '')],
    ['保证金截止', k.bond_deadline],
    ['投标有效期', k.validity],
    ['投递方式', k.submit_method],
    ['投递平台', k.platform],
  ];
  return rows.filter((x) => x[1]);
}

async function load() {
  loading.value = true;
  try {
    const [pr, cl] = await Promise.all([
      get<any>('/api/projects/' + pid.value),
      get<any>('/api/projects/' + pid.value + '/checklist', { quiet: true }).catch(() => ({ items: [], key_info: {} })),
    ]);
    p.value = pr;
    checklist.value = cl || { items: [], key_info: {} };
  } finally {
    loading.value = false;
  }
}

async function refresh() {
  loading.value = true;
  try {
    checklist.value = await get<any>('/api/projects/' + pid.value + '/checklist');
    ElMessage.success('清单已刷新');
  } finally {
    loading.value = false;
  }
}

async function setStatus(st: any) {
  if (!p.value || st === p.value.status) return;
  statusBusy.value = true;
  try {
    p.value = await post<any>('/api/projects/' + pid.value + '/status', { status: st });
    ElMessage.success('状态已更新');
  } finally {
    statusBusy.value = false;
  }
}

async function exportChecklist() {
  exporting.value = true;
  try {
    await download('/api/projects/' + pid.value + '/checklist/export');
  } finally {
    exporting.value = false;
  }
}

function goTender() {
  router.push('/projects/' + pid.value + '/tender');
}

onMounted(() => { load(); });
</script>

<template>
  <div>
    <div v-if="p" class="page-card mb-16">
      <div class="project-head">
        <DeadlineSeal :deadline="deadline" />
        <div class="project-head-main">
          <div class="flex" style="flex-wrap: wrap">
            <h2 class="project-title">{{ p.name }}</h2>
            <el-tag type="primary" effect="light">{{ p.status_name }}</el-tag>
          </div>
          <div class="hint mt">{{ metaLine || '暂无项目信息' }}</div>
          <div v-if="p.notice" class="small mt">
            来源公告：<router-link :to="'/notices/' + p.notice.id">{{ short(p.notice.title, 60) }}</router-link>
            <a v-if="p.notice.url" :href="p.notice.url" target="_blank" rel="noopener" class="muted" style="margin-left: 8px">原文链接</a>
          </div>
        </div>
        <div class="project-head-actions">
          <el-select :model-value="p.status" :loading="statusBusy" style="width: 120px" @change="setStatus">
            <el-option v-for="s in STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
          </el-select>
        </div>
      </div>
    </div>

    <div class="page-card mb-16 tab-card">
      <el-tabs :model-value="'tender'" @tab-change="goTab">
        <el-tab-pane v-for="t in TABS" :key="t.name" :label="t.label" :name="t.name" />
      </el-tabs>
    </div>

    <div v-if="loading && !p" class="page-card" v-loading="true" style="height: 120px"></div>
    <template v-else-if="p">
      <div v-if="keyInfoRows(checklist.key_info).length" class="page-card mb-16">
        <h3 class="mb">招标关键信息</h3>
        <div class="kv-grid">
          <div v-for="row in keyInfoRows(checklist.key_info)" :key="row[0]" class="kv-item">
            <div class="kv-label">{{ row[0] }}</div>
            <div class="kv-val">{{ row[1] }}</div>
          </div>
        </div>
      </div>

      <div class="page-card">
        <div class="flex-between mb" style="flex-wrap: wrap">
          <div>
            <h3 style="margin: 0">投标准备清单（对照资料库）</h3>
            <div class="hint mt">清单依据招标文件解析结果和资料库生成；没有招标文件时按公告资格要求生成。状态由系统对照资料库判断，投递前请逐项确认。</div>
          </div>
          <div class="flex" style="flex-wrap: wrap">
            <el-button size="small" :loading="loading" @click="refresh">刷新</el-button>
            <el-button size="small" @click="goTender">返回招标文件与清单</el-button>
            <el-button size="small" type="primary" :loading="exporting" @click="exportChecklist">导出准备清单（Word）</el-button>
          </div>
        </div>

        <div v-if="!(checklist.items || []).length" class="empty-box">
          <b>暂无清单</b>
          <div>上传招标文件或关联来源公告后，系统会自动生成投标准备清单</div>
          <el-button type="primary" class="mt" @click="goTender">去上传招标文件</el-button>
        </div>

        <el-table v-else :data="checklist.items" style="width: 100%">
          <el-table-column prop="group" label="类别" width="90" />
          <el-table-column label="要求" min-width="320">
            <template #default="{ row }">
              <div style="max-width: 560px">{{ row.requirement }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="statusTone(row.status)" effect="light">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="对应资料" min-width="240">
            <template #default="{ row }">{{ itemsText(row.items) }}</template>
          </el-table-column>
          <el-table-column prop="note" label="说明" min-width="180" />
        </el-table>
      </div>
    </template>
  </div>
</template>

<style scoped>
.project-head { display: flex; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.project-head-main { flex: 1; min-width: 0; }
.project-title { font-size: 18px; line-height: 26px; font-weight: 500; color: var(--tg-text-1); margin: 0; }
.project-head-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
.tab-card { padding: 0 16px; }
.tab-card :deep(.el-tabs__header) { margin-bottom: 0; }
.kv-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 8px 16px; }
.kv-item { background: var(--tg-fill); border-radius: 4px; padding: 6px 10px; }
.kv-label { font-size: 12px; color: var(--tg-text-4); }
.kv-val { font-size: 13px; color: var(--tg-text-2); word-break: break-word; }
</style>
