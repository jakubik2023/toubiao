<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Plus, Upload, Search, Delete } from '@element-plus/icons-vue';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import { get, post, del, upload, pickFiles, qs } from '@/api/http';
import { useAuthStore } from '@/stores/auth';
import { short, nowStr } from '@/utils/format';

const CATS = [
  { key: 'qualification', label: '资质证书' },
  { key: 'basic', label: '基础资料' },
  { key: 'performance', label: '业绩' },
  { key: 'personnel', label: '人员' },
  { key: 'solution', label: '方案素材' },
  { key: 'history_bid', label: '历史标书' },
];
const CAT_KEYS = CATS.map(c => c.key);
const HINT: Record<string, string> = {
  basic: '营业执照、审计报告、纳税/社保证明、信用查询截图、法人身份证等。投标时作为通用证明材料自动引用。',
  qualification: '资质证书、ISO 体系认证、安全生产许可证、专利/软著、荣誉。填写有效期，系统会提前提醒续期，并在投标前检查是否过期。',
  performance: '合同、中标通知书、验收报告。填写客户、金额、签订日期和标签，写标时按项目相关度自动挑选。',
  personnel: '项目经理、技术负责人等。填写岗位、证书和在建项目占用情况（同一人不能同时在两个项目任项目经理）。',
  solution: '技术方案、施工组织设计、服务方案、售后承诺等可复用素材。AI 写标时会检索这里，只借鉴写法，不照搬项目数据。',
  history_bid: '过往投标文件（标注中标/未中标）。登记结果后系统也会自动存入。',
};

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const cat = computed<string>(() => {
  const c = String(route.query.cat || 'qualification');
  return CAT_KEYS.includes(c) ? c : 'qualification';
});
const catLabel = computed(() => CATS.find(c => c.key === cat.value)?.label || '');
const catModel = computed<string>({
  get: () => cat.value,
  set: (v: string) => selectCat(String(v)),
});

const cid = ref(0);
const q = ref('');
const items = ref<any[]>([]);
const loading = ref(false);
const importing = ref(false);
const selected = ref<any[]>([]);
const canWrite = computed(() => auth.can('manager', 'sales', 'writer'));
const showImport = computed(() => cat.value === 'solution' || cat.value === 'history_bid');

let seq = 0;
async function load() {
  if (!cid.value) { items.value = []; return; }
  const my = ++seq;
  loading.value = true;
  selected.value = [];
  items.value = [];
  try {
    const rows = await get<any[]>('/api/library' + qs({ company_id: cid.value, category: cat.value, q: q.value.trim() }));
    if (my === seq) items.value = rows || [];
  } catch {
    if (my === seq) items.value = [];
  } finally {
    if (my === seq) loading.value = false;
  }
}

function search() { load(); }

function selectCat(k: string) {
  if (k === cat.value) return;
  router.replace({ path: '/library', query: { ...route.query, cat: k } });
}

function onCompany(v: number) {
  cid.value = Number(v) || 0;
  auth.setCompany(cid.value);
  load();
}

function goNew() {
  router.push({ path: '/library/new', query: { cat: cat.value, company_id: cid.value || undefined } });
}
function goDetail(it: any) { router.push('/library/' + it.id); }
function goEdit(it: any) { router.push('/library/' + it.id + '/edit'); }

function onSelectionChange(rows: any[]) { selected.value = rows; }

async function deleteOne(it: any) {
  try {
    await ElMessageBox.confirm('删除「' + it.name + '」？', '删除资料', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/library/' + it.id);
    ElMessage.success('已删除');
    await load();
  } catch { /* 错误已由请求层提示 */ }
}

async function batchDelete() {
  if (!selected.value.length) return;
  const rows = selected.value.slice();
  try {
    await ElMessageBox.confirm('删除选中的 ' + rows.length + ' 条资料？删除后不可恢复。', '批量删除', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  let ok = 0;
  for (const it of rows) {
    try { await del('/api/library/' + it.id); ok++; } catch { /* 单条失败继续 */ }
  }
  ElMessage.success('已删除 ' + ok + ' 条资料');
  await load();
}

async function importFile() {
  if (!showImport.value) return;
  const files = await pickFiles(false, '.pdf,.docx,.txt');
  if (!files.length) return;
  importing.value = true;
  try {
    ElMessage.info('上传并提取文字中…');
    const f = await upload(files[0], 'library');
    const it = await post<any>('/api/library/import_file', { company_id: cid.value, category: cat.value, file_id: f.id });
    const msg = '已导入「' + it.name + '」，共 ' + it.content_chars + ' 字' + (it.warning ? '。' + it.warning : '');
    if (it.warning) ElMessage({ type: 'warning', message: msg, duration: 6000 });
    else ElMessage.success(msg);
    await load();
  } catch { /* 错误已提示 */ } finally {
    importing.value = false;
  }
}

// 文本导入（沿用 POST /api/library，仅方案素材/历史标书显示）
const textDialog = reactive({ visible: false, saving: false, name: '', tags: '', content: '' });
function openTextImport() {
  textDialog.name = '';
  textDialog.tags = '';
  textDialog.content = '';
  textDialog.visible = true;
}
async function submitTextImport() {
  if (!textDialog.content.trim()) { ElMessage.warning('请粘贴正文内容'); return; }
  textDialog.saving = true;
  try {
    await post('/api/library', {
      company_id: cid.value,
      category: cat.value,
      name: textDialog.name.trim() || ('文本导入 ' + nowStr()),
      tags: textDialog.tags,
      content: textDialog.content,
      data: {},
      file_ids: [],
    });
    textDialog.visible = false;
    ElMessage.success('已导入');
    await load();
  } catch { /* 错误已提示 */ } finally {
    textDialog.saving = false;
  }
}

async function init() {
  if (!auth.companies.length) await auth.loadCompanies();
  const has = auth.companies.some(c => c.id === auth.cid);
  cid.value = has ? auth.cid : (auth.companies[0]?.id || 0);
  if (cid.value && auth.cid !== cid.value) auth.setCompany(cid.value);
  if (cid.value) load();
}

watch(cat, () => { if (cid.value) load(); });
onMounted(init);

function validityTag(row: any): { text: string; type: 'danger' | 'warning' | 'info' } | null {
  if (!row.valid_to) return null;
  if (row.expire_state === 'expired') return { text: row.valid_to + ' 已过期', type: 'danger' };
  if (row.expire_state === 'soon') return { text: row.valid_to + ' 将到期', type: 'warning' };
  return { text: row.valid_to, type: 'info' };
}
function certText(it: any) {
  return [it?.data?.certs, it?.data?.title].filter(Boolean).join('；');
}
</script>

<template>
  <div>
    <PageHeader title="企业资料库" sub="按主体隔离管理资质证书、业绩、人员、方案素材与历史标书">
      <template v-if="auth.companies.length && canWrite">
        <el-button v-if="showImport" :icon="Upload" :loading="importing" @click="importFile">从文件导入（PDF/Word）</el-button>
        <el-button v-if="showImport" @click="openTextImport">粘贴文本导入</el-button>
        <el-button type="primary" :icon="Plus" @click="goNew">新增</el-button>
      </template>
    </PageHeader>

    <div v-if="!auth.companies.length" class="page-card">
      <div class="empty-box">
        <b>还没有投标主体</b>
        <div class="mb">资料库按主体隔离，请先添加主体</div>
        <el-button type="primary" @click="router.push('/companies')">添加主体</el-button>
      </div>
    </div>

    <template v-else>
      <div class="page-card">
        <div class="toolbar">
          <span class="small muted">主体</span>
          <CompanySelect :model-value="cid" width="200px" @update:model-value="onCompany" />
          <el-input v-model="q" placeholder="搜索名称、编号、标签" style="width: 240px" clearable @keyup.enter="search" @clear="search">
            <template #prefix><el-icon><Search /></el-icon></template>
          </el-input>
          <el-button @click="search">搜索</el-button>
          <span class="spacer" />
          <span class="small muted">共 {{ items.length }} 条</span>
          <el-button v-if="canWrite && selected.length" type="danger" plain :icon="Delete" @click="batchDelete">
            批量删除（{{ selected.length }}）
          </el-button>
        </div>

        <el-tabs v-model="catModel" class="cat-tabs">
          <el-tab-pane v-for="c in CATS" :key="c.key" :label="c.label" :name="c.key" />
        </el-tabs>
        <p class="hint cat-hint">{{ HINT[cat] }}</p>
      </div>

      <div class="page-card mt">
        <el-table v-loading="loading" :data="items" row-key="id" @selection-change="onSelectionChange">
          <el-table-column v-if="canWrite" type="selection" width="44" />
          <el-table-column label="名称" min-width="180" show-overflow-tooltip>
            <template #default="{ row }">
              <router-link :to="'/library/' + row.id">{{ row.name }}</router-link>
            </template>
          </el-table-column>

          <template v-if="cat === 'qualification' || cat === 'basic'">
            <el-table-column label="等级" prop="level" min-width="90" />
            <el-table-column label="编号" prop="number" min-width="130" show-overflow-tooltip />
            <el-table-column label="发证机关" prop="issuer" min-width="140" show-overflow-tooltip />
            <el-table-column label="有效期至" min-width="160">
              <template #default="{ row }">
                <span v-if="!row.valid_to" class="muted">长期</span>
                <el-tag v-else size="small" :type="validityTag(row)?.type">{{ validityTag(row)?.text }}</el-tag>
              </template>
            </el-table-column>
          </template>

          <template v-if="cat === 'performance'">
            <el-table-column label="客户" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.data?.client || '' }}</template>
            </el-table-column>
            <el-table-column label="金额（万元）" min-width="110" align="right">
              <template #default="{ row }">{{ row.data?.amount_wan ?? '' }}</template>
            </el-table-column>
            <el-table-column label="签订日期" min-width="110">
              <template #default="{ row }">{{ row.data?.sign_date || '' }}</template>
            </el-table-column>
            <el-table-column label="标签" prop="tags" min-width="140" show-overflow-tooltip />
          </template>

          <template v-if="cat === 'personnel'">
            <el-table-column label="岗位" min-width="110">
              <template #default="{ row }">{{ row.data?.position || '' }}</template>
            </el-table-column>
            <el-table-column label="证书/职称" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ certText(row) }}</template>
            </el-table-column>
            <el-table-column label="证书有效期" min-width="160">
              <template #default="{ row }">
                <span v-if="!row.valid_to" class="muted">长期</span>
                <el-tag v-else size="small" :type="validityTag(row)?.type">{{ validityTag(row)?.text }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="在建占用" min-width="130">
              <template #default="{ row }">
                <el-tag v-if="row.data?.occupied_by" size="small" type="warning">{{ row.data.occupied_by }}</el-tag>
              </template>
            </el-table-column>
          </template>

          <template v-if="cat === 'solution' || cat === 'history_bid'">
            <el-table-column label="标签" prop="tags" min-width="120" show-overflow-tooltip />
            <el-table-column label="字数" prop="content_chars" min-width="80" align="right" />
            <el-table-column label="内容" min-width="220" show-overflow-tooltip>
              <template #default="{ row }"><span class="small muted">{{ short(row.content_preview, 80) }}</span></template>
            </el-table-column>
          </template>

          <el-table-column label="附件" min-width="80">
            <template #default="{ row }">{{ row.file_ids?.length ? row.file_ids.length + ' 个' : '' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click="goDetail(row)">详情</el-button>
              <el-button v-if="canWrite" link type="primary" size="small" @click="goEdit(row)">编辑</el-button>
              <el-button v-if="canWrite" link type="danger" size="small" @click="deleteOne(row)">删除</el-button>
            </template>
          </el-table-column>

          <template #empty>
            <div class="empty-box">
              <b>这一类还没有资料</b>
              <span v-if="canWrite">点右上角「新增」添加</span>
            </div>
          </template>
        </el-table>
      </div>
    </template>

    <el-dialog v-model="textDialog.visible" title="粘贴文本导入" width="640px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="名称（留空则按时间命名）">
          <el-input v-model="textDialog.name" maxlength="120" placeholder="例如：XX项目施工组织设计" />
        </el-form-item>
        <el-form-item label="标签（逗号分隔）">
          <el-input v-model="textDialog.tags" placeholder="例如：消防,施工组织" />
        </el-form-item>
        <el-form-item label="正文（支持 # 小标题、| 表格 |）">
          <el-input v-model="textDialog.content" type="textarea" :rows="12" placeholder="粘贴方案/历史标书正文" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="textDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="textDialog.saving" @click="submitTextImport">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.cat-tabs :deep(.el-tabs__header) { margin-bottom: 0; }
.cat-hint { margin: 10px 0 0; }
</style>
