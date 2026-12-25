<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { get, post } from '@/api/http';
import { fmtAmount, short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';
import DeadlineSeal from '@/components/DeadlineSeal.vue';

type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const jobs = useJobsStore();

const pid = computed(() => Number(route.params.id));
const p = ref<any>(null);
const checks = ref<any[]>([]);
const result = ref<any>(null);
const activeCheckId = ref<number | null>(null);
const loading = ref(true);
const running = ref(false);
const runningAi = ref(false);
const statusBusy = ref(false);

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
function levelName(level: string) {
  if (level === 'error') return '必须修改';
  if (level === 'warning') return '警告';
  return '提示';
}
function levelTone(level: string): TagType {
  if (level === 'error') return 'danger';
  if (level === 'warning') return 'warning';
  return 'info';
}
function goSection(sectionId: any) {
  router.push({ path: '/projects/' + pid.value + '/bid', query: { section: String(sectionId) } });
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

async function fetchChecks() {
  if (!p.value || !p.value.doc) {
    checks.value = [];
    return;
  }
  checks.value = (await get<any[]>('/api/bid_docs/' + p.value.doc.id + '/checks')) || [];
}
function viewCheck(c: any) {
  result.value = c.result || null;
  activeCheckId.value = c.id;
}
async function loadChecks() {
  await fetchChecks();
  if (checks.value.length) viewCheck(checks.value[0]);
  else {
    result.value = null;
    activeCheckId.value = null;
  }
}

async function runCheck(ai: boolean) {
  if (!p.value || !p.value.doc) return;
  if (ai && !auth.llmEnabled) {
    ElMessage.error('还没有配置 AI 模型');
    return;
  }
  const flag = ai ? runningAi : running;
  flag.value = true;
  try {
    let r: any = null;
    if (ai) {
      const j: any = await jobs.run('合规体检（含 AI 逐条核对）', () => post('/api/bid_docs/' + p.value.doc.id + '/check', { ai: true }));
      r = (j && j.result) || j;
    } else {
      r = await post('/api/bid_docs/' + p.value.doc.id + '/check', {});
    }
    await fetchChecks();
    if (!r && checks.value.length) r = checks.value[0].result;
    result.value = r || null;
    activeCheckId.value = checks.value.length ? checks.value[0].id : null;
    if (r) ElMessage.success('体检完成');
  } finally {
    flag.value = false;
  }
}

function exportReport() {
  if (!result.value || !p.value) return;
  const r = result.value;
  const htmlMap: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  const esc = (v: any) => String(v == null ? '' : v).replace(/[&<>"']/g, (c: string) => htmlMap[c] || c);
  const rows = (r.items || []).map((it: any) => '<tr><td>' + esc(levelName(it.level)) + '</td><td>' + esc(it.category) + '</td><td>' + esc(it.title) + '</td><td style="white-space:pre-wrap">' + esc(it.detail || '') + '</td></tr>').join('');
  const html = [
    '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">',
    '<title>合规体检报告 - ' + esc(p.value.name) + '</title>',
    '<style>body{font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;color:#414352;padding:32px;line-height:1.6}',
    'h1{font-size:22px;color:#2A2B33;margin:0 0 6px}h2{font-size:16px;color:#2A2B33;margin-top:24px}',
    '.meta{color:#9092A3;font-size:13px;margin-bottom:20px}.kpi{display:flex;gap:12px;margin:16px 0}',
    '.kpi div{flex:1;background:#F7F8FA;border-radius:8px;padding:12px}.kpi b{display:block;font-size:22px;margin-bottom:4px}',
    'table{width:100%;border-collapse:collapse;font-size:13px}th,td{border:1px solid #EBEBF0;padding:8px;text-align:left;vertical-align:top}',
    'th{background:#F7F8FA;color:#64677A}</style></head><body>',
    '<h1>合规体检报告</h1>',
    '<div class="meta">项目：' + esc(p.value.name) + ' · 主体：' + esc(p.value.company_name || '') + ' · 体检时间：' + esc(r.checked_at || '') + '</div>',
    '<div class="kpi"><div><b style="color:' + (r.summary?.error ? '#F53F3F' : '#21BF55') + '">' + (r.summary?.error || 0) + '</b>必须修改</div>',
    '<div><b>' + (r.summary?.warning || 0) + '</b>警告</div><div><b>' + (r.summary?.info || 0) + '</b>提示</div>',
    '<div><b style="color:' + (r.passed ? '#21BF55' : '#F53F3F') + '">' + (r.passed ? '通过' : '未通过') + '</b>体检结论</div></div>',
    '<h2>问题明细（' + ((r.items || []).length) + '）</h2>',
    rows
      ? '<table><thead><tr><th style="width:80px">等级</th><th style="width:110px">分类</th><th style="width:240px">问题</th><th>说明</th></tr></thead><tbody>' + rows + '</tbody></table>'
      : '<p>没有发现问题。</p>',
    '</body></html>',
  ].join('');
  const blob = new Blob([html], { type: 'text/html;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = '合规体检报告_' + String(p.value.name || '项目').replace(/[\\/:*?"<>|]/g, '_') + '_' + String(r.checked_at || '').replace(/[^0-9]/g, '').slice(0, 12) + '.html';
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
  ElMessage.success('报告已导出');
}

onMounted(async () => {
  loading.value = true;
  try {
    p.value = await get<any>('/api/projects/' + pid.value);
    await loadChecks();
  } finally {
    loading.value = false;
  }
});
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
      <el-tabs :model-value="'check'" @tab-change="goTab">
        <el-tab-pane v-for="t in TABS" :key="t.name" :label="t.label" :name="t.name" />
      </el-tabs>
    </div>

    <div v-if="loading && !p" class="page-card" v-loading="true" style="height: 120px"></div>
    <template v-else-if="p">
      <div v-if="!p.doc" class="page-card">
        <div class="empty-box">
          <b>还没有标书</b>
          <div>先到「标书编写」创建标书，再运行合规体检</div>
          <el-button type="primary" class="mt" @click="router.push('/projects/' + pid + '/bid')">去标书编写</el-button>
        </div>
      </div>

      <template v-else>
        <div class="page-card mb-16">
          <div class="toolbar" style="margin-bottom: 0; flex-wrap: wrap">
            <el-button type="primary" :loading="running" @click="runCheck(false)">运行合规体检</el-button>
            <el-button :loading="runningAi" @click="runCheck(true)">体检 + AI 逐条核对★条款</el-button>
            <el-button :disabled="!result" @click="exportReport">导出报告</el-button>
            <span class="hint">检查 10 类问题：待补充占位、报价一致性与超限价、资质过期、旧项目信息残留、主体混用、格式文件缺失、★条款响应、评分点覆盖、雷同与串标风险等。</span>
          </div>
        </div>

        <div class="grid-2-wide">
          <div class="page-card">
            <template v-if="result">
              <div class="flex-between mb">
                <h3 style="margin: 0">体检结果</h3>
                <span class="hint">{{ result.checked_at || '' }}</span>
              </div>
              <div class="kpi-grid mb-16">
                <div class="kpi-card" style="background: var(--tg-fill)">
                  <div class="v" :style="{ color: (result.summary?.error || 0) ? 'var(--tg-danger)' : 'var(--tg-success)' }">{{ result.summary?.error || 0 }}</div>
                  <div class="k">必须修改</div>
                </div>
                <div class="kpi-card" style="background: var(--tg-fill)">
                  <div class="v" style="color: var(--tg-warning)">{{ result.summary?.warning || 0 }}</div>
                  <div class="k">警告</div>
                </div>
                <div class="kpi-card" style="background: var(--tg-fill)">
                  <div class="v" style="color: var(--tg-blue)">{{ result.summary?.info || 0 }}</div>
                  <div class="k">提示</div>
                </div>
                <div class="kpi-card" style="background: var(--tg-fill)">
                  <div class="v" :style="{ color: result.passed ? 'var(--tg-success)' : 'var(--tg-danger)' }">{{ result.passed ? '通过' : '未通过' }}</div>
                  <div class="k">体检时间 {{ (result.checked_at || '').slice(5, 16) }}</div>
                </div>
              </div>

              <div v-if="(result.items || []).length">
                <div v-for="(it, idx) in result.items" :key="idx" class="chk-item">
                  <el-tag :type="levelTone(it.level)" effect="light" style="flex: none">{{ levelName(it.level) }}</el-tag>
                  <div class="chk-main">
                    <div class="chk-title">
                      <el-tag type="info" effect="plain" size="small">{{ it.category }}</el-tag>
                      <span>{{ it.title }}</span>
                    </div>
                    <div v-if="it.detail" class="small muted chk-detail">{{ it.detail }}</div>
                  </div>
                  <el-button v-if="it.section_id" size="small" @click="goSection(it.section_id)">去修改</el-button>
                </div>
              </div>
              <div v-else class="empty-box">
                <b>没有发现问题</b>
                <div>仍建议提交审核前人工复核一遍</div>
              </div>
            </template>
            <div v-else class="empty-box">
              <b>还没有体检记录</b>
              <div>建议每次修改标书后、提交审核前都运行一次合规体检</div>
              <el-button type="primary" class="mt" :loading="running" @click="runCheck(false)">运行合规体检</el-button>
            </div>
          </div>

          <div class="page-card">
            <h3 class="mb">体检历史（最近 10 次）</h3>
            <div v-if="checks.length" class="check-list">
              <div v-for="c in checks" :key="c.id" class="check-row" :class="{ on: c.id === activeCheckId }" @click="viewCheck(c)">
                <div class="flex-between">
                  <span class="small">{{ (c.created_at || '').slice(5, 16) }}</span>
                  <el-tag :type="c.result?.passed ? 'success' : 'danger'" effect="light" size="small">{{ c.result?.passed ? '通过' : '未通过' }}</el-tag>
                </div>
                <div class="small muted" style="margin-top: 4px">
                  必须修改 {{ c.result?.summary?.error || 0 }} · 警告 {{ c.result?.summary?.warning || 0 }} · 提示 {{ c.result?.summary?.info || 0 }}
                </div>
              </div>
            </div>
            <div v-else class="hint">暂无历史记录</div>
            <div class="hint mt">点击历史记录可查看当次体检结果；导出报告导出的是当前查看的这一次。</div>
          </div>
        </div>
      </template>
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
.chk-item { display: flex; align-items: flex-start; gap: 10px; padding: 12px 0; border-bottom: 1px solid var(--tg-divider); }
.chk-item:last-child { border-bottom: none; }
.chk-main { flex: 1; min-width: 0; }
.chk-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13px; font-weight: 500; color: var(--tg-text-1); line-height: 22px; }
.chk-detail { margin-top: 6px; white-space: pre-wrap; line-height: 20px; }
.check-list { display: flex; flex-direction: column; gap: 8px; }
.check-row { border: 1px solid var(--tg-divider); border-radius: 8px; padding: 8px 10px; cursor: pointer; transition: border-color .15s, background .15s; }
.check-row:hover { border-color: var(--tg-blue); }
.check-row.on { border-color: var(--tg-blue); background: var(--tg-selected); }
</style>
