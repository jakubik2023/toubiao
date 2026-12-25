<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { get, post, put, upload, pickFiles, download } from '@/api/http';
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
const docs = ref<any[]>([]);
const checklist = ref<any>({ items: [], key_info: {} });
const loading = ref(true);
const statusBusy = ref(false);
const subTab = ref('qual');
const uploading = ref(false);
const downloading = ref(false);
const exporting = ref(false);
const analyzing = ref(false);
const aiAnalyzing = ref(false);
const editOpen = ref(false);
const editTdId = ref(0);
const editText = ref('');
const editSaving = ref(false);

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

const latest = computed(() => docs.value[0] || null);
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

watch(() => latest.value?.id, () => {
  subTab.value = 'qual';
  editOpen.value = false;
});

function goTab(name: string | number) {
  const map: Record<string, string> = { overview: '', tender: '/tender', bid: '/bid', check: '/check', submit: '/submit' };
  const target = '/projects/' + pid.value + (map[String(name)] || '');
  if (router.currentRoute.value.path !== target) router.push(target);
}
function statusTone(s: string): TagType {
  return STATUS_TONE[s] || 'info';
}
function categoryTone(c: string): TagType {
  if (c === '技术') return 'primary';
  if (c === '价格') return 'warning';
  if (c === '商务') return 'success';
  return 'info';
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
function scoreTotal(a: any) {
  return ((a && a.scoring) || []).reduce((s: number, x: any) => s + (Number(x.weight) || 0), 0);
}

async function loadProject() {
  p.value = await get<any>('/api/projects/' + pid.value);
}
async function loadDocs() {
  docs.value = await get<any[]>('/api/projects/' + pid.value + '/tender_docs');
}
async function loadChecklist() {
  try {
    checklist.value = await get<any>('/api/projects/' + pid.value + '/checklist', { quiet: true });
  } catch {
    checklist.value = { items: [], key_info: {} };
  }
}
async function reloadAll() {
  await Promise.all([loadProject(), loadDocs(), loadChecklist()]);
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

async function uploadTender() {
  const files = await pickFiles(false, '.pdf,.docx,.txt');
  if (!files.length) return;
  uploading.value = true;
  try {
    ElMessage.info('上传并解析招标文件中…');
    const f: any = await upload(files[0], 'tender');
    await post('/api/projects/' + pid.value + '/tender_docs', { file_id: f.id });
    ElMessage.success('上传并解析完成');
    await reloadAll();
  } finally {
    uploading.value = false;
  }
}

async function downloadAttachments() {
  downloading.value = true;
  try {
    const j: any = await jobs.run('下载公告附件并解析', () => post('/api/projects/' + pid.value + '/download_attachments'));
    const files = (j && j.result && j.result.files) || [];
    const okCount = files.filter((x: any) => x.file_id).length;
    const hasErr = files.some((x: any) => x.error);
    ElMessage.success('已下载 ' + okCount + ' 个附件' + (hasErr ? '（部分失败）' : ''));
    await reloadAll();
  } finally {
    downloading.value = false;
  }
}

async function ruleAnalyze(td: any) {
  analyzing.value = true;
  try {
    await post('/api/tender_docs/' + td.id + '/analyze', { ai: false });
    ElMessage.success('解析完成');
    await reloadAll();
  } finally {
    analyzing.value = false;
  }
}

async function aiAnalyze(td: any) {
  if (!auth.llmEnabled) {
    ElMessage.error('还没有配置 AI 模型，可以先用规则解析结果');
    return;
  }
  aiAnalyzing.value = true;
  try {
    await jobs.run('AI 深度解析招标文件', () => post('/api/tender_docs/' + td.id + '/analyze', { ai: true }));
    ElMessage.success('AI 解析完成');
    await reloadAll();
  } finally {
    aiAnalyzing.value = false;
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

function goChecklist() {
  router.push('/projects/' + pid.value + '/checklist');
}

function openEditAnalysis(td: any) {
  editTdId.value = td.id;
  editText.value = JSON.stringify(td.analysis || {}, null, 2);
  editOpen.value = true;
}

async function saveAnalysisEdit() {
  let analysis: any;
  try {
    analysis = JSON.parse(editText.value);
  } catch {
    ElMessage.error('JSON 格式不正确');
    return;
  }
  if (!analysis || typeof analysis !== 'object' || Array.isArray(analysis)) {
    ElMessage.error('解析结果需为 JSON 对象');
    return;
  }
  editSaving.value = true;
  try {
    await put('/api/tender_docs/' + editTdId.value + '/analysis', { analysis });
    ElMessage.success('解析结果已保存');
    editOpen.value = false;
    await reloadAll();
  } finally {
    editSaving.value = false;
  }
}

onMounted(async () => {
  loading.value = true;
  try {
    await reloadAll();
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
      <el-tabs :model-value="'tender'" @tab-change="goTab">
        <el-tab-pane v-for="t in TABS" :key="t.name" :label="t.label" :name="t.name" />
      </el-tabs>
    </div>

    <div v-if="loading && !p" class="page-card" v-loading="true" style="height: 120px"></div>
    <template v-else-if="p">
      <div class="page-card mb-16">
        <div class="toolbar" style="margin-bottom: 0; flex-wrap: wrap">
          <el-button type="primary" :loading="uploading" @click="uploadTender">上传招标文件（PDF / Word）</el-button>
          <el-button v-if="p.notice && p.notice.attachments && p.notice.attachments.length" :loading="downloading" @click="downloadAttachments">
            从公告下载附件（{{ p.notice.attachments.length }}）
          </el-button>
          <span class="spacer" />
          <el-button @click="goChecklist">进入准备清单</el-button>
          <el-button :loading="exporting" @click="exportChecklist">导出准备清单（Word）</el-button>
        </div>
      </div>

      <div v-if="!latest" class="page-card mb-16">
        <div class="empty-box">
          <b>还没有上传招标文件</b>
          <div>上传后系统会解析资格要求、评分标准、废标条款和文件格式，并对照资料库生成准备清单。没有招标文件时，清单按公告里的资格要求生成。</div>
        </div>
      </div>

      <div v-else class="page-card mb-16">
        <div class="flex-between mb" style="flex-wrap: wrap">
          <div class="flex" style="flex-wrap: wrap">
            <h3 style="margin: 0">招标文件解析</h3>
            <el-tag :type="latest.analysis_by === 'ai' ? 'success' : 'info'" effect="light">{{ latest.analysis_by === 'ai' ? 'AI 解析' : '规则解析' }}</el-tag>
          </div>
          <div class="flex" style="flex-wrap: wrap">
            <el-button size="small" :loading="analyzing" @click="ruleAnalyze(latest)">规则重新解析</el-button>
            <el-button size="small" type="primary" :loading="aiAnalyzing" @click="aiAnalyze(latest)">AI 深度解析</el-button>
            <el-button size="small" @click="openEditAnalysis(latest)">编辑解析结果</el-button>
          </div>
        </div>
        <div class="hint mb">
          {{ latest.filename }} · <template v-if="latest.pages">{{ latest.pages }} 页 · </template>{{ latest.text_chars }} 字
          <span v-if="latest.warning" style="color: var(--tg-danger)"> · {{ latest.warning }}</span>
        </div>
        <div v-for="(w, i) in (latest.analysis?.warnings || [])" :key="i" class="small mb" style="color: var(--tg-warning)">· {{ w }}</div>
        <div v-if="latest.analysis?.summary" class="req mb">{{ latest.analysis.summary }}</div>
        <div v-if="keyInfoRows(latest.analysis?.key_info).length" class="kv-grid mb">
          <div v-for="row in keyInfoRows(latest.analysis?.key_info)" :key="row[0]" class="kv-item">
            <div class="kv-label">{{ row[0] }}</div>
            <div class="kv-val">{{ row[1] }}</div>
          </div>
        </div>

        <div v-if="editOpen && editTdId === latest.id" class="edit-box mb">
          <div class="hint mb">直接修订解析结果（资格要求、评分标准、废标条款、★条款、文件组成、澄清问题）。保存时需为合法的 JSON 对象。</div>
          <el-input v-model="editText" type="textarea" :rows="16" class="mono" />
          <div class="flex mt">
            <el-button @click="editOpen = false">取消</el-button>
            <el-button type="primary" :loading="editSaving" @click="saveAnalysisEdit">保存解析结果</el-button>
          </div>
        </div>

        <el-tabs v-model="subTab">
          <el-tab-pane :label="'资格要求（' + ((latest.analysis?.qualifications || []).length) + '）'" name="qual">
            <el-table :data="latest.analysis?.qualifications || []" empty-text="没有识别到资格要求">
              <el-table-column prop="type" label="类型" width="130" />
              <el-table-column prop="text" label="要求" min-width="320" />
              <el-table-column prop="source" label="出处" width="200" />
            </el-table>
          </el-tab-pane>

          <el-tab-pane :label="'评分标准（' + ((latest.analysis?.scoring || []).length) + '）'" name="score">
            <div class="hint mb">合计 {{ scoreTotal(latest.analysis) }} 分；标书编写时，「技术」类评分项会自动变成技术方案的章节（评分点 → 响应）。</div>
            <el-table :data="latest.analysis?.scoring || []" empty-text="没有识别到评分标准">
              <el-table-column label="类别" width="90">
                <template #default="{ row }">
                  <el-tag :type="categoryTone(row.category)" effect="light">{{ row.category }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="item" label="评分项" min-width="180" />
              <el-table-column prop="weight" label="分值" width="80" align="right" />
              <el-table-column label="评分标准" min-width="320">
                <template #default="{ row }">
                  <div style="max-width: 560px; white-space: pre-wrap">{{ row.criteria }}</div>
                </template>
              </el-table-column>
              <el-table-column prop="source" label="出处" width="180" />
            </el-table>
          </el-tab-pane>

          <el-tab-pane :label="'废标/否决（' + ((latest.analysis?.reject_clauses || []).length) + '）'" name="reject">
            <el-table :data="latest.analysis?.reject_clauses || []" empty-text="没有识别到废标条款">
              <el-table-column label="" width="50">
                <template #default="{ row }">{{ row.starred ? '★' : '' }}</template>
              </el-table-column>
              <el-table-column prop="text" label="条款" min-width="320" />
              <el-table-column prop="tip" label="怎么避免" min-width="260" />
              <el-table-column prop="source" label="出处" width="180" />
            </el-table>
          </el-tab-pane>

          <el-tab-pane :label="'★条款（' + ((latest.analysis?.starred || []).length) + '）'" name="star">
            <el-table :data="latest.analysis?.starred || []" empty-text="没有★条款">
              <el-table-column prop="text" label="★ 实质性条款（必须满足，不允许负偏离）" min-width="400" />
              <el-table-column prop="source" label="出处" width="200" />
            </el-table>
          </el-tab-pane>

          <el-tab-pane label="文件组成与格式" name="format">
            <div class="grid-2">
              <div>
                <h4 class="mb">投标文件组成（按顺序）</h4>
                <ol v-if="(latest.analysis?.format?.toc || []).length" class="plain-list">
                  <li v-for="(x, i) in latest.analysis.format.toc" :key="i">{{ x }}</li>
                </ol>
                <div v-else class="empty-box">没有识别到目录</div>
              </div>
              <div>
                <h4 class="mb">必须使用的格式文件</h4>
                <div class="flex" style="flex-wrap: wrap">
                  <el-tag v-for="(x, i) in (latest.analysis?.format?.required_forms || [])" :key="i" type="primary" effect="light">{{ x }}</el-tag>
                  <span v-if="!(latest.analysis?.format?.required_forms || []).length" class="muted small">无</span>
                </div>
                <h4 class="mb mt-16">编制 / 签章 / 装订 / 加密要求</h4>
                <ul v-if="(latest.analysis?.format?.rules || []).length" class="plain-list">
                  <li v-for="(x, i) in latest.analysis.format.rules" :key="i">{{ x }}</li>
                </ul>
                <div v-else class="empty-box">无</div>
              </div>
            </div>
          </el-tab-pane>

          <el-tab-pane :label="'澄清问题（' + ((latest.analysis?.clarify_questions || []).length) + '）'" name="clarify">
            <ol v-if="(latest.analysis?.clarify_questions || []).length" class="plain-list">
              <li v-for="(x, i) in latest.analysis.clarify_questions" :key="i">{{ x }}</li>
            </ol>
            <div v-else class="empty-box">
              <b>没有澄清问题</b>
              <div>AI 深度解析会列出招标文件里表述不清、可以向招标人提问的地方</div>
            </div>
          </el-tab-pane>
        </el-tabs>
      </div>

      <div v-if="docs.length > 1" class="page-card mb-16">
        <h3 class="mb">历史上传</h3>
        <el-table :data="docs.slice(1)">
          <el-table-column prop="filename" label="文件" min-width="280" />
          <el-table-column prop="created_at" label="上传时间" width="200" />
        </el-table>
      </div>

      <div v-if="p.notice && (p.notice.attachments || []).length" class="page-card mb-16">
        <div class="flex-between mb">
          <h3 style="margin: 0">公告附件（{{ p.notice.attachments.length }}）</h3>
          <el-button size="small" :loading="downloading" @click="downloadAttachments">下载并解析</el-button>
        </div>
        <ul class="plain-list">
          <li v-for="(a, i) in p.notice.attachments" :key="i">
            <a :href="a.url" target="_blank" rel="noopener">{{ a.name || a.url }}</a>
          </li>
        </ul>
      </div>

      <div class="page-card mb-16">
        <div class="flex-between mb">
          <h3 style="margin: 0">投标准备清单（对照资料库）</h3>
          <div class="flex">
            <el-button size="small" @click="goChecklist">独立清单页</el-button>
            <el-button size="small" :loading="exporting" @click="exportChecklist">导出准备清单（Word）</el-button>
          </div>
        </div>
        <el-table :data="checklist.items || []" empty-text="暂无清单">
          <el-table-column prop="group" label="类别" width="90" />
          <el-table-column label="要求" min-width="320">
            <template #default="{ row }">
              <div style="max-width: 520px">{{ row.requirement }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="statusTone(row.status)" effect="light">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="对应资料" min-width="220">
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
.req { background: var(--tg-fill); border-left: 3px solid var(--tg-blue); padding: 10px 12px; border-radius: 4px; color: var(--tg-text-2); white-space: pre-wrap; line-height: 22px; }
.kv-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 8px 16px; }
.kv-item { background: var(--tg-fill); border-radius: 4px; padding: 6px 10px; }
.kv-label { font-size: 12px; color: var(--tg-text-4); }
.kv-val { font-size: 13px; color: var(--tg-text-2); word-break: break-word; }
.plain-list { margin: 0; padding-left: 20px; line-height: 24px; }
.edit-box { background: var(--tg-fill); border-radius: 8px; padding: 12px; }
</style>