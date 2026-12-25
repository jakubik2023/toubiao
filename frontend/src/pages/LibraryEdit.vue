<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowLeft, Upload, Download, Delete } from '@element-plus/icons-vue';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import { get, post, put, upload, download, pickFiles } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const CATS = [
  { key: 'qualification', label: '资质证书' },
  { key: 'basic', label: '基础资料' },
  { key: 'performance', label: '业绩' },
  { key: 'personnel', label: '人员' },
  { key: 'solution', label: '方案素材' },
  { key: 'history_bid', label: '历史标书' },
];
const CAT_KEYS = CATS.map(c => c.key);
const CAT_LABEL: Record<string, string> = Object.fromEntries(CATS.map(c => [c.key, c.label]));

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const isNew = computed(() => !route.params.id);
const item = ref<any>(null);
const loading = ref(true);
const saving = ref(false);
const uploading = ref(false);
const metaLoading = ref(false);
const files = ref<any[]>([]);
const projects = ref<any[]>([]);
const canWrite = computed(() => auth.can('manager', 'sales', 'writer'));
const initialized = ref(false);
const dirty = ref(false);

const form = reactive<any>({
  category: 'qualification',
  company_id: 0,
  name: '',
  number: '',
  issuer: '',
  level: '',
  valid_from: '',
  valid_to: '',
  tags: '',
  content: '',
  data: {} as Record<string, any>,
  file_ids: [] as number[],
});

const isQualBasic = computed(() => form.category === 'qualification' || form.category === 'basic');
const isPerformance = computed(() => form.category === 'performance');
const isPersonnel = computed(() => form.category === 'personnel');
const isSolutionLike = computed(() => form.category === 'solution' || form.category === 'history_bid');
const nameLabel = computed(() => (form.category === 'personnel' ? '姓名' : '名称'));
const pageTitle = computed(() => (isNew.value ? '新增资料' : '编辑资料'));
const pageSub = computed(() => {
  const label = CAT_LABEL[form.category] || '';
  if (!isNew.value && item.value) return label + ' · ' + item.value.name;
  return label ? label + '：按类别填写对应字段' : '';
});

watch(form, () => { if (initialized.value) dirty.value = true; }, { deep: true });

function finishInit() {
  dirty.value = false;
  nextTick(() => {
    dirty.value = false;
    initialized.value = true;
  });
}

function populate(d: any) {
  initialized.value = false;
  form.category = CAT_KEYS.includes(d.category) ? d.category : 'qualification';
  form.company_id = d.company_id || 0;
  form.name = d.name || '';
  form.number = d.number || '';
  form.issuer = d.issuer || '';
  form.level = d.level || '';
  form.valid_from = d.valid_from || '';
  form.valid_to = d.valid_to || '';
  form.tags = d.tags || '';
  form.content = d.content || '';
  const data: Record<string, any> = { ...(d.data || {}) };
  ['client', 'amount_wan', 'sign_date', 'finish_date', 'industry', 'position', 'certs', 'title', 'occupied_by', 'note'].forEach(k => {
    if (data[k] === undefined || data[k] === null) data[k] = '';
  });
  form.data = data;
  form.file_ids = Array.isArray(d.file_ids) ? d.file_ids.slice() : [];
}

function isImage(f: any): boolean {
  const mime = String(f.mime || '');
  if (mime.startsWith('image/')) return true;
  return /\.(png|jpe?g|gif|webp|bmp|svg)$/i.test(String(f.filename || ''));
}
const imageFiles = computed(() => files.value.filter(isImage));
const imagePreviewList = computed(() => imageFiles.value.map((f: any) => '/api/files/' + f.id + '?inline=1'));
function imageIndex(f: any) { return Math.max(0, imageFiles.value.findIndex((x: any) => x.id === f.id)); }
function fileSizeText(f: any) { return Math.round(Number(f.size || 0) / 1024) + ' KB'; }

const downloadingId = ref<number | null>(null);
async function downloadFile(f: any) {
  downloadingId.value = f.id;
  try { await download('/api/files/' + f.id, f.filename); } catch { /* 错误已提示 */ } finally { downloadingId.value = null; }
}

async function loadFileMeta() {
  if (!form.file_ids.length) { files.value = []; return; }
  metaLoading.value = true;
  try {
    const ids = form.file_ids.slice();
    const meta = await post<any[]>('/api/files/meta', { ids });
    files.value = (meta || []).slice().sort((a: any, b: any) => ids.indexOf(a.id) - ids.indexOf(b.id));
  } catch { files.value = []; } finally { metaLoading.value = false; }
}

async function uploadFiles() {
  const picked = await pickFiles(true, 'image/*,.pdf,.doc,.docx');
  if (!picked.length) return;
  const tooBig = picked.find(f => f.size > 100 * 1024 * 1024);
  if (tooBig) { ElMessage.error('文件「' + tooBig.name + '」超过 100MB，请压缩后再上传'); return; }
  uploading.value = true;
  const ids: number[] = [];
  try {
    for (const file of picked) {
      try {
        const res = await upload(file, 'library');
        if (res?.id) ids.push(res.id);
      } catch { /* 单个失败继续 */ }
    }
    if (ids.length) {
      form.file_ids.push(...ids);
      await loadFileMeta();
      ElMessage.success('已上传 ' + ids.length + ' 个附件');
    }
  } finally {
    uploading.value = false;
  }
}

function removeFile(fid: number) {
  form.file_ids = form.file_ids.filter((i: number) => i !== fid);
  loadFileMeta();
}

function buildData() {
  const d: Record<string, any> = isNew.value ? {} : { ...(item.value?.data || {}) };
  if (form.data.note !== undefined && form.data.note !== null && String(form.data.note).trim() !== '') d.note = form.data.note;
  else delete d.note;
  if (form.data.project_id !== undefined && form.data.project_id !== null && form.data.project_id !== '') d.project_id = Number(form.data.project_id);
  else delete d.project_id;
  if (isPerformance.value) {
    d.client = form.data.client || '';
    d.amount_wan = (form.data.amount_wan === '' || form.data.amount_wan === undefined || form.data.amount_wan === null) ? '' : Number(form.data.amount_wan);
    d.sign_date = form.data.sign_date || '';
    d.finish_date = form.data.finish_date || '';
    d.industry = form.data.industry || '';
  } else if (isPersonnel.value) {
    d.position = form.data.position || '';
    d.certs = form.data.certs || '';
    d.title = form.data.title || '';
    d.occupied_by = form.data.occupied_by || '';
  }
  return d;
}

async function save() {
  if (!canWrite.value || saving.value) return;
  if (!form.company_id) { ElMessage.warning('请选择所属主体'); return; }
  if (!form.name.trim()) { ElMessage.warning('请填写' + nameLabel.value); return; }
  if (isPerformance.value && form.data.amount_wan !== '' && form.data.amount_wan !== undefined && Number.isNaN(Number(form.data.amount_wan))) {
    ElMessage.warning('合同金额（万元）请填写数字');
    return;
  }
  saving.value = true;
  try {
    const body = {
      company_id: Number(form.company_id),
      category: form.category,
      name: form.name.trim(),
      level: form.level || '',
      number: form.number || '',
      issuer: form.issuer || '',
      valid_from: form.valid_from || '',
      valid_to: form.valid_to || '',
      tags: form.tags || '',
      content: form.content || '',
      file_ids: form.file_ids.slice(),
      data: buildData(),
    };
    const saved = isNew.value
      ? await post<any>('/api/library', body)
      : await put<any>('/api/library/' + route.params.id, body);
    initialized.value = false;
    dirty.value = false;
    ElMessage.success('已保存');
    router.push('/library/' + saved.id);
  } catch { /* 错误已提示 */ } finally {
    saving.value = false;
  }
}

function cancel() {
  if (isNew.value) router.push({ path: '/library', query: { cat: form.category } });
  else router.push('/library/' + route.params.id);
}

async function loadItem() {
  loading.value = true;
  try {
    const d = await get<any>('/api/library/' + route.params.id);
    item.value = d;
    populate(d);
    await loadFileMeta();
  } catch {
    item.value = null;
  } finally {
    loading.value = false;
    finishInit();
  }
}

async function loadProjects() {
  try {
    const p = await get<any>('/api/projects', { quiet: true });
    projects.value = p?.items || [];
  } catch { projects.value = []; }
}

async function init() {
  if (!auth.companies.length) await auth.loadCompanies();
  if (isNew.value) {
    const catQ = String(route.query.cat || '');
    form.category = CAT_KEYS.includes(catQ) ? catQ : 'qualification';
    const cidQ = Number(route.query.company_id) || 0;
    const validQ = auth.companies.some((c: any) => c.id === cidQ);
    const validCid = auth.companies.some((c: any) => c.id === auth.cid);
    form.company_id = validQ ? cidQ : (validCid ? auth.cid : (auth.companies[0]?.id || 0));
    form.data = { client: '', amount_wan: '', sign_date: '', finish_date: '', industry: '', position: '', certs: '', title: '', occupied_by: '', note: '', project_id: '' };
    loading.value = false;
    finishInit();
  } else {
    await loadItem();
  }
  loadProjects();
}

function onBeforeUnload(e: BeforeUnloadEvent) {
  if (dirty.value) { e.preventDefault(); e.returnValue = ''; }
}

onBeforeRouteLeave(async () => {
  if (!dirty.value) return true;
  try {
    await ElMessageBox.confirm('当前有未保存的修改，离开后将丢失。确定离开吗？', '未保存提醒', {
      confirmButtonText: '离开', cancelButtonText: '继续编辑', type: 'warning',
    });
    return true;
  } catch { return false; }
});

onMounted(() => {
  window.addEventListener('beforeunload', onBeforeUnload);
  init();
});
onBeforeUnmount(() => { window.removeEventListener('beforeunload', onBeforeUnload); });
</script>

<template>
  <div>
    <PageHeader :title="pageTitle" :sub="pageSub">
      <el-button :icon="ArrowLeft" @click="cancel">取消</el-button>
      <el-button v-if="canWrite" type="primary" :loading="saving" @click="save">保存</el-button>
    </PageHeader>

    <div v-if="!canWrite" class="page-card">
      <div class="empty-box">
        <b>没有编辑资料的权限</b>
        <div class="mb">新增、编辑、删除资料需要负责人、商务或编写人员角色。</div>
        <el-button @click="cancel">返回</el-button>
      </div>
    </div>

    <div v-else-if="loading" class="page-card">
      <el-skeleton :rows="8" animated />
    </div>

    <div v-else-if="!isNew && !item" class="page-card">
      <div class="empty-box">
        <b>未找到该资料</b>
        <div class="mb">记录可能已被删除，或加载失败。</div>
        <el-button type="primary" @click="router.push('/library')">返回资料库</el-button>
      </div>
    </div>

    <div v-else-if="isNew && !auth.companies.length" class="page-card">
      <div class="empty-box">
        <b>还没有投标主体</b>
        <div class="mb">资料库按主体隔离，请先添加主体</div>
        <el-button type="primary" @click="router.push('/companies')">添加主体</el-button>
      </div>
    </div>

    <template v-else>
      <div class="page-card">
        <div class="section-title" style="margin-top: 0"><h3>基本信息</h3></div>
        <el-form label-position="top" class="edit-form">
          <div class="form-grid">
            <el-form-item label="类型">
              <el-select v-model="form.category" :disabled="!isNew" style="width: 100%" placeholder="选择资料类型">
                <el-option v-for="c in CATS" :key="c.key" :value="c.key" :label="c.label" />
              </el-select>
              <div v-if="!isNew" class="hint">资料保存后不可更改类别</div>
            </el-form-item>

            <el-form-item label="所属主体">
              <CompanySelect v-if="isNew" :model-value="form.company_id" width="100%" @update:model-value="(v: number) => (form.company_id = v)" />
              <el-select v-else :model-value="form.company_id" disabled style="width: 100%">
                <el-option v-for="c in auth.companies" :key="c.id" :value="c.id" :label="c.short_name || c.name" />
              </el-select>
            </el-form-item>

            <el-form-item :label="nameLabel" class="span-2" required>
          <el-input v-model="form.name" maxlength="200" :placeholder="form.category === 'personnel' ? '填写姓名' : '填写名称'" />
            </el-form-item>

            <template v-if="isQualBasic">
              <el-form-item label="等级（如：二级、甲级）">
                <el-input v-model="form.level" placeholder="如：二级、甲级" />
              </el-form-item>
              <el-form-item label="证书编号">
                <el-input v-model="form.number" placeholder="证书编号" />
              </el-form-item>
              <el-form-item label="发证机关">
                <el-input v-model="form.issuer" placeholder="发证机关" />
              </el-form-item>
              <el-form-item label="发证日期">
                <el-date-picker v-model="form.valid_from" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width: 100%" />
              </el-form-item>
              <el-form-item label="有效期至（长期留空）">
                <el-date-picker v-model="form.valid_to" type="date" value-format="YYYY-MM-DD" placeholder="长期留空" style="width: 100%" />
              </el-form-item>
            </template>

            <template v-if="isPerformance">
              <el-form-item label="客户/采购人">
                <el-input v-model="form.data.client" placeholder="客户/采购人" />
              </el-form-item>
              <el-form-item label="合同金额（万元）">
                <el-input v-model="form.data.amount_wan" type="number" placeholder="合同金额（万元）" />
              </el-form-item>
              <el-form-item label="签订日期">
                <el-date-picker v-model="form.data.sign_date" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width: 100%" />
              </el-form-item>
              <el-form-item label="完成/验收日期">
                <el-date-picker v-model="form.data.finish_date" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width: 100%" />
              </el-form-item>
              <el-form-item label="行业">
                <el-input v-model="form.data.industry" placeholder="行业" />
              </el-form-item>
            </template>

            <template v-if="isPersonnel">
              <el-form-item label="岗位（如：项目经理）">
                <el-input v-model="form.data.position" placeholder="如：项目经理" />
              </el-form-item>
              <el-form-item label="执业证书（如：一级建造师（机电））">
                <el-input v-model="form.data.certs" placeholder="如：一级建造师（机电）" />
              </el-form-item>
              <el-form-item label="证书编号">
                <el-input v-model="form.number" placeholder="证书编号" />
              </el-form-item>
              <el-form-item label="证书有效期至">
                <el-date-picker v-model="form.valid_to" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width: 100%" />
              </el-form-item>
              <el-form-item label="职称">
                <el-input v-model="form.data.title" placeholder="职称" />
              </el-form-item>
              <el-form-item label="在建项目占用（没有留空）">
                <el-input v-model="form.data.occupied_by" placeholder="如：XX项目" />
              </el-form-item>
            </template>

            <el-form-item label="标签（逗号分隔，便于检索匹配）" class="span-2">
              <el-input v-model="form.tags" placeholder="例如：消防, 施工, 一级资质" />
            </el-form-item>

            <el-form-item label="备注" class="span-2">
              <el-input v-model="form.data.note" type="textarea" :rows="2" placeholder="补充说明（选填）" />
            </el-form-item>

            <el-form-item label="关联项目（选填）" class="span-2">
              <el-select v-model="form.data.project_id" filterable clearable placeholder="选择关联的投标项目" style="width: 100%">
                <el-option v-for="p in projects" :key="p.id" :value="p.id" :label="p.name + (p.project_no ? '（' + p.project_no + '）' : '')" />
              </el-select>
            </el-form-item>
          </div>
        </el-form>

        <template v-if="isSolutionLike">
          <div class="section-title"><h3>正文</h3></div>
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="14"
            placeholder="正文（支持 # 小标题、| 表格 |）"
          />
        </template>
      </div>

      <div v-if="isPerformance" class="page-card mt">
        <div class="section-title" style="margin-top: 0"><h3>项目内容简介</h3></div>
        <el-input v-model="form.content" type="textarea" :rows="4" placeholder="项目内容简介" />
      </div>

      <div class="page-card mt">
        <div class="section-title" style="margin-top: 0"><h3>附件</h3></div>
        <div class="flex mb">
          <el-button :icon="Upload" :loading="uploading" @click="uploadFiles">上传附件</el-button>
          <span class="hint">证书扫描件请上传 JPG/PNG 图片，导出标书时会自动插入；支持图片、PDF、Word。</span>
        </div>
        <div v-if="metaLoading" class="hint">附件加载中…</div>
        <div v-else-if="!files.length" class="empty-box" style="padding: 20px 8px">
          <b>还没有附件</b>
          <div class="small">证书扫描件请上传 JPG/PNG 图片，导出标书时会自动插入。</div>
        </div>
        <div v-else class="file-list">
          <div v-for="f in files" :key="f.id" class="file-row">
            <el-image
              v-if="isImage(f)"
              :src="'/api/files/' + f.id + '?inline=1'"
              :preview-src-list="imagePreviewList"
              :initial-index="imageIndex(f)"
              fit="cover"
              class="file-thumb"
              preview-teleported
              hide-on-click-modal
            />
            <div class="file-main">
              <div class="file-name" :title="f.filename">{{ f.filename }}</div>
              <div class="small muted">{{ fileSizeText(f) }} · {{ isImage(f) ? '点击图片可查看大图' : '附件' }}</div>
            </div>
            <el-button link type="primary" :icon="Download" :loading="downloadingId === f.id" @click="downloadFile(f)">下载</el-button>
            <el-button link type="danger" :icon="Delete" @click="removeFile(f.id)">移除</el-button>
          </div>
        </div>
      </div>

      <div class="page-card mt form-actions">
        <el-button @click="cancel">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.edit-form :deep(.el-form-item__label) { color: var(--tg-text-3); font-size: 13px; padding-bottom: 4px; }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.span-2 { grid-column: 1 / -1; }
.form-actions { display: flex; justify-content: flex-end; gap: 8px; }
.file-list { display: flex; flex-direction: column; gap: 10px; }
.file-row { display: flex; align-items: center; gap: 10px; padding: 10px; border: 1px solid var(--tg-divider); border-radius: 8px; background: #fff; }
.file-thumb { width: 56px; height: 56px; flex: none; border-radius: 6px; border: 1px solid var(--tg-divider); cursor: zoom-in; }
.file-main { min-width: 0; flex: 1; }
.file-name { font-size: 13px; color: var(--tg-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
@media (max-width: 900px) {
  .form-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
