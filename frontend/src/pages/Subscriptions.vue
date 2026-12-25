<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import { get, post } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const rematching = ref(false);
const rows = ref<any[]>([]);
const companyId = ref(Number(route.query.company_id) || 0);
const canWrite = computed(() => auth.can('manager', 'sales'));
const filtered = computed(() => companyId.value ? rows.value.filter(s => Number(s.company_id) === companyId.value) : rows.value);

const previewId = ref(0);
const previewName = ref('');
const previewLoading = ref(false);
const preview = ref<any>(null);

const NOTICE_TYPE_TEXT: Record<string, string> = {
  'tender': '只看招标/采购公告',
  'tender,change': '招标 + 更正',
  'tender,intention': '招标 + 采购意向',
  'tender,change,award,fail,intention': '全部类型',
};
function budgetText(s: any) {
  return (s.budget_min || s.budget_max) ? (s.budget_min || 0) + ' ~ ' + (s.budget_max || '不限') : '不限';
}
function companyLabel(row: any) {
  return row.company_name || auth.companyName(row.company_id) || '—';
}
function noticeText(row: any) {
  return NOTICE_TYPE_TEXT[row.notice_types || 'tender'] || row.notice_types || '—';
}

async function load() {
  loading.value = true;
  try {
    if (!auth.companies.length) await auth.loadCompanies();
    const list = await get<any[]>('/api/subscriptions');
    rows.value = list || [];
  } catch {
    rows.value = [];
  } finally {
    loading.value = false;
  }
}
onMounted(async () => {
  await load();
  const qp = Number(route.query.preview) || 0;
  if (qp) openPreview(qp);
});
watch(() => route.query.company_id, v => {
  companyId.value = Number(v) || 0;
});
watch(() => route.query.preview, v => {
  const id = Number(v) || 0;
  if (id) openPreview(id);
});

function goNew() {
  router.push({ path: '/subscriptions/new', query: companyId.value ? { company_id: companyId.value } : {} });
}
function goEdit(row: any) {
  if (!canWrite.value) return;
  router.push({ path: '/subscriptions/' + row.id + '/edit', query: row.company_id ? { company_id: row.company_id } : {} });
}
function closePreview() {
  previewId.value = 0; previewName.value = ''; preview.value = null;
  if (route.query.preview) {
    const q: Record<string, any> = { ...route.query };
    delete q.preview;
    router.replace({ path: '/subscriptions', query: q });
  }
}
async function openPreview(id: number) {
  const row = rows.value.find(x => Number(x.id) === id);
  previewId.value = id;
  previewName.value = row ? row.name : '';
  preview.value = null;
  previewLoading.value = true;
  try {
    preview.value = await post<any>('/api/subscriptions/' + id + '/preview');
  } catch {
    preview.value = null; previewId.value = 0; previewName.value = '';
    if (route.query.preview) {
      const q: Record<string, any> = { ...route.query };
      delete q.preview;
      router.replace({ path: '/subscriptions', query: q });
    }
  } finally {
    previewLoading.value = false;
  }
}
async function rematch() {
  if (!canWrite.value) return;
  rematching.value = true;
  try {
    const r = await post<any>('/api/subscriptions/rematch', { days: 7 });
    ElMessage.success('扫描 ' + r.scanned + ' 条公告，匹配 ' + r.matched + ' 条');
  } catch {} finally {
    rematching.value = false;
  }
}
</script>

<template>
  <PageHeader title="订阅规则" sub="订阅决定系统每天给每个主体推荐哪些标讯。订阅改动后，可以对最近 7 天已采集的公告重新匹配。">
    <el-button v-if="canWrite" :loading="rematching" title="订阅改动后，对最近 7 天已采集的公告重新匹配" @click="rematch">用最近 7 天公告重新匹配</el-button>
    <el-button v-if="canWrite" type="primary" @click="goNew">新增订阅</el-button>
  </PageHeader>

  <div v-if="previewId" class="page-card mb-16" v-loading="previewLoading">
    <div class="section-title" style="margin-top:0">
      <h3>订阅预览：{{ previewName }}</h3>
      <el-button size="small" @click="closePreview">关闭</el-button>
    </div>
    <template v-if="preview">
      <p class="mb">在最近 30 天已采集的 {{ preview.total_scanned }} 条公告里，能匹配到 <b>{{ preview.count }}</b> 条（下面是得分最高的 30 条）。</p>
      <el-table :data="preview.items || []" style="width:100%">
        <el-table-column label="公告" prop="title" min-width="280" />
        <el-table-column label="发布" width="120">
          <template #default="{ row }">{{ (row.publish_time || '').slice(0, 10) }}</template>
        </el-table-column>
        <el-table-column label="理由" min-width="260">
          <template #default="{ row }"><span class="small muted">{{ (row.reasons || []).join('；') }}</span></template>
        </el-table-column>
        <template #empty>
          <div class="empty-box">
            <b>一条都没匹配到</b>
            <div>关键词可能太窄，或者采集的公告还不够多</div>
          </div>
        </template>
      </el-table>
    </template>
  </div>

  <div class="page-card">
    <div class="toolbar">
      <span class="small muted">主体</span>
      <CompanySelect v-model="companyId" allowAll width="220px" />
      <span class="spacer" />
      <span class="small muted">共 {{ filtered.length }} 条订阅</span>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>
    <el-table v-loading="loading" :data="filtered" row-key="id" style="width:100%">
      <el-table-column label="主体" min-width="160">
        <template #default="{ row }">{{ companyLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="名称" min-width="160">
        <template #default="{ row }">
          <el-button v-if="canWrite" link type="primary" style="padding:0;height:auto" @click="goEdit(row)">{{ row.name }}</el-button>
          <span v-else>{{ row.name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="包含关键词" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">{{ row.keywords_include || '—' }}</template>
      </el-table-column>
      <el-table-column label="排除" min-width="120" show-overflow-tooltip>
        <template #default="{ row }">{{ row.keywords_exclude || '—' }}</template>
      </el-table-column>
      <el-table-column label="地区" min-width="110" show-overflow-tooltip>
        <template #default="{ row }">{{ row.regions || '—' }}</template>
      </el-table-column>
      <el-table-column label="预算（万元）" min-width="120">
        <template #default="{ row }">{{ budgetText(row) }}</template>
      </el-table-column>
      <el-table-column label="公告类型" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ noticeText(row) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openPreview(row.id)">预览效果</el-button>
          <el-button v-if="canWrite" link type="primary" @click="goEdit(row)">编辑</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <div class="empty-box">
          <b>还没有订阅</b>
          <div>没有订阅时不会推荐任何标讯</div>
        </div>
      </template>
    </el-table>
  </div>
</template>
