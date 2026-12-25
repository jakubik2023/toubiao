<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowLeft, Plus, Delete, Download, Refresh, View, EditPen } from '@element-plus/icons-vue';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, put, del, qs, download } from '@/api/http';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';
import { fmtAmount } from '@/utils/format';

const KIND: Record<string, string> = {
  form: '格式文件', price: '报价', qualification: '资格证明', performance: '业绩',
  personnel: '人员', deviation: '偏离表', tech: '技术方案', text: '普通章节',
};
const LIBCAT: Record<string, string> = { qualification: 'qualification', performance: 'performance', personnel: 'personnel' };
const LIBCAT_NAME: Record<string, string> = { qualification: '资质证书', performance: '业绩', personnel: '人员' };
const STATUS_NAME: Record<string, string> = { draft: '编写中', reviewing: '审核中', approved: '已定稿' };
const SECTION_KIND_OPTIONS = [
  { value: 'tech', label: '技术方案（可 AI 起草）' },
  { value: 'text', label: '普通章节' },
  { value: 'qualification', label: '资格证明（引用资料库）' },
  { value: 'performance', label: '业绩（引用资料库）' },
  { value: 'personnel', label: '人员（引用资料库）' },
  { value: 'deviation', label: '偏离表' },
];
const REWRITE_OPTIONS = [
  { value: 'polish', label: '润色' },
  { value: 'expand', label: '扩写' },
  { value: 'shorten', label: '精简' },
  { value: 'formal', label: '改成正式书面语' },
  { value: 'score', label: '对照评分点补全' },
  { value: 'custom', label: '自定义要求…' },
];
const REGEN_KINDS = ['form', 'price', 'qualification', 'performance', 'personnel', 'deviation', 'tech'];
const PROJECT_TABS = [
  { key: 'overview', label: '概览与节点', path: '' },
  { key: 'tender', label: '招标文件与清单', path: '/tender' },
  { key: 'bid', label: '标书编写', path: '/bid' },
  { key: 'check', label: '合规体检', path: '/check' },
  { key: 'submit', label: '审核与投递', path: '/submit' },
];
const WRITE_HELP = '# 小标题 / ## 二级小标题\n| 表头1 | 表头2 |   ← 用竖线写表格，第一行为表头\n- 列表项\n**加粗**\n【待补充：说明】  ← 缺的信息先占位，体检会提示\n![图片说明](file:文件ID)  ← 插入资料库里的图片\n[[分页]]  ← 导出 Word 时分页';
const DIGITS = '零壹贰叁肆伍陆柒捌玖';
const UNITS = ['', '拾', '佰', '仟'];
const BIG = ['', '万', '亿', '兆'];

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const jobs = useJobsStore();

const pid = computed(() => Number(route.params.id));
const project = ref<any>(null);
const doc = ref<any>(null);
const loading = ref(true);
const loadFailed = ref(false);
const creating = ref(false);
const curId = ref<number | null>(null);
const view = ref<'section' | 'price' | 'versions' | 'check'>('section');
const preview = ref(false);
const saving = ref(false);
const dirty = ref(false);
const initialized = ref(false);

const form = reactive<any>({ title: '', level: 1, content: '' });
const selectedSection = computed<any>(() => {
  const list = doc.value?.sections;
  if (!Array.isArray(list)) return null;
  return list.find((x: any) => x.id === curId.value) || null;
});
const locked = computed(() => doc.value?.status === 'approved');
const canCreate = computed(() => auth.can('manager', 'sales', 'writer'));
const canRebuild = computed(() => auth.can('manager', 'writer'));
const canQuote = computed(() => auth.can('manager', 'sales', 'writer', 'finance'));
const docChars = computed(() => (doc.value?.sections || []).reduce((a: number, s: any) => a + (Number(s.chars) || 0), 0));
const docPlaceholders = computed(() => (doc.value?.sections || []).reduce((a: number, s: any) => a + (Number(s.placeholders) || 0), 0));
const priceButtonText = computed(() => '报价' + (doc.value?.price && doc.value.price.total ? '：' + fmtAmount(doc.value.price.total) : ''));
const projectSub = computed(() => {
  const p = project.value;
  if (!p) return '按招标文件目录编写投标文件';
  return [
    '标书编写',
    p.company_name || '',
    p.project_no ? '编号 ' + p.project_no : '',
    p.purchaser || '',
    p.budget ? '预算 ' + fmtAmount(p.budget) : '',
    p.deadline ? '截止 ' + p.deadline : '',
    p.open_time ? '开标 ' + p.open_time : '',
  ].filter(Boolean).join('　');
});

function statusType(s: string): 'success' | 'warning' | 'info' {
  if (s === 'approved') return 'success';
  if (s === 'reviewing') return 'warning';
  return 'info';
}
function dotClass(s: any): string {
  if (s.placeholders) return 'err';
  if (s.ai_generated && !s.reviewed) return 'warn';
  if ((s.content || '').trim()) return 'ok';
  return '';
}
function markDirty() { dirty.value = true; }
function markPriceDirty() { priceDirty.value = true; }

function syncFormFromSection() {
  const s = selectedSection.value;
  if (s) {
    form.title = s.title || '';
    form.level = Number(s.level) || 1;
    form.content = s.content || '';
  } else {
    form.title = '';
    form.level = 1;
    form.content = '';
  }
}

async function load(keep = true) {
  loading.value = true;
  try {
    const d = await get<any>('/api/projects/' + pid.value + '/bid_doc');
    loadFailed.value = false;
    doc.value = d;
    if (d) {
      const list = Array.isArray(d.sections) ? d.sections : [];
      const exists = curId.value != null && list.some((s: any) => s.id === curId.value);
      if (!keep || !exists) {
        curId.value = exists ? curId.value : (list[0]?.id ?? null);
      }
      syncFormFromSection();
    } else {
      curId.value = null;
    }
    dirty.value = false;
    preview.value = false;
  } catch {
    loadFailed.value = true;
  } finally {
    loading.value = false;
  }
}

async function loadProject() {
  try {
    project.value = await get<any>('/api/projects/' + pid.value);
  } catch { /* 错误已提示 */ }
}

async function reloadAll() {
  loadFailed.value = false;
  await Promise.all([loadProject(), load(false)]);
}

// ------------------------------ 离开提醒与切换保护
async function confirmDiscard(message: string): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, '未保存提醒', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning',
    });
    return true;
  } catch { return false; }
}
async function leaveEditorConfirm(): Promise<boolean> {
  if (view.value === 'section' && dirty.value) {
    if (!(await confirmDiscard('当前章节有未保存的修改，切换后将丢失。确定继续吗？'))) return false;
    dirty.value = false;
  }
  if (view.value === 'price' && priceDirty.value) {
    if (!(await confirmDiscard('报价表有未保存的修改，切换后将丢失。确定继续吗？'))) return false;
    priceDirty.value = false;
  }
  return true;
}
async function confirmLeavePage(): Promise<boolean> {
  try {
    await ElMessageBox.confirm('当前有未保存的修改，离开后将丢失。确定离开吗？', '未保存提醒', {
      confirmButtonText: '离开', cancelButtonText: '继续编辑', type: 'warning',
    });
    return true;
  } catch { return false; }
}
function onBeforeUnload(e: BeforeUnloadEvent) {
  if (dirty.value || priceDirty.value) {
    e.preventDefault();
    e.returnValue = '';
  }
}
onBeforeRouteLeave(async () => {
  if (dirty.value || priceDirty.value) return await confirmLeavePage();
  return true;
});

async function createDoc() {
  if (!canCreate.value) return;
  creating.value = true;
  try {
    await post('/api/projects/' + pid.value + '/bid_doc', {});
    await load(false);
    ElMessage.success('标书已创建');
  } catch { /* 错误已提示 */ } finally {
    creating.value = false;
  }
}

function onTabClick(pane: any) {
  const name = pane?.paneName;
  if (!name || name === 'bid') return;
  const t = PROJECT_TABS.find(x => x.key === name);
  if (t) router.push('/projects/' + pid.value + t.path);
}

async function selectSection(id: number) {
  if (id === curId.value && view.value === 'section') return;
  if (!(await leaveEditorConfirm())) return;
  curId.value = id;
  view.value = 'section';
  preview.value = false;
  syncFormFromSection();
  dirty.value = false;
}

async function backToSection() {
  if (view.value === 'section' && dirty.value) {
    if (!(await confirmDiscard('当前章节有未保存的修改，切换后将丢失。确定继续吗？'))) return;
    dirty.value = false;
  }
  if (view.value === 'price' && priceDirty.value) {
    if (!(await confirmDiscard('报价表有未保存的修改，切换后将丢失。确定继续吗？'))) return;
    priceDirty.value = false;
  }
  view.value = 'section';
  preview.value = false;
  syncFormFromSection();
  dirty.value = false;
  initialized.value = true;
}

async function save(extra: Record<string, any> = {}) {
  const s = selectedSection.value;
  if (!s || saving.value) return;
  if (locked.value) { ElMessage.warning('标书已定稿，修改内容需先退回'); return; }
  saving.value = true;
  try {
    const body = { title: form.title, level: Number(form.level) || 1, content: form.content, ...extra };
    await put('/api/sections/' + s.id, body);
    dirty.value = false;
    initialized.value = true;
    ElMessage.success('已保存');
    await load(true);
  } catch { /* 错误已提示 */ } finally {
    saving.value = false;
  }
}

function onEditorKeydown(e: any) {
  const ev = e as KeyboardEvent;
  if ((ev.ctrlKey || ev.metaKey) && String(ev.key).toLowerCase() === 's') {
    ev.preventDefault();
    if (!locked.value && dirty.value && !saving.value) save();
  }
}

// ------------------------------ 重新生成（不用 AI）
const regeneratingId = ref<number | null>(null);
async function regenerateSection(s: any, skipConfirm = false) {
  if (!s || locked.value) return;
  if (!skipConfirm && (s.content || '').trim()) {
    try {
      await ElMessageBox.confirm('会覆盖当前内容（旧内容保留在版本记录里），继续？', s.kind === 'tech' ? '生成骨架' : '按资料库重新生成', {
        confirmButtonText: '继续', cancelButtonText: '取消', type: 'warning',
      });
    } catch { return; }
  }
  regeneratingId.value = s.id;
  try {
    await post('/api/sections/' + s.id + '/generate', { ai: false });
    if (!skipConfirm) ElMessage.success('已重新生成');
    dirty.value = false;
    await load(true);
  } catch { /* 错误已提示 */ } finally {
    regeneratingId.value = null;
  }
}

// ------------------------------ AI 起草
const aiDialog = reactive({ visible: false, extra: '', section: null as any });
function openAIDialog(s: any) {
  if (!s) return;
  if (!auth.llmEnabled) {
    ElMessage.error('还没有配置 AI 模型，已改为生成骨架；管理员可在「系统设置 → AI 模型」配置');
    regenerateSection(s, true);
    return;
  }
  aiDialog.section = s;
  aiDialog.extra = '';
  aiDialog.visible = true;
}
async function startAIDraft() {
  const s = aiDialog.section;
  if (!s) return;
  const extra = aiDialog.extra;
  aiDialog.visible = false;
  try {
    await jobs.run('AI 起草「' + s.title + '」', () => post('/api/sections/' + s.id + '/generate', { ai: true, extra }));
    ElMessage.success('起草完成，请审核');
    dirty.value = false;
    await load(true);
  } catch { /* 错误由任务提示 */ }
}

// ------------------------------ AI 改写
const rewritePreset = ref('');
const rewriteDialog = reactive({ visible: false, instruction: '', section: null as any });
function onRewriteChange(v: any) {
  const val = String(v || '');
  rewritePreset.value = '';
  if (!val) return;
  const s = selectedSection.value;
  if (!s) return;
  if (dirty.value) {
    ElMessage.error('请先保存当前修改');
    return;
  }
  if (val === 'custom') {
    rewriteDialog.section = s;
    rewriteDialog.instruction = '';
    rewriteDialog.visible = true;
    return;
  }
  runRewrite(s, val);
}
async function runRewrite(s: any, instruction: string) {
  try {
    await jobs.run('AI 改写「' + s.title + '」', () => post('/api/sections/' + s.id + '/rewrite', { instruction }));
    ElMessage.success('改写完成，请审核');
    dirty.value = false;
    await load(true);
  } catch { /* 错误由任务提示 */ }
}
async function submitCustomRewrite() {
  const s = rewriteDialog.section;
  if (!s) return;
  rewriteDialog.visible = false;
  await runRewrite(s, rewriteDialog.instruction);
}

// ------------------------------ 引用资料
const refsDialog = reactive({
  visible: false, loading: false, saving: false, cat: 'qualification',
  items: [] as any[], chosen: [] as number[], section: null as any,
});
async function openRefs() {
  const s = selectedSection.value;
  if (!s) return;
  const cat = LIBCAT[s.kind];
  if (!cat) return;
  if (dirty.value && !(await confirmDiscard('当前章节有未保存的修改，选择引用资料后会重新生成本章。确定继续吗？'))) return;
  dirty.value = false;
  refsDialog.section = s;
  refsDialog.cat = cat;
  refsDialog.chosen = (s.refs || []).map((r: any) => Number(r.item_id)).filter((n: number) => !Number.isNaN(n));
  refsDialog.items = [];
  refsDialog.visible = true;
  refsDialog.loading = true;
  try {
    const items = await get<any[]>('/api/library' + qs({ company_id: project.value?.company_id, category: cat }));
    refsDialog.items = items || [];
  } catch { refsDialog.items = []; } finally {
    refsDialog.loading = false;
  }
}
async function saveRefs() {
  const s = refsDialog.section;
  if (!s) return;
  refsDialog.saving = true;
  try {
    await put('/api/sections/' + s.id, { refs: refsDialog.chosen.slice() });
    refsDialog.visible = false;
    view.value = 'section';
    dirty.value = false;
    await load(true);
    ElMessage.success('已保存引用并重新生成本章');
  } catch { /* 错误已提示 */ } finally {
    refsDialog.saving = false;
  }
}
function goLibraryFromRefs() {
  refsDialog.visible = false;
  router.push('/library');
}

// ------------------------------ 版本记录
const versions = ref<any[]>([]);
const versionsLoading = ref(false);
const versionsSection = ref<any>(null);
const restoringId = ref<number | null>(null);
async function loadVersions(sid: number) {
  versionsLoading.value = true;
  versions.value = [];
  try {
    versions.value = await get<any[]>('/api/sections/' + sid + '/versions');
  } catch { versions.value = []; } finally {
    versionsLoading.value = false;
  }
}
async function openVersions() {
  const s = selectedSection.value;
  if (!s) return;
  if (!(await leaveEditorConfirm())) return;
  versionsSection.value = s;
  view.value = 'versions';
  preview.value = false;
  await loadVersions(s.id);
}
async function restoreVersion(v: any) {
  const s = versionsSection.value;
  if (!s) return;
  try {
    await ElMessageBox.confirm('恢复版本「' + v.created_at + '」？当前内容会保留在版本记录里。', '恢复版本', {
      confirmButtonText: '恢复', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  restoringId.value = v.id;
  try {
    await post('/api/sections/' + s.id + '/restore', { version_id: v.id });
    ElMessage.success('已恢复');
    dirty.value = false;
    await load(true);
    if (view.value === 'versions') await loadVersions(s.id);
  } catch { /* 错误已提示 */ } finally {
    restoringId.value = null;
  }
}

// ------------------------------ 章节增删移动
const addDialog = reactive({
  visible: false, saving: false,
  form: { title: '', kind: 'tech', level: 1, requirement: '' },
});
async function openAddSection() {
  if (locked.value) return;
  if (view.value === 'section' && dirty.value) {
    if (!(await confirmDiscard('当前章节有未保存的修改，添加章节后将丢失。确定继续吗？'))) return;
    dirty.value = false;
  }
  addDialog.form.title = '';
  addDialog.form.kind = 'tech';
  addDialog.form.level = 1;
  addDialog.form.requirement = '';
  addDialog.visible = true;
}
async function submitAddSection() {
  if (!doc.value || addDialog.saving) return;
  addDialog.saving = true;
  try {
    const body = {
      title: addDialog.form.title,
      kind: addDialog.form.kind,
      level: Number(addDialog.form.level) || 1,
      requirement: addDialog.form.requirement,
      after_id: curId.value,
    };
    const s = await post<any>('/api/bid_docs/' + doc.value.id + '/sections', body);
    addDialog.visible = false;
    curId.value = s.id;
    view.value = 'section';
    preview.value = false;
    dirty.value = false;
    await load(true);
  } catch { /* 错误已提示 */ } finally {
    addDialog.saving = false;
  }
}
async function moveSection(s: any, direction: 'up' | 'down') {
  if (!s || locked.value) return;
  if (dirty.value) {
    if (!(await confirmDiscard('当前章节有未保存的修改，移动后将丢失。确定继续吗？'))) return;
    dirty.value = false;
  }
  try {
    await post('/api/sections/' + s.id + '/move', { direction });
    await load(true);
  } catch { /* 错误已提示 */ }
}
async function deleteSection(s: any) {
  if (!s || locked.value) return;
  try {
    await ElMessageBox.confirm('删除章节「' + s.title + '」？内容会保留在版本记录里。', '删除章节', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/sections/' + s.id);
    dirty.value = false;
    curId.value = null;
    view.value = 'section';
    preview.value = false;
    await load(false);
  } catch { /* 错误已提示 */ }
}
async function markReviewed() {
  await save({ reviewed: true });
}

// ------------------------------ 工具栏动作
const generatingAll = ref(false);
async function generateAll() {
  if (!doc.value || locked.value) return;
  const aiText = auth.llmEnabled ? '由 AI 起草' : '搭好骨架并引用方案素材（配置 AI 后可自动起草）';
  const msg = '为所有空章节生成内容：格式文件按资料库填写；技术章节' + aiText + '。已有内容的章节不会被覆盖。';
  try {
    await ElMessageBox.confirm(msg, '一键生成', { confirmButtonText: '开始生成', cancelButtonText: '取消', type: 'warning' });
  } catch { return; }
  generatingAll.value = true;
  try {
    const j = await jobs.run('生成整本标书', () => post('/api/bid_docs/' + doc.value.id + '/generate_all', {}));
    const r = j?.result || {};
    const errs = r.errors || [];
    const text = '已生成 ' + (r.generated || 0) + ' 个章节' + (errs.length ? '，失败 ' + errs.length + ' 个' : '');
    if (errs.length) ElMessage({ type: 'warning', message: text, duration: 6000 });
    else ElMessage.success(text);
    dirty.value = false;
    await load(true);
  } catch { /* 错误由任务提示 */ } finally {
    generatingAll.value = false;
  }
}

const exporting = ref(false);
async function exportDoc() {
  if (!doc.value) return;
  exporting.value = true;
  try {
    await download('/api/bid_docs/' + doc.value.id + '/export');
    ElMessage.success('已导出 Word');
  } catch { /* 错误已提示 */ } finally {
    exporting.value = false;
  }
}

const rebuilding = ref(false);
async function rebuild() {
  if (!doc.value || locked.value) return;
  try {
    await ElMessageBox.confirm('按最新的招标文件解析结果重建目录？现有内容会清空（旧内容保留在版本记录里）。', '重建目录', {
      confirmButtonText: '重建', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  rebuilding.value = true;
  try {
    await post('/api/projects/' + pid.value + '/bid_doc/rebuild', {});
    dirty.value = false;
    curId.value = null;
    view.value = 'section';
    preview.value = false;
    await load(false);
    ElMessage.success('目录已重建');
  } catch { /* 错误已提示 */ } finally {
    rebuilding.value = false;
  }
}

// ------------------------------ 报价表
const priceForm = reactive<any>({ items: [] as any[], delivery: '', warranty: '', tax_note: '' });
const priceDirty = ref(false);
const savingPrice = ref(false);
function loadPriceForm() {
  const price = doc.value?.price || {};
  const rows = (Array.isArray(price.items) ? price.items : []).map((it: any) => ({
    name: it.name ?? '', spec: it.spec ?? '', qty: it.qty ?? 1, unit: it.unit ?? '', unit_price: it.unit_price ?? 0,
  }));
  if (!rows.length) rows.push({ name: '', spec: '', qty: 1, unit: '项', unit_price: 0 });
  priceForm.items = rows;
  priceForm.delivery = price.delivery || '';
  priceForm.warranty = price.warranty || '';
  priceForm.tax_note = price.tax_note || '';
  priceDirty.value = false;
}
function addPriceRow() {
  priceForm.items.push({ name: '', spec: '', qty: 1, unit: '', unit_price: 0 });
  priceDirty.value = true;
}
function removePriceRow(index: number) {
  priceForm.items.splice(index, 1);
  priceDirty.value = true;
}
function rowSubtotal(row: any): number {
  const q = Number(row.qty) || 0;
  const u = Number(row.unit_price) || 0;
  return Math.round(q * u * 100) / 100;
}
const priceTotal = computed<number>(() => {
  const sum = priceForm.items.reduce((acc: number, row: any) => acc + rowSubtotal(row), 0);
  return Math.round(sum * 100) / 100;
});
const priceBudget = computed<number>(() => {
  const b = Number(project.value?.budget);
  return Number.isFinite(b) && b > 0 ? b : 0;
});
const priceOverBudget = computed(() => priceBudget.value > 0 && priceTotal.value > priceBudget.value);
const priceBudgetHint = computed(() => {
  if (!priceBudget.value) return '';
  if (priceOverBudget.value) return '超过预算/最高限价 ' + fmtAmount(priceBudget.value) + '，会被否决！';
  return '预算/最高限价 ' + fmtAmount(priceBudget.value) + '，占 ' + Math.round(priceTotal.value / priceBudget.value * 100) + '%';
});
function formatMoney(v: any): string {
  const n = Number(v) || 0;
  return n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}
function numberToCnUpper(amount: number): string {
  if (amount === null || amount === undefined || Number.isNaN(Number(amount))) return '';
  const amt = Number(amount);
  if (amt < 0) return '负' + numberToCnUpper(-amt);
  const fenTotal = Math.round(amt * 100);
  const integer = Math.floor(fenTotal / 100);
  const frac = fenTotal % 100;
  const jiao = Math.floor(frac / 10);
  const fen = frac % 10;
  let intStr = '';
  if (integer !== 0) {
    const s = String(integer);
    let out = '';
    let zeroFlag = false;
    for (let i = 0; i < s.length; i++) {
      const pos = s.length - i - 1;
      const d = Number(s[i]);
      const unitPos = pos % 4;
      const bigPos = Math.floor(pos / 4);
      if (d === 0) {
        zeroFlag = true;
      } else {
        if (zeroFlag) { out += '零'; zeroFlag = false; }
        out += DIGITS[d] + UNITS[unitPos];
      }
      if (unitPos === 0 && bigPos > 0) {
        const group = s.slice(Math.max(0, i - 3), i + 1);
        if (Number(group) !== 0) out += BIG[bigPos] || '';
      }
    }
    intStr = out + '元';
  }
  if (jiao === 0 && fen === 0) return (intStr || '零元') + '整';
  let res = intStr;
  if (jiao) res += DIGITS[jiao] + '角';
  else if (integer) res += '零';
  if (fen) res += DIGITS[fen] + '分';
  return res;
}
const priceTotalUpper = computed(() => '人民币' + numberToCnUpper(priceTotal.value));

async function openPrice() {
  if (!doc.value) return;
  if (!(await leaveEditorConfirm())) return;
  loadPriceForm();
  view.value = 'price';
}
async function savePrice() {
  if (!doc.value || !canQuote.value || savingPrice.value) return;
  savingPrice.value = true;
  try {
    const items = priceForm.items.map((row: any) => ({
      name: String(row.name || ''),
      spec: String(row.spec || ''),
      qty: Number(row.qty) || 0,
      unit: String(row.unit || ''),
      unit_price: Number(row.unit_price) || 0,
    })).filter((o: any) => o.name || o.unit_price);
    await put('/api/bid_docs/' + doc.value.id + '/price', {
      items,
      delivery: priceForm.delivery || '',
      warranty: priceForm.warranty || '',
      tax_note: priceForm.tax_note || '',
    });
    ElMessage.success('报价已保存，投标函金额已同步');
    priceDirty.value = false;
    await load(true);
    loadPriceForm();
  } catch { /* 错误已提示 */ } finally {
    savingPrice.value = false;
  }
}

// ------------------------------ 合规体检
const checkHistory = ref<any[]>([]);
const checkResult = ref<any>(null);
const checkLoading = ref(false);
const checkRunning = ref<'' | 'normal' | 'ai'>('');
async function loadChecks(applyLatest = true) {
  if (!doc.value) return;
  checkLoading.value = true;
  try {
    const rows = await get<any[]>('/api/bid_docs/' + doc.value.id + '/checks');
    checkHistory.value = rows || [];
    if (applyLatest) checkResult.value = checkHistory.value.length ? checkHistory.value[0].result : null;
  } catch {
    if (applyLatest) checkResult.value = null;
  } finally {
    checkLoading.value = false;
  }
}
async function openCheck() {
  if (!doc.value) return;
  if (!(await leaveEditorConfirm())) return;
  view.value = 'check';
  checkResult.value = null;
  await loadChecks(true);
}
async function runCheck(useAi: boolean) {
  if (!doc.value || checkRunning.value) return;
  if (useAi && !auth.llmEnabled) { ElMessage.error('还没有配置 AI 模型'); return; }
  checkRunning.value = useAi ? 'ai' : 'normal';
  try {
    if (useAi) {
      const j = await jobs.run('合规体检（含 AI 逐条核对）', () => post('/api/bid_docs/' + doc.value.id + '/check', { ai: true }));
      if (j?.result) checkResult.value = j.result;
      await loadChecks(false);
    } else {
      const r = await post<any>('/api/bid_docs/' + doc.value.id + '/check', {});
      checkResult.value = r;
      await loadChecks(false);
    }
  } catch { /* 错误已提示 */ } finally {
    checkRunning.value = '';
  }
}
function showCheckRow(row: any) {
  checkResult.value = row?.result || null;
}
async function gotoSection(sid: number) {
  const s = (doc.value?.sections || []).find((x: any) => x.id === sid);
  if (!s) { ElMessage.warning('该章节已不存在，可能已被删除或重建'); return; }
  if (!(await leaveEditorConfirm())) return;
  curId.value = sid;
  view.value = 'section';
  preview.value = false;
  dirty.value = false;
  syncFormFromSection();
}

// ------------------------------ Markdown 预览
function escapeHtml(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
}
function inlineMd(s: string): string {
  let text = escapeHtml(s);
  text = text.replace(/\*\*([^*]+)\*\*/g, (_m, g1) => '<b>' + g1 + '</b>');
  text = text.replace(/【待补充[^】]*】/g, (m) => '<span class="ph">' + m + '</span>');
  return text;
}
function renderMarkdown(text: string): string {
  const lines = String(text || '').split('\n');
  const out: string[] = [];
  let i = 0;
  while (i < lines.length) {
    const s = lines[i].trim();
    if (!s) { i++; continue; }
    if (s.charAt(0) === '|') {
      let rowsHtml = '';
      while (i < lines.length && lines[i].trim().charAt(0) === '|') {
        const cells = lines[i].trim().replace(/^\||\|$/g, '').split('|');
        const isSep = cells.every(c => /^\s*:?-{2,}:?\s*$/.test(c) || !c.trim());
        if (!isSep) rowsHtml += '<tr>' + cells.map(c => '<td>' + inlineMd(c.trim()) + '</td>').join('') + '</tr>';
        i++;
      }
      out.push('<table><tbody>' + rowsHtml + '</tbody></table>');
      continue;
    }
    let m = s.match(/^(#{1,4})\s+(.*)$/);
    if (m) {
      const tag = Math.min(4, m[1].length + 1);
      out.push('<h' + tag + '>' + inlineMd(m[2]) + '</h' + tag + '>');
      i++;
      continue;
    }
    m = s.match(/^!\[([^\]]*)\]\(file:(\d+)\)$/);
    if (m) {
      out.push('<div class="md-img"><img src="/api/files/' + encodeURIComponent(m[2]) + '?inline=1" alt="' + escapeHtml(m[1]) + '" loading="lazy" /><div class="small muted">' + escapeHtml(m[1]) + '</div></div>');
      i++;
      continue;
    }
    if (/^[-*•]\s/.test(s)) {
      let lis = '';
      while (i < lines.length && /^[-*•]\s/.test(lines[i].trim())) {
        lis += '<li>' + inlineMd(lines[i].trim().slice(2)) + '</li>';
        i++;
      }
      out.push('<ul>' + lis + '</ul>');
      continue;
    }
    if (s.indexOf('> ') === 0) {
      out.push('<blockquote>' + inlineMd(s.slice(2)) + '</blockquote>');
      i++;
      continue;
    }
    if (s === '[[分页]]') {
      out.push('<hr />');
      i++;
      continue;
    }
    out.push('<p>' + inlineMd(s) + '</p>');
    i++;
  }
  return out.join('');
}
const previewHtml = computed(() => renderMarkdown(form.content));

watch(pid, async (nv, ov) => {
  if (nv && nv !== ov) {
    curId.value = null;
    view.value = 'section';
    dirty.value = false;
    priceDirty.value = false;
    await Promise.all([loadProject(), load(false)]);
  }
});

onMounted(async () => {
  window.addEventListener('beforeunload', onBeforeUnload);
  await Promise.all([loadProject(), load(false)]);
});
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', onBeforeUnload);
});
</script>

<template>
  <div>
    <div class="page-card project-tabs-card">
      <el-tabs :model-value="'bid'" @tab-click="onTabClick">
        <el-tab-pane v-for="t in PROJECT_TABS" :key="t.key" :label="t.label" :name="t.key" />
      </el-tabs>
    </div>

    <PageHeader :title="project?.name || '标书编写'" :sub="projectSub">
      <el-button :icon="ArrowLeft" @click="router.push('/projects/' + pid)">返回项目</el-button>
    </PageHeader>

    <div v-if="loading && !doc && !loadFailed" class="page-card">
      <el-skeleton :rows="6" animated />
    </div>

    <template v-else>
      <div v-if="doc" class="page-card editor-card">
        <div class="toolbar doc-toolbar">
          <b class="doc-title">{{ doc.title }}</b>
          <el-tag size="small" :type="statusType(doc.status)">{{ STATUS_NAME[doc.status] || doc.status }}</el-tag>
          <span class="small muted">{{ docChars }} 字 · {{ docPlaceholders ? docPlaceholders + ' 处待补充' : '无待补充' }}</span>
          <span class="spacer" />
          <el-button @click="openPrice">{{ priceButtonText }}</el-button>
          <el-button :loading="generatingAll" :disabled="locked" @click="generateAll">一键生成</el-button>
          <el-button :icon="Download" :loading="exporting" @click="exportDoc">导出 Word</el-button>
          <el-button :icon="Refresh" :loading="rebuilding" :disabled="locked || !canRebuild" title="按最新的招标文件解析结果重建目录" @click="rebuild">重建目录</el-button>
          <el-button @click="openCheck">合规体检</el-button>
        </div>
      </div>

      <div v-if="loadFailed && !doc" class="page-card">
        <div class="empty-box">
          <b>标书加载失败</b>
          <div class="mb">请检查网络或稍后重试。</div>
          <el-button type="primary" @click="reloadAll">重新加载</el-button>
        </div>
      </div>

      <div v-else-if="!doc" class="page-card">
        <div class="empty-box">
          <b>还没有标书</b>
          <div class="doc-empty-text">系统会按招标文件要求的目录搭好框架：投标函、授权书、声明函等格式文件按资料库自动填写；资格证明、业绩、人员只引用资料库里的真实材料；技术方案按评分点逐条生成章节。建议先上传招标文件再创建。</div>
          <el-button v-if="canCreate" type="primary" :loading="creating" @click="createDoc">创建标书</el-button>
          <span v-else class="hint">当前角色不能创建标书（需负责人、商务或编写人员）</span>
        </div>
      </div>

      <div v-else class="editor-layout">
        <div class="page-card outline-panel">
          <div class="outline-head">
            <h3>目录</h3>
            <span class="spacer" />
            <el-button size="small" :icon="Plus" :disabled="locked" @click="openAddSection">添加章节</el-button>
          </div>
          <div class="outline-list">
            <div
              v-for="s in (doc?.sections || [])"
              :key="s.id"
              class="outline-item"
              :class="['lv' + s.level, { on: s.id === curId && view === 'section' }]"
              :title="s.title + (s.placeholders ? '（' + s.placeholders + ' 处待补充）' : '')"
              @click="selectSection(s.id)"
            >
              <span class="dot" :class="dotClass(s)"></span>
              <span class="outline-title">{{ s.title }}</span>
              <span v-if="s.placeholders" class="outline-count danger">{{ s.placeholders }} 待补</span>
              <span v-else-if="s.kind === 'tech' && s.ai_generated && !s.reviewed" class="outline-count warn">待审核</span>
            </div>
            <div v-if="!(doc?.sections || []).length" class="empty-box" style="padding: 20px 8px">
              <b>还没有章节</b>
              <span>可在左侧添加章节或重建目录</span>
            </div>
          </div>
          <div class="outline-legend small muted">
            <span class="dot err"></span> 有待补充　<span class="dot warn"></span> AI 起草待审核　<span class="dot ok"></span> 已完成
          </div>
        </div>

        <div class="editor-main">
          <template v-if="view === 'section'">
            <div v-if="selectedSection" class="page-card">
              <div class="section-head-row">
                <el-input v-model="form.title" :disabled="locked" placeholder="章节标题" @input="markDirty" />
                <el-select v-model="form.level" :disabled="locked" style="width: 90px" @change="markDirty">
                  <el-option v-for="l in [1, 2, 3]" :key="l" :value="l" :label="l + ' 级'" />
                </el-select>
              </div>

              <div class="badge-row small">
                <el-tag size="small" type="info" effect="plain">{{ KIND[selectedSection.kind] || selectedSection.kind }}</el-tag>
                <el-tag v-if="selectedSection.ai_generated" size="small" :type="selectedSection.reviewed ? 'success' : 'warning'">
                  {{ selectedSection.reviewed ? 'AI 起草 · 已审核' : 'AI 起草 · 待审核' }}
                </el-tag>
                <el-tag v-if="selectedSection.placeholders" size="small" type="danger">{{ selectedSection.placeholders }} 处【待补充】</el-tag>
                <span class="muted">{{ selectedSection.chars }} 字</span>
                <span v-if="(selectedSection.refs || []).length" class="muted">引用资料 {{ (selectedSection.refs || []).length }} 条</span>
                <span class="spacer" />
                <span class="muted">Ctrl+S 保存</span>
              </div>

              <details v-if="selectedSection.requirement" class="req-details" :open="selectedSection.kind === 'tech'">
                <summary class="small muted">本章评分要求 / 编写要求</summary>
                <div class="req-box">{{ selectedSection.requirement }}</div>
              </details>

              <div class="action-bar">
                <template v-if="!locked">
                  <template v-if="selectedSection.kind === 'tech'">
                    <el-button type="primary" :disabled="regeneratingId === selectedSection.id" @click="openAIDialog(selectedSection)">AI 起草本章</el-button>
                    <el-select v-model="rewritePreset" placeholder="AI 改写…" style="width: 168px" @change="onRewriteChange">
                      <el-option v-for="o in REWRITE_OPTIONS" :key="o.value" :value="o.value" :label="o.label" />
                    </el-select>
                  </template>
                  <el-button
                    v-if="REGEN_KINDS.includes(selectedSection.kind)"
                    :loading="regeneratingId === selectedSection.id"
                    :title="selectedSection.kind === 'tech' ? '不用 AI，按评分要求搭骨架并引用方案素材' : '按资料库最新数据重新填写'"
                    @click="regenerateSection(selectedSection)"
                  >
                    {{ selectedSection.kind === 'tech' ? '生成骨架' : '按资料库重新生成' }}
                  </el-button>
                  <el-button v-if="LIBCAT[selectedSection.kind]" @click="openRefs">选择引用的资料</el-button>
                </template>
                <el-button @click="openVersions">版本记录</el-button>
                <el-button v-if="selectedSection.ai_generated && !selectedSection.reviewed && !locked" @click="markReviewed">标记已审核</el-button>
                <span class="spacer" />
                <template v-if="!locked">
                  <el-button size="small" title="上移" @click="moveSection(selectedSection, 'up')">↑</el-button>
                  <el-button size="small" title="下移" @click="moveSection(selectedSection, 'down')">↓</el-button>
                  <el-button size="small" type="danger" plain :icon="Delete" @click="deleteSection(selectedSection)">删除</el-button>
                </template>
              </div>

              <el-input
                v-if="!preview"
                v-model="form.content"
                type="textarea"
                :rows="18"
                :disabled="locked"
                class="content-input"
                resize="vertical"
                @input="markDirty"
                @keydown="onEditorKeydown"
              />
              <div v-if="preview" class="preview-box md-preview" v-html="previewHtml"></div>

              <div class="editor-foot">
                <el-button :icon="preview ? EditPen : View" @click="preview = !preview">{{ preview ? '编辑' : '预览' }}</el-button>
                <el-button type="primary" :loading="saving" :disabled="locked || !dirty" @click="save()">保存</el-button>
              </div>

              <details class="help-details small muted">
                <summary>写作格式说明</summary>
                <div class="pre help-pre">{{ WRITE_HELP }}</div>
              </details>
            </div>

            <div v-else class="page-card">
              <div class="empty-box">
                <b>还没有章节</b>
                <div class="mb">可以点击左侧「添加章节」或顶部「重建目录」。</div>
                <el-button v-if="!locked" type="primary" :icon="Plus" @click="openAddSection">添加章节</el-button>
              </div>
            </div>

            <p v-if="selectedSection && (selectedSection.kind === 'form' || selectedSection.kind === 'price')" class="small muted form-tip">
              格式文件按「主体与订阅」里的公司信息和「报价」自动填写。改了公司信息或报价后，点「按资料库重新生成」即可同步。
            </p>
          </template>

          <div v-else-if="view === 'price'" class="page-card">
            <div class="panel-head">
              <div>
                <h3>报价</h3>
                <div class="hint">价格由人决定，系统不做自动定价。保存后，开标一览表和投标函里的金额（含大写）会自动同步。</div>
              </div>
              <el-button :icon="ArrowLeft" @click="backToSection">返回章节</el-button>
            </div>

            <div class="table-wrap mt">
              <el-table :data="priceForm.items" size="small" border class="price-table">
                <el-table-column label="名称" min-width="150">
                  <template #default="{ row }"><el-input v-model="row.name" placeholder="名称" @input="markPriceDirty" /></template>
                </el-table-column>
                <el-table-column label="品牌/规格型号" min-width="150">
                  <template #default="{ row }"><el-input v-model="row.spec" placeholder="品牌/规格" @input="markPriceDirty" /></template>
                </el-table-column>
                <el-table-column label="数量" width="96">
                  <template #default="{ row }"><el-input v-model="row.qty" type="number" placeholder="数量" @input="markPriceDirty" /></template>
                </el-table-column>
                <el-table-column label="单位" width="86">
                  <template #default="{ row }"><el-input v-model="row.unit" placeholder="单位" @input="markPriceDirty" /></template>
                </el-table-column>
                <el-table-column label="单价（元）" width="126">
                  <template #default="{ row }"><el-input v-model="row.unit_price" type="number" placeholder="单价（元）" @input="markPriceDirty" /></template>
                </el-table-column>
                <el-table-column label="小计（元）" width="126" align="right">
                  <template #default="{ row }"><span class="mono">{{ formatMoney(rowSubtotal(row)) }}</span></template>
                </el-table-column>
                <el-table-column label="" width="72" align="center">
                  <template #default="{ $index }">
                    <el-button link type="danger" size="small" :icon="Delete" @click="removePriceRow($index)">删</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </div>

            <div class="price-summary mt">
              <el-button size="small" :icon="Plus" @click="addPriceRow">添加一行</el-button>
              <span class="spacer" />
              <span>合计：</span>
              <b class="mono">{{ formatMoney(priceTotal) }} 元</b>
              <span v-if="priceBudgetHint" class="small" :class="priceOverBudget ? 'over-budget' : 'muted'">{{ priceBudgetHint }}</span>
            </div>
            <div class="small mt">投标总价（大写）：<b>{{ priceTotalUpper }}</b></div>

            <div class="price-extra mt">
              <el-form label-position="top">
                <div class="form-grid">
                  <el-form-item label="交货期/服务期/工期">
                    <el-input v-model="priceForm.delivery" placeholder="交货期/服务期/工期" @input="markPriceDirty" />
                  </el-form-item>
                  <el-form-item label="质保期">
                    <el-input v-model="priceForm.warranty" placeholder="质保期" @input="markPriceDirty" />
                  </el-form-item>
                  <el-form-item label="报价说明" class="span-2">
                    <el-input v-model="priceForm.tax_note" type="textarea" :rows="2" placeholder="例如：含税、含运输安装调试培训等全部费用" @input="markPriceDirty" />
                  </el-form-item>
                </div>
              </el-form>
            </div>

            <div class="editor-foot">
              <span v-if="!canQuote" class="hint">当前角色不能保存报价（需负责人、商务、编写或财务角色）</span>
              <el-button :disabled="!priceDirty" @click="loadPriceForm">重置</el-button>
              <el-button type="primary" :loading="savingPrice" :disabled="!canQuote" @click="savePrice">保存报价</el-button>
            </div>
          </div>

          <div v-else-if="view === 'versions'" class="page-card">
            <div class="panel-head">
              <div>
                <h3>版本记录：{{ versionsSection?.title }}</h3>
                <div class="hint">每次覆盖已有内容时，旧内容会自动保存在这里</div>
              </div>
              <el-button :icon="ArrowLeft" @click="backToSection">返回编辑</el-button>
            </div>
            <el-table v-loading="versionsLoading" :data="versions" size="small" class="mt">
              <el-table-column label="时间" prop="created_at" width="160" />
              <el-table-column label="人员" prop="user_name" width="110" />
              <el-table-column label="说明" prop="note" min-width="150" show-overflow-tooltip />
              <el-table-column label="字数" prop="chars" width="78" align="right" />
              <el-table-column label="内容预览" min-width="260">
                <template #default="{ row }"><div class="small pre version-preview">{{ row.preview }}</div></template>
              </el-table-column>
              <el-table-column label="" width="120" fixed="right">
                <template #default="{ row }">
                  <el-button size="small" :loading="restoringId === row.id" @click="restoreVersion(row)">恢复此版本</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <div class="empty-box">
                  <b>还没有历史版本</b>
                  <span>每次覆盖已有内容时，旧内容会自动保存在这里</span>
                </div>
              </template>
            </el-table>
          </div>

          <div v-else-if="view === 'check'" class="page-card">
            <div class="panel-head">
              <div>
                <h3>合规体检</h3>
                <div class="hint">检查：待补充、报价一致性与超限价、资质过期、旧项目信息残留、主体混用、格式文件缺失、★条款响应、评分点覆盖、雷同与串标风险。</div>
              </div>
              <el-button :icon="ArrowLeft" @click="backToSection">返回章节</el-button>
            </div>
            <div class="toolbar mt">
              <el-button type="primary" :loading="checkRunning === 'normal'" @click="runCheck(false)">运行合规体检</el-button>
              <el-button :loading="checkRunning === 'ai'" @click="runCheck(true)">体检 + AI 逐条核对★条款</el-button>
            </div>

            <div v-loading="checkLoading">
              <template v-if="checkResult">
                <div class="kpi-grid">
                  <div class="kpi-card check-kpi">
                    <div class="v" :style="{ color: (checkResult.summary?.error || 0) > 0 ? 'var(--tg-danger)' : 'var(--tg-success)' }">{{ checkResult.summary?.error || 0 }}</div>
                    <div class="k">必须修改</div>
                  </div>
                  <div class="kpi-card check-kpi">
                    <div class="v" style="color: var(--tg-warning)">{{ checkResult.summary?.warning || 0 }}</div>
                    <div class="k">警告</div>
                  </div>
                  <div class="kpi-card check-kpi">
                    <div class="v" style="color: var(--tg-text-2)">{{ checkResult.summary?.info || 0 }}</div>
                    <div class="k">提示</div>
                  </div>
                  <div class="kpi-card check-kpi">
                    <div class="v" :style="{ color: checkResult.passed ? 'var(--tg-success)' : 'var(--tg-danger)' }">{{ checkResult.passed ? '通过' : '未通过' }}</div>
                    <div class="k">体检时间 {{ (checkResult.checked_at || '').slice(5, 16) }}</div>
                  </div>
                </div>

                <div class="section-title"><h3>体检结果</h3></div>
                <div v-if="(checkResult.items || []).length" class="check-list">
                  <div v-for="(it, idx) in checkResult.items" :key="idx" class="chk-item">
                    <el-tag size="small" :type="it.level === 'error' ? 'danger' : it.level === 'warning' ? 'warning' : 'info'">
                      {{ it.level === 'error' ? '必须修改' : it.level === 'warning' ? '警告' : '提示' }}
                    </el-tag>
                    <div class="chk-body">
                      <div><el-tag size="small" type="info" effect="plain">{{ it.category }}</el-tag> {{ it.title }}</div>
                      <div v-if="it.detail" class="small muted pre chk-detail">{{ it.detail }}</div>
                    </div>
                    <el-button v-if="it.section_id" size="small" @click="gotoSection(it.section_id)">去修改</el-button>
                  </div>
                </div>
                <div v-else class="empty-box"><b>没有发现问题</b></div>
              </template>
              <div v-else class="empty-box">
                <b>还没有体检记录</b>
                <div>建议每次修改后、提交审核前都跑一次</div>
              </div>
            </div>

            <template v-if="checkHistory.length > 1">
              <div class="section-title"><h3>历史体检记录</h3></div>
              <el-table :data="checkHistory" size="small" @row-click="showCheckRow">
                <el-table-column label="时间" prop="created_at" width="170" />
                <el-table-column label="必须修改" width="90" align="right">
                  <template #default="{ row }">{{ row.result?.summary?.error || 0 }}</template>
                </el-table-column>
                <el-table-column label="警告" width="80" align="right">
                  <template #default="{ row }">{{ row.result?.summary?.warning || 0 }}</template>
                </el-table-column>
                <el-table-column label="提示" width="80" align="right">
                  <template #default="{ row }">{{ row.result?.summary?.info || 0 }}</template>
                </el-table-column>
                <el-table-column label="结论" width="90">
                  <template #default="{ row }">{{ row.result?.passed ? '通过' : '未通过' }}</template>
                </el-table-column>
                <el-table-column label="" width="90">
                  <template #default="{ row }">
                    <el-button link type="primary" size="small" @click.stop="showCheckRow(row)">查看</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </template>
          </div>
        </div>
      </div>
    </template>

    <!-- AI 起草 -->
    <el-dialog v-model="aiDialog.visible" :title="'AI 起草：' + (aiDialog.section?.title || '')" width="560px" destroy-on-close>
      <p class="small muted">AI 只依据招标文件原文、项目信息和资料库里的方案素材写作；不会编造证书、业绩和人员；找不到依据的数字会写成【待补充】。生成后请逐段核对再标记已审核。</p>
      <p v-if="(aiDialog.section?.content || '').trim()" class="small warn-text">当前内容会被替换（旧内容保留在版本记录里）。</p>
      <p v-if="dirty && aiDialog.section && aiDialog.section.id === curId" class="small warn-text">当前章节有未保存的修改，也会被覆盖。</p>
      <el-input v-model="aiDialog.extra" type="textarea" :rows="3" class="mt" placeholder="可选：本章的特别要求，例如「重点写冬季施工保障」「突出本地化服务团队」" />
      <template #footer>
        <el-button @click="aiDialog.visible = false">取消</el-button>
        <el-button type="primary" @click="startAIDraft">开始起草</el-button>
      </template>
    </el-dialog>

    <!-- 自定义改写 -->
    <el-dialog v-model="rewriteDialog.visible" title="自定义改写要求" width="520px" destroy-on-close>
      <el-input v-model="rewriteDialog.instruction" type="textarea" :rows="4" placeholder="例如：增加一节夜间施工降噪措施；把进度计划改成表格" />
      <template #footer>
        <el-button @click="rewriteDialog.visible = false">取消</el-button>
        <el-button type="primary" @click="submitCustomRewrite">开始改写</el-button>
      </template>
    </el-dialog>

    <!-- 添加章节 -->
    <el-dialog v-model="addDialog.visible" title="添加章节（插在当前章节之后）" width="560px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="章节标题">
          <el-input v-model="addDialog.form.title" maxlength="200" placeholder="章节标题" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="addDialog.form.kind" style="width: 100%">
            <el-option v-for="o in SECTION_KIND_OPTIONS" :key="o.value" :value="o.value" :label="o.label" />
          </el-select>
        </el-form-item>
        <el-form-item label="层级">
          <el-select v-model="addDialog.form.level" style="width: 100%">
            <el-option v-for="l in [1, 2, 3]" :key="l" :value="l" :label="l + ' 级'" />
          </el-select>
        </el-form-item>
        <el-form-item label="评分要求 / 编写要求（技术章节建议填写）">
          <el-input v-model="addDialog.form.requirement" type="textarea" :rows="4" placeholder="评分要求 / 编写要求（技术章节建议填写）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="addDialog.saving" @click="submitAddSection">添加</el-button>
      </template>
    </el-dialog>

    <!-- 引用资料 -->
    <el-dialog v-model="refsDialog.visible" :title="'选择引用的资料（' + (LIBCAT_NAME[refsDialog.cat] || '') + '）'" width="660px" destroy-on-close>
      <div v-loading="refsDialog.loading">
        <template v-if="refsDialog.items.length">
          <p class="small muted">不选则自动引用：资质全部、业绩按项目相关度挑选。过期证书会在体检时报错。</p>
          <el-checkbox-group v-model="refsDialog.chosen" class="ref-list">
            <el-checkbox v-for="it in refsDialog.items" :key="it.id" :value="it.id" class="ref-item">
              <span>{{ it.name }}</span>
              <el-tag v-if="it.level" size="small" type="info" effect="plain">{{ it.level }}</el-tag>
              <el-tag v-if="it.valid_to" size="small" :type="it.expire_state === 'expired' ? 'danger' : it.expire_state === 'soon' ? 'warning' : 'info'">至 {{ it.valid_to }}</el-tag>
              <span v-if="it.data?.client" class="muted small">{{ it.data.client }}</span>
              <span v-if="it.data?.position" class="muted small">{{ it.data.position }}{{ it.data.certs ? ' · ' + it.data.certs : '' }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </template>
        <div v-else-if="!refsDialog.loading" class="empty-box">
          <b>资料库里还没有这类资料</b>
          <el-button class="mt" @click="goLibraryFromRefs">去资料库添加</el-button>
        </div>
      </div>
      <template #footer>
        <el-button @click="refsDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="refsDialog.saving" @click="saveRefs">确定并重新生成本章</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.project-tabs-card { padding: 0 16px; margin-bottom: 12px; }
.project-tabs-card :deep(.el-tabs__header) { margin-bottom: 0; }
.editor-card { margin-bottom: 12px; padding: 10px 16px; }
.doc-toolbar { margin-bottom: 0; flex-wrap: wrap; }
.doc-title { font-size: 15px; font-weight: 500; color: var(--tg-text-1); }
.spacer { flex: 1; }
.doc-empty-text { max-width: 660px; margin: 0 auto 16px; line-height: 1.8; font-size: 13px; }
.editor-layout { display: grid; grid-template-columns: 280px minmax(0, 1fr); gap: 12px; align-items: start; }
.outline-panel { padding: 0; overflow: hidden; }
.outline-head { display: flex; align-items: center; gap: 8px; padding: 12px 14px; border-bottom: 1px solid var(--tg-divider); }
.outline-head h3 { font-size: 15px; }
.outline-list { padding: 6px; max-height: 70vh; overflow-y: auto; }
.outline-item { display: flex; align-items: center; gap: 8px; padding: 7px 8px; border-radius: 6px; cursor: pointer; color: var(--tg-text-2); font-size: 13px; line-height: 20px; }
.outline-item:hover { background: var(--tg-fill); }
.outline-item.on { background: var(--tg-selected); color: var(--tg-blue); font-weight: 500; }
.outline-item.lv2 { padding-left: 22px; }
.outline-item.lv3 { padding-left: 36px; }
.outline-title { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.outline-count { font-size: 11px; white-space: nowrap; }
.outline-count.danger { color: var(--tg-danger); }
.outline-count.warn { color: #A87500; }
.outline-legend { padding: 10px 14px; border-top: 1px solid var(--tg-divider); display: flex; align-items: center; flex-wrap: wrap; gap: 4px; }
.editor-main { min-width: 0; display: flex; flex-direction: column; gap: 12px; }
.section-head-row { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.badge-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.req-details { margin: 10px 0 0; border: 1px solid var(--tg-divider); border-radius: 6px; padding: 8px 10px; background: var(--tg-fill); }
.req-details summary { cursor: pointer; }
.req-box { margin-top: 6px; white-space: pre-wrap; font-size: 13px; line-height: 1.7; color: var(--tg-text-2); }
.action-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 12px 0; }
.content-input :deep(.el-textarea__inner) { font-family: inherit; font-size: 13px; line-height: 1.8; color: var(--tg-text-2); min-height: 420px; }
.preview-box { min-height: 420px; border: 1px solid var(--tg-border); border-radius: 4px; padding: 10px 14px; background: #fff; }
.md-preview :deep(h2) { font-size: 18px; line-height: 26px; margin: 12px 0 6px; }
.md-preview :deep(h3) { font-size: 16px; line-height: 24px; margin: 12px 0 6px; }
.md-preview :deep(h4) { font-size: 14px; line-height: 22px; margin: 10px 0 4px; }
.md-preview :deep(p) { margin: 8px 0; font-size: 13px; line-height: 1.8; }
.md-preview :deep(ul) { padding-left: 20px; margin: 6px 0; }
.md-preview :deep(li) { font-size: 13px; line-height: 1.8; }
.md-preview :deep(table) { border-collapse: collapse; width: 100%; margin: 8px 0; font-size: 13px; }
.md-preview :deep(td) { border: 1px solid var(--tg-divider); padding: 4px 8px; vertical-align: top; }
.md-preview :deep(blockquote) { border-left: 3px solid var(--tg-blue-disabled); margin: 8px 0; padding: 2px 10px; color: var(--tg-text-3); }
.md-preview :deep(hr) { border: none; border-top: 1px dashed var(--tg-border); margin: 12px 0; }
.md-preview :deep(.md-img) { margin: 8px 0; }
.md-preview :deep(img) { max-width: 100%; border-radius: 4px; }
.md-preview :deep(.ph) { color: var(--tg-danger); background: #FFF1F0; border-radius: 3px; padding: 0 2px; }
.md-preview :deep(b) { font-weight: 600; }
.editor-foot { display: flex; justify-content: flex-end; align-items: center; gap: 8px; margin-top: 12px; }
.help-details { margin-top: 12px; }
.help-details summary { cursor: pointer; }
.help-pre { margin-top: 6px; line-height: 1.8; }
.pre { white-space: pre-wrap; word-break: break-word; }
.form-tip { margin: 0 4px; }
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.panel-head h3 { font-size: 16px; }
.version-preview { max-width: 420px; max-height: 120px; overflow: auto; }
.price-table :deep(.el-input__wrapper) { padding: 0 6px; }
.price-summary { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.over-budget { color: var(--tg-danger); }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.span-2 { grid-column: 1 / -1; }
.price-extra :deep(.el-form-item) { margin-bottom: 12px; }
.ref-list { display: flex; flex-direction: column; gap: 2px; max-height: 360px; overflow-y: auto; }
.ref-item { display: flex; align-items: center; height: auto; padding: 8px 0; margin-right: 0; border-bottom: 1px solid var(--tg-divider); white-space: normal; }
.ref-item :deep(.el-checkbox__label) { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; white-space: normal; }
.check-kpi { background: var(--tg-fill); border: 1px solid var(--tg-divider); padding: 12px; }
.check-list { display: flex; flex-direction: column; }
.chk-item { display: flex; align-items: flex-start; gap: 10px; padding: 10px 0; border-bottom: 1px solid var(--tg-divider); }
.chk-item:last-child { border-bottom: none; }
.chk-body { flex: 1; min-width: 0; }
.chk-detail { margin-top: 4px; }
.warn-text { color: #A87500; }
@media (max-width: 1000px) {
  .editor-layout { grid-template-columns: minmax(0, 1fr); }
  .outline-list { max-height: 260px; }
  .form-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
