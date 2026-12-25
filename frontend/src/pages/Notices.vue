<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleClose, Plus, Refresh, Search, Star, Upload, View } from '@element-plus/icons-vue';
import { get, post, qs, pickFiles } from '@/api/http';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import DeadlineSeal from '@/components/DeadlineSeal.vue';
import LevelTag from '@/components/LevelTag.vue';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';
import { fmtAmount, short } from '@/utils/format';

const auth = useAuthStore();
const jobs = useJobsStore();
const route = useRoute();
const router = useRouter();

const TYPES: [string, string][] = [
  ['', '全部类型'],
  ['tender', '招标/采购'],
  ['change', '更正/澄清'],
  ['award', '中标/成交'],
  ['fail', '废标/终止'],
  ['intention', '采购意向'],
  ['other', '其他'],
];
const LEVELS: [string, string][] = [
  ['', '全部结论'],
  ['能投', '能投'],
  ['差一项', '差一项'],
  ['待评估', '待评估'],
  ['不能投', '不能投'],
];
const STATUSES: [string, string][] = [
  ['', '未忽略的'],
  ['new', '未处理'],
  ['fav', '已收藏'],
  ['project', '已立项'],
  ['ignored', '已忽略'],
];
const SORTS: [string, string][] = [
  ['score', '按匹配度'],
  ['publish', '按发布时间'],
  ['deadline', '按截止时间'],
  ['budget', '按预算'],
];

function isAll(v: any): boolean {
  return v !== undefined && v !== null && v !== '' && String(v) !== '0' && String(v) !== 'false';
}

const filters = reactive({
  company_id: 0,
  only_matched: 1,
  level: '',
  status: '',
  notice_type: 'tender',
  region: '',
  q: '',
  hide_expired: true,
  sort: 'score',
  page: 1,
  size: 30,
});
const dateRange = ref<[string, string] | null>(null);

if (isAll(route.query.all)) {
  filters.only_matched = 0;
  filters.sort = 'publish';
}

const loading = ref(false);
const items = ref<any[]>([]);
const total = ref(0);
const selectedIds = ref<number[]>([]);
const batchBusy = ref('');
const crawlLoading = ref(false);

let loadSeq = 0;
async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const params: Record<string, any> = {
      ...filters,
      hide_expired: filters.hide_expired ? 1 : 0,
    };
    if (dateRange.value && dateRange.value.length === 2 && dateRange.value[0] && dateRange.value[1]) {
      params.date_from = dateRange.value[0];
      params.date_to = dateRange.value[1];
    }
    const d = await get<any>('/api/notices' + qs(params));
    if (seq !== loadSeq) return;
    items.value = (d && d.items) || [];
    total.value = (d && d.total) || 0;
    selectedIds.value = [];
  } catch (e) {
    if (seq === loadSeq) { items.value = []; total.value = 0; }
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function apply() {
  filters.q = String(filters.q || '').trim();
  filters.region = String(filters.region || '').trim();
  filters.page = 1;
  load();
}

function onCompanyChange(v: number) {
  filters.company_id = Number(v) || 0;
  filters.page = 1;
  load();
}

function resetFilters() {
  filters.company_id = 0;
  filters.only_matched = 1;
  filters.level = '';
  filters.status = '';
  filters.notice_type = 'tender';
  filters.region = '';
  filters.q = '';
  filters.hide_expired = true;
  filters.sort = 'score';
  filters.page = 1;
  dateRange.value = null;
  load();
}

function onPageChange(p: number) {
  filters.page = p;
  load();
}

watch(() => route.query.all, (v) => {
  const all = isAll(v);
  filters.only_matched = all ? 0 : 1;
  if (all) filters.sort = 'publish';
  filters.page = 1;
  load();
});

function openDetail(id: any) {
  router.push('/notices/' + id);
}

function statusSuffix(st: string): string {
  if (st === 'fav') return ' · 已收藏';
  if (st === 'project') return ' · 已立项';
  if (st === 'ignored') return ' · 已忽略';
  return '';
}

const pages = computed(() => Math.max(1, Math.ceil(total.value / filters.size)));
const allSelected = computed(() => items.value.length > 0 && items.value.every((n: any) => selectedIds.value.includes(n.id)));
const someSelected = computed(() => selectedIds.value.length > 0 && !allSelected.value);
const selectedItems = computed(() => items.value.filter((n: any) => selectedIds.value.includes(n.id)));

function toggleSelect(id: number) {
  if (selectedIds.value.includes(id)) selectedIds.value = selectedIds.value.filter(x => x !== id);
  else selectedIds.value = [...selectedIds.value, id];
}
function toggleSelectAll(val: any) {
  if (val) selectedIds.value = items.value.map((n: any) => n.id);
  else selectedIds.value = [];
}

async function runCrawl() {
  crawlLoading.value = true;
  try {
    const j = await jobs.run('采集全部来源', () => post<any>('/api/crawl/run_all'));
    const res = (j && j.result) || [];
    const msg = Array.isArray(res)
      ? res.map((r: any) => (r.source || '') + '：' + (r.message || r.skipped || r.status || '')).join('；')
      : '';
    ElMessage.success(msg || '采集完成');
    await load();
  } catch (e) {
    // 请求与任务错误已由 http / jobs 统一提示
  } finally {
    crawlLoading.value = false;
  }
}

// ------------------------------------------------------------ 导入公告
const importVisible = ref(false);
const importLoading = ref(false);
const importForm = reactive({ url: '', title: '', text: '' });

function openImport() {
  importForm.url = '';
  importForm.title = '';
  importForm.text = '';
  importVisible.value = true;
}

async function pickImportFile() {
  try {
    const files = await pickFiles(false, '.txt,.md');
    const file = files[0];
    if (!file) return;
    const txt = await file.text();
    importForm.text = txt;
    if (!importForm.title.trim()) importForm.title = file.name.replace(/\.[^.]+$/, '');
    ElMessage.success('已读取文件内容，可继续编辑后导入');
  } catch (e) {
    ElMessage.error('读取文件失败');
  }
}

async function submitImport() {
  const text = importForm.text.trim();
  const url = importForm.url.trim();
  if (!text && !url) {
    ElMessage.warning('请填写公告链接或粘贴公告正文');
    return;
  }
  const body = text
    ? { title: importForm.title, text: importForm.text, url: importForm.url }
    : { url };
  importLoading.value = true;
  try {
    const d = await post<any>('/api/notices/import', body);
    ElMessage.success('已导入');
    importVisible.value = false;
    router.push('/notices/' + d.id);
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    importLoading.value = false;
  }
}

// ------------------------------------------------------------ 批量操作
async function batchStatus(st: 'fav' | 'ignored') {
  const list = selectedItems.value.filter((n: any) => n.match);
  if (!list.length) {
    ElMessage.warning('选中的标讯没有匹配记录，无法操作');
    return;
  }
  if (st === 'ignored') {
    try {
      await ElMessageBox.confirm('确定忽略选中的 ' + list.length + ' 条匹配吗？', '批量忽略', {
        type: 'warning', confirmButtonText: '忽略', cancelButtonText: '取消',
      });
    } catch { return; }
  }
  batchBusy.value = st;
  let ok = 0;
  for (const n of list) {
    try { await post('/api/matches/' + n.match.id + '/status', { status: st }); ok++; } catch { /* 单条失败已在请求层提示 */ }
  }
  batchBusy.value = '';
  ElMessage.success('已处理 ' + ok + ' / ' + list.length + ' 条');
  await load();
}

async function batchRematch() {
  const list = selectedItems.value;
  if (!list.length) return;
  batchBusy.value = 'rematch';
  let ok = 0;
  for (const n of list) {
    try { await post('/api/notices/' + n.id + '/rematch'); ok++; } catch { /* 单条失败已在请求层提示 */ }
  }
  batchBusy.value = '';
  ElMessage.success('已重新匹配 ' + ok + ' / ' + list.length + ' 条');
  await load();
}

async function batchCreateProjects() {
  const list = selectedItems.value.filter((n: any) => n.match);
  if (!list.length) {
    ElMessage.warning('选中的标讯没有匹配记录，无法加入项目');
    return;
  }
  try {
    await ElMessageBox.confirm(
      '将为选中的 ' + list.length + ' 条标讯按匹配主体创建立项（已存在同主体项目的会自动跳过），确定继续吗？',
      '批量加入项目',
      { type: 'info', confirmButtonText: '加入项目', cancelButtonText: '取消' },
    );
  } catch { return; }
  batchBusy.value = 'project';
  let ok = 0;
  let fail = 0;
  for (const n of list) {
    try {
      await post('/api/projects', { company_id: n.match.company_id, notice_id: n.id });
      ok++;
    } catch { fail++; }
  }
  batchBusy.value = '';
  ElMessage.success('已加入项目 ' + ok + ' 条' + (fail ? '，失败 ' + fail + ' 条' : ''));
  await load();
}

onMounted(load);
</script>

<template>
  <div class="notices-page">
    <PageHeader title="标讯中心" sub="采集、筛选并跟进招投标公告；点击任意标讯进入详情">
      <el-button v-if="auth.can('manager', 'sales')" :icon="Refresh" :loading="crawlLoading" @click="runCrawl">立即采集</el-button>
      <el-button type="primary" :icon="Upload" @click="openImport">导入公告</el-button>
    </PageHeader>

    <div class="page-card mb-16">
      <div class="toolbar">
        <el-input v-model="filters.q" placeholder="搜索标题 / 采购人 / 项目编号" clearable :prefix-icon="Search" style="width: 240px" @keyup.enter="apply" />
        <el-input v-model="filters.region" placeholder="地区" clearable style="width: 140px" @keyup.enter="apply" />
        <el-select v-model="filters.level" style="width: 130px" @change="apply">
          <el-option v-for="o in LEVELS" :key="o[0]" :label="o[1]" :value="o[0]" />
        </el-select>
        <el-select v-model="filters.status" style="width: 130px" @change="apply">
          <el-option v-for="o in STATUSES" :key="o[0]" :label="o[1]" :value="o[0]" />
        </el-select>
        <el-select v-model="filters.notice_type" style="width: 140px" @change="apply">
          <el-option v-for="o in TYPES" :key="o[0]" :label="o[1]" :value="o[0]" />
        </el-select>
        <el-select v-model="filters.sort" style="width: 130px" @change="apply">
          <el-option v-for="o in SORTS" :key="o[0]" :label="o[1]" :value="o[0]" />
        </el-select>
        <el-radio-group v-model="filters.only_matched" @change="apply">
          <el-radio-button :value="1">只看匹配的</el-radio-button>
          <el-radio-button :value="0">全部公告</el-radio-button>
        </el-radio-group>
        <el-checkbox v-model="filters.hide_expired" @change="apply">隐藏已截止</el-checkbox>
      </div>
      <div class="toolbar">
        <span class="filter-label">主体</span>
        <CompanySelect :model-value="filters.company_id" allow-all width="180px" @update:model-value="onCompanyChange" />
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="发布起"
          end-placeholder="发布止"
          style="width: 240px"
          @change="apply"
        />
        <el-button type="primary" :icon="Search" @click="apply">筛选</el-button>
        <el-button @click="resetFilters">重置</el-button>
        <span class="spacer" />
        <span class="muted small">共 {{ total }} 条</span>
      </div>

      <div v-if="items.length" class="list-head">
        <el-checkbox :model-value="allSelected" :indeterminate="someSelected" @change="toggleSelectAll">全选本页</el-checkbox>
        <span class="spacer" />
        <span class="hint">第 {{ filters.page }} / {{ pages }} 页</span>
      </div>
      <div v-if="selectedIds.length" class="batch-bar">
        <span class="small">已选 {{ selectedIds.length }} 条</span>
        <el-button size="small" :icon="Star" :loading="batchBusy === 'fav'" @click="batchStatus('fav')">批量收藏</el-button>
        <el-button size="small" :icon="CircleClose" :loading="batchBusy === 'ignored'" @click="batchStatus('ignored')">批量忽略</el-button>
        <el-button size="small" :icon="Refresh" :loading="batchBusy === 'rematch'" @click="batchRematch">批量重新匹配</el-button>
        <el-button v-if="auth.can('manager', 'sales', 'writer')" size="small" type="primary" :icon="Plus" :loading="batchBusy === 'project'" @click="batchCreateProjects">批量加入项目</el-button>
        <span class="spacer" />
        <el-button size="small" link @click="selectedIds = []">取消选择</el-button>
      </div>

      <div v-loading="loading" class="notice-list">
        <div v-if="!loading && !items.length" class="empty-box">
          <el-empty
            :description="filters.only_matched ? '没有匹配的标讯' : '还没有采集到公告'"
            :image-size="72"
          >
            <div v-if="filters.only_matched" class="hint" style="margin-bottom:12px">可能还没到采集时间，或订阅关键词太窄。可以切换到「全部公告」看看今天采到了什么。</div>
            <div v-else class="hint" style="margin-bottom:12px">到「采集来源」点一次「立即采集」，或用「导入公告」粘贴链接。</div>
            <el-button v-if="filters.only_matched" @click="router.push('/companies')">调整订阅</el-button>
            <el-button v-else @click="router.push('/sources')">去采集来源</el-button>
          </el-empty>
        </div>

        <div
          v-for="n in items"
          :key="n.id"
          class="notice-row"
          :class="{ 'is-read': n.match && n.match.status !== 'new' }"
          @click="openDetail(n.id)"
        >
          <el-checkbox
            class="row-check"
            :model-value="selectedIds.includes(n.id)"
            @click.stop
            @change="toggleSelect(n.id)"
          />
          <DeadlineSeal :deadline="n.notice_type === 'tender' ? n.deadline : ''" />
          <div class="grow row-main">
            <div class="notice-title">{{ n.title }}</div>
            <div class="notice-meta">
              <span class="type-tag">{{ n.type_label || n.type_name }}</span>
              <span v-if="n.region">{{ n.region }}</span>
              <span v-if="n.purchaser">{{ n.purchaser }}</span>
              <span v-if="n.budget">预算 {{ fmtAmount(n.budget) }}</span>
              <span>发布 {{ (n.publish_time || '').slice(0, 16) }}</span>
              <span>{{ n.source_name }}</span>
            </div>
            <div v-if="n.match && n.match.reasons && n.match.reasons.length" class="why">
              {{ short(n.match.reasons.slice(0, 2).join('；'), 110) }}
            </div>
            <div v-if="n.match && n.match.missing && n.match.missing.length" class="why miss">
              缺：{{ short(n.match.missing.join('、'), 90) }}
            </div>
          </div>
          <div v-if="n.match" class="row-side">
            <div class="score-num">{{ Math.round(n.match.score) }}<small> 分</small></div>
            <LevelTag :level="n.match.level" :by="n.match.level_by" />
            <span class="small muted company-line">{{ n.match.company_name }}{{ statusSuffix(n.match.status) }}</span>
          </div>
          <div v-else class="row-side">
            <span class="small muted">未匹配</span>
            <el-button link type="primary" size="small" :icon="View" @click.stop="openDetail(n.id)">详情</el-button>
          </div>
        </div>
      </div>

      <div v-if="total > filters.size" class="pager">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :total="total"
          :page-size="filters.size"
          :current-page="filters.page"
          @current-change="onPageChange"
        />
      </div>
    </div>

    <el-dialog v-model="importVisible" title="导入公告" width="640px" :close-on-click-modal="false">
      <div class="field">
        <label>方式一：公告链接（系统自动抓取并解析）</label>
        <el-input v-model="importForm.url" type="url" placeholder="https://…（公告详情页链接）" clearable />
      </div>
      <div class="field">
        <label>方式二：粘贴公告正文</label>
        <el-input v-model="importForm.title" placeholder="公告标题（粘贴正文时填写）" clearable style="margin-bottom: 6px" />
        <el-input v-model="importForm.text" type="textarea" :rows="10" placeholder="或者把公告正文整段粘贴进来（适合需要登录才能看的平台）" />
        <div class="flex mt">
          <el-button :icon="Upload" @click="pickImportFile">上传文本文件（.txt / .md）</el-button>
          <span class="hint">读取文件内容填入正文，可继续编辑；PDF / Word 公告请优先用链接导入</span>
        </div>
      </div>
      <p class="hint">导入后会自动提取项目编号、预算、截止时间、资格要求等，并按订阅匹配各主体。</p>
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" :loading="importLoading" @click="submitImport">导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-label { font-size: 13px; color: var(--tg-text-3); }
.list-head { display: flex; align-items: center; padding: 8px 0; border-bottom: 1px solid var(--tg-divider); }
.list-head .spacer, .batch-bar .spacer { flex: 1; }
.batch-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding: 8px 12px; margin-top: 10px; background: var(--tg-selected); border-radius: 6px; }
.notice-list { min-height: 160px; }
.notice-row { align-items: flex-start; }
.row-check { margin-top: 11px; flex: none; }
.row-main { min-width: 0; }
.type-tag { display: inline-flex; align-items: center; padding: 0 6px; line-height: 20px; border-radius: 4px; background: var(--tg-selected); color: var(--tg-blue); font-size: 12px; white-space: nowrap; }
.why { margin-top: 4px; font-size: 12px; line-height: 20px; color: var(--tg-text-3); }
.why.miss { color: var(--tg-warning); }
.row-side { flex: none; display: flex; flex-direction: column; align-items: flex-end; gap: 4px; min-width: 120px; }
.company-line { text-align: right; max-width: 220px; }
.notice-row.is-read .notice-title { font-weight: 400; color: var(--tg-text-3); }
.pager { display: flex; justify-content: flex-end; padding-top: 12px; }
.field { margin-bottom: 14px; }
.field label { display: block; margin-bottom: 6px; font-size: 13px; color: var(--tg-text-2); }
</style>
