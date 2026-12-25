<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowLeft, Edit, Delete, Download } from '@element-plus/icons-vue';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, del, download } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const CAT_LABEL: Record<string, string> = {
  basic: '基础资料', qualification: '资质证书', performance: '业绩',
  personnel: '人员', solution: '方案素材', history_bid: '历史标书',
};
const KNOWN_DATA_KEYS = new Set([
  'client', 'amount_wan', 'sign_date', 'finish_date', 'industry',
  'position', 'certs', 'title', 'occupied_by', 'result', 'project_id',
  'related_project_id', 'score', 'note',
]);
const RESULT_LABEL: Record<string, string> = {
  won: '中标', lost: '未中标', failed: '流标/废标', abandoned: '放弃',
};

const item = ref<any>(null);
const files = ref<any[]>([]);
const projects = ref<any[]>([]);
const loading = ref(true);
const downloadingId = ref<number | null>(null);
const canWrite = computed(() => auth.can('manager', 'sales', 'writer'));
const categoryLabel = computed(() => {
  const it = item.value;
  return it?.category_name || CAT_LABEL[it?.category] || it?.category || '';
});

const isHistoryOrSolution = computed(() => item.value?.category === 'solution' || item.value?.category === 'history_bid');
const isQualBasic = computed(() => item.value?.category === 'qualification' || item.value?.category === 'basic');
const isPerformance = computed(() => item.value?.category === 'performance');
const isPersonnel = computed(() => item.value?.category === 'personnel');

const relatedProjectId = computed<number | null>(() => {
  const d = item.value?.data || {};
  const id = d.project_id ?? d.related_project_id;
  return id !== undefined && id !== null && String(id).trim() !== '' && !Number.isNaN(Number(id)) ? Number(id) : null;
});
const relatedProjectName = computed(() => {
  if (!relatedProjectId.value) return '';
  const p = projects.value.find((x: any) => x.id === relatedProjectId.value);
  return p ? p.name : '';
});

const extraEntries = computed<Array<[string, any]>>(() => {
  const d = item.value?.data || {};
  return Object.entries(d).filter(([k, v]) => !KNOWN_DATA_KEYS.has(k) && v !== '' && v !== null && v !== undefined && !(typeof v === 'object' && Object.keys(v as any).length === 0));
});

function expireState(it: any): string {
  if (it.expire_state) return it.expire_state;
  const vt = it.valid_to || '';
  if (!vt) return '';
  const today = new Date();
  const p = (n: number) => (n < 10 ? '0' + n : '' + n);
  const todayStr = today.getFullYear() + '-' + p(today.getMonth() + 1) + '-' + p(today.getDate());
  if (vt < todayStr) return 'expired';
  const soon = new Date(today.getTime() + 30 * 86400000);
  const soonStr = soon.getFullYear() + '-' + p(soon.getMonth() + 1) + '-' + p(soon.getDate());
  return vt <= soonStr ? 'soon' : '';
}
function validityType(it: any): 'danger' | 'warning' | 'info' {
  const st = expireState(it);
  return st === 'expired' ? 'danger' : st === 'soon' ? 'warning' : 'info';
}
function validityText(it: any) {
  if (!it.valid_to) return '长期';
  const st = expireState(it);
  return it.valid_to + (st === 'expired' ? ' 已过期' : st === 'soon' ? ' 将到期' : '');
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

async function downloadFile(f: any) {
  downloadingId.value = f.id;
  try { await download('/api/files/' + f.id, f.filename); } catch { /* 错误已提示 */ } finally { downloadingId.value = null; }
}

async function load() {
  loading.value = true;
  try {
    const d = await get<any>('/api/library/' + route.params.id);
    item.value = d;
    const ids: number[] = Array.isArray(d.file_ids) ? d.file_ids : [];
    if (ids.length) {
      try {
        const meta = await post<any[]>('/api/files/meta', { ids });
        files.value = (meta || []).slice().sort((a: any, b: any) => ids.indexOf(a.id) - ids.indexOf(b.id));
      } catch { files.value = []; }
    } else { files.value = []; }
  } catch {
    item.value = null;
    files.value = [];
  } finally {
    loading.value = false;
  }
  try {
    const p = await get<any>('/api/projects', { quiet: true });
    projects.value = p?.items || [];
  } catch { /* 忽略项目列表加载失败 */ }
}

function goEdit() { router.push('/library/' + route.params.id + '/edit'); }
function goBack() { router.push({ path: '/library', query: item.value?.category ? { cat: item.value.category } : {} }); }

async function deleteItem() {
  if (!item.value) return;
  try {
    await ElMessageBox.confirm('删除「' + item.value.name + '」？', '删除资料', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/library/' + item.value.id);
    ElMessage.success('已删除');
    router.push({ path: '/library', query: { cat: item.value.category } });
  } catch { /* 错误已提示 */ }
}

function valueText(v: any) {
  if (v === null || v === undefined || v === '') return '—';
  return typeof v === 'object' ? JSON.stringify(v) : String(v);
}

onMounted(load);
</script>

<template>
  <div>
    <PageHeader :title="item?.name || '资料详情'" :sub="item ? [categoryLabel, item.company_id ? '所属主体：' + (auth.companyName(item.company_id) || ('主体 #' + item.company_id)) : ''].filter(Boolean).join(' · ') : '查看资料详情、字段与附件'">
      <el-button :icon="ArrowLeft" @click="goBack">返回列表</el-button>
      <el-button v-if="item && canWrite" type="primary" :icon="Edit" @click="goEdit">编辑</el-button>
      <el-button v-if="item && canWrite" type="danger" plain :icon="Delete" @click="deleteItem">删除</el-button>
    </PageHeader>

    <div v-if="loading" class="page-card">
      <el-skeleton :rows="6" animated />
    </div>

    <div v-else-if="!item" class="page-card">
      <div class="empty-box">
        <b>未找到该资料</b>
        <div class="mb">记录可能已被删除，或加载失败。</div>
        <el-button type="primary" @click="goBack">返回资料库</el-button>
      </div>
    </div>

    <div v-else class="grid-2-wide">
      <div class="page-card">
        <div class="section-title" style="margin-top: 0"><h3>基本信息</h3></div>
        <el-descriptions :column="2" border size="small" class="detail-desc">
          <el-descriptions-item label="名称">{{ item.name }}</el-descriptions-item>
          <el-descriptions-item label="类别">{{ categoryLabel }}</el-descriptions-item>
          <el-descriptions-item label="所属主体">{{ auth.companyName(item.company_id) || ('主体 #' + item.company_id) }}</el-descriptions-item>
          <el-descriptions-item label="标签">{{ item.tags || '—' }}</el-descriptions-item>

          <template v-if="isQualBasic">
            <el-descriptions-item label="等级">{{ item.level || '—' }}</el-descriptions-item>
            <el-descriptions-item label="证书编号">{{ item.number || '—' }}</el-descriptions-item>
            <el-descriptions-item label="发证机关">{{ item.issuer || '—' }}</el-descriptions-item>
            <el-descriptions-item label="发证日期">{{ item.valid_from || '—' }}</el-descriptions-item>
            <el-descriptions-item label="有效期至">
              <span v-if="!item.valid_to" class="muted">长期</span>
              <el-tag v-else size="small" :type="validityType(item)">{{ validityText(item) }}</el-tag>
            </el-descriptions-item>
          </template>

          <template v-if="isPerformance">
            <el-descriptions-item label="客户/采购人">{{ item.data?.client || '—' }}</el-descriptions-item>
            <el-descriptions-item label="合同金额（万元）">{{ item.data?.amount_wan ?? '—' }}</el-descriptions-item>
            <el-descriptions-item label="签订日期">{{ item.data?.sign_date || '—' }}</el-descriptions-item>
            <el-descriptions-item label="完成/验收日期">{{ item.data?.finish_date || '—' }}</el-descriptions-item>
            <el-descriptions-item label="行业">{{ item.data?.industry || '—' }}</el-descriptions-item>
          </template>

          <template v-if="isPersonnel">
            <el-descriptions-item label="岗位">{{ item.data?.position || '—' }}</el-descriptions-item>
            <el-descriptions-item label="执业证书">{{ item.data?.certs || '—' }}</el-descriptions-item>
            <el-descriptions-item label="证书编号">{{ item.number || '—' }}</el-descriptions-item>
            <el-descriptions-item label="职称">{{ item.data?.title || '—' }}</el-descriptions-item>
            <el-descriptions-item label="证书有效期至">
              <span v-if="!item.valid_to" class="muted">长期</span>
              <el-tag v-else size="small" :type="validityType(item)">{{ validityText(item) }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="在建项目占用">
              <el-tag v-if="item.data?.occupied_by" size="small" type="warning">{{ item.data.occupied_by }}</el-tag>
              <span v-else>—</span>
            </el-descriptions-item>
          </template>

          <template v-if="item.category === 'history_bid'">
            <el-descriptions-item label="投标结果">{{ RESULT_LABEL[item.data?.result] || item.data?.result || '—' }}</el-descriptions-item>
            <el-descriptions-item label="得分">{{ item.data?.score ?? '—' }}</el-descriptions-item>
          </template>

          <el-descriptions-item v-if="item.data?.note" label="备注" :span="2">{{ item.data.note }}</el-descriptions-item>

          <el-descriptions-item v-if="relatedProjectId" label="关联项目" :span="2">
            <router-link :to="'/projects/' + relatedProjectId">
              {{ relatedProjectName ? relatedProjectName + '（#' + relatedProjectId + '）' : '项目 #' + relatedProjectId }}
            </router-link>
          </el-descriptions-item>

          <el-descriptions-item v-for="[k, v] in extraEntries" :key="k" :label="k" :span="2">{{ valueText(v) }}</el-descriptions-item>

          <el-descriptions-item label="创建时间">{{ item.created_at || '—' }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ item.updated_at || '—' }}</el-descriptions-item>
        </el-descriptions>

        <template v-if="item.content">
          <div class="section-title"><h3>{{ isHistoryOrSolution ? '正文' : '内容简介' }}</h3></div>
          <div class="content-box">{{ item.content }}</div>
        </template>
      </div>

      <div class="page-card">
        <div class="section-title" style="margin-top: 0">
          <h3>附件（{{ files.length }}）</h3>
        </div>
        <div v-if="!files.length" class="empty-box" style="padding: 28px 8px">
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
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.detail-desc :deep(.el-descriptions__label) { width: 130px; color: var(--tg-text-3); background: var(--tg-fill); font-weight: 400; }
.content-box { white-space: pre-wrap; word-break: break-word; font-size: 13px; line-height: 1.8; color: var(--tg-text-2); background: var(--tg-fill); border-radius: 8px; padding: 12px 14px; max-height: 620px; overflow-y: auto; }
.file-list { display: flex; flex-direction: column; gap: 10px; }
.file-row { display: flex; align-items: center; gap: 10px; padding: 10px; border: 1px solid var(--tg-divider); border-radius: 8px; background: #fff; }
.file-thumb { width: 56px; height: 56px; flex: none; border-radius: 6px; border: 1px solid var(--tg-divider); cursor: zoom-in; }
.file-main { min-width: 0; flex: 1; }
.file-name { font-size: 13px; color: var(--tg-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
