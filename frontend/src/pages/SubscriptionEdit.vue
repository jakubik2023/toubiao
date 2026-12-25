<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, put, del } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const saving = ref(false);
const notFound = ref(false);
const row = ref<any>(null);

const id = computed(() => Number(route.params.id) || 0);
const isNew = computed(() => !id.value);
const canWrite = computed(() => auth.can('manager', 'sales'));

const defaultCompanyId = () => Number(route.query.company_id) || auth.cid || (auth.companies[0] ? auth.companies[0].id : 0);
const blank = () => ({
  company_id: defaultCompanyId(),
  name: '',
  keywords_include: '',
  keywords_exclude: '',
  regions: '',
  categories: '',
  purchaser_keywords: '',
  budget_min: '',
  budget_max: '',
  notice_types: 'tender',
  enabled: true,
});
const form = reactive<any>(blank());
const companyLabel = computed(() => {
  const cid = isNew.value ? form.company_id : (row.value ? row.value.company_id : form.company_id);
  const c = auth.companies.find((x: any) => Number(x.id) === Number(cid));
  if (c) return c.short_name || c.name;
  return (row.value && row.value.company_name) || '';
});
const pageTitle = computed(() => (isNew.value ? '新增订阅' : '编辑订阅') + (companyLabel.value ? ' · ' + companyLabel.value : ''));
const safeFrom = computed(() => {
  const from = route.query.from;
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') ? from : '';
});
const noticeOptions: [string, string][] = [
  ['tender', '只看招标/采购公告'],
  ['tender,change', '招标 + 更正'],
  ['tender,intention', '招标 + 采购意向'],
  ['tender,change,award,fail,intention', '全部类型'],
];

function fill(s: any) {
  form.company_id = Number(s.company_id) || defaultCompanyId();
  form.name = s.name || '';
  form.keywords_include = s.keywords_include || '';
  form.keywords_exclude = s.keywords_exclude || '';
  form.regions = s.regions || '';
  form.categories = s.categories || '';
  form.purchaser_keywords = s.purchaser_keywords || '';
  form.budget_min = s.budget_min === null || s.budget_min === undefined ? '' : String(s.budget_min);
  form.budget_max = s.budget_max === null || s.budget_max === undefined ? '' : String(s.budget_max);
  form.notice_types = s.notice_types || 'tender';
  form.enabled = s.enabled === undefined || s.enabled === null ? true : Boolean(Number(s.enabled));
}

async function load() {
  if (!auth.companies.length) await auth.loadCompanies();
  if (isNew.value) {
    Object.assign(form, blank());
    return;
  }
  loading.value = true;
  notFound.value = false;
  try {
    const list = await get<any[]>('/api/subscriptions');
    const s = (list || []).find((x: any) => Number(x.id) === id.value);
    if (!s) { notFound.value = true; return; }
    row.value = s;
    fill(s);
  } catch {
    notFound.value = true;
  } finally {
    loading.value = false;
  }
}
onMounted(load);

function back() {
  if (safeFrom.value) { router.push(safeFrom.value); return; }
  const cid = isNew.value ? form.company_id : (row.value ? row.value.company_id : form.company_id);
  router.push({ path: '/subscriptions', query: cid ? { company_id: cid } : {} });
}

async function save() {
  if (!canWrite.value) return;
  if (isNew.value && !form.company_id) { ElMessage.warning('请选择主体'); return; }
  const payload: Record<string, any> = {
    name: String(form.name ?? '').trim(),
    keywords_include: String(form.keywords_include ?? '').trim(),
    keywords_exclude: String(form.keywords_exclude ?? '').trim(),
    regions: String(form.regions ?? '').trim(),
    categories: String(form.categories ?? '').trim(),
    purchaser_keywords: String(form.purchaser_keywords ?? '').trim(),
    budget_min: String(form.budget_min ?? '').trim(),
    budget_max: String(form.budget_max ?? '').trim(),
    notice_types: form.notice_types || 'tender',
    enabled: form.enabled ? 1 : 0,
  };
  if (isNew.value) payload.company_id = Number(form.company_id);
  saving.value = true;
  try {
    if (isNew.value) {
      await post<any>('/api/subscriptions', payload);
    } else {
      await put('/api/subscriptions/' + id.value, payload);
    }
    ElMessage.success('已保存。点「用最近 7 天公告重新匹配」可以立即看到效果');
    back();
  } catch {} finally {
    saving.value = false;
  }
}
async function remove() {
  if (!canWrite.value || !row.value) return;
  try {
    await ElMessageBox.confirm('删除订阅「' + (row.value.name || form.name || '') + '」？', '删除订阅', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/subscriptions/' + id.value);
    ElMessage.success('已删除');
    back();
  } catch {}
}
</script>

<template>
  <PageHeader :title="pageTitle" sub="订阅按关键词、地区、采购人、预算和公告类型筛选标讯；留空的条件下不限制。">
    <el-button @click="back">取消</el-button>
    <el-button v-if="canWrite && !notFound" type="primary" :loading="saving" @click="save">保存</el-button>
    <el-button v-if="canWrite && !isNew && row" type="danger" plain @click="remove">删除</el-button>
  </PageHeader>

  <div v-if="loading" class="page-card" v-loading="true" style="min-height:180px"></div>
  <div v-else-if="notFound" class="page-card">
    <div class="empty-box">
      <b>订阅不存在</b>
      <div>可能已被删除或链接有误</div>
      <el-button class="mt" @click="router.push('/subscriptions')">返回订阅规则</el-button>
    </div>
  </div>
  <div v-else class="page-card">
    <el-alert v-if="!canWrite" type="warning" :closable="false" show-icon title="当前账号没有新增或修改订阅的权限" style="margin-bottom:16px" />
    <el-alert v-if="isNew && !auth.companies.length" type="warning" :closable="false" show-icon title="还没有企业主体，请先添加主体后再新增订阅" style="margin-bottom:16px" />
    <el-form :model="form" label-width="300px" label-position="right">
      <el-form-item label="主体" required>
        <el-select v-model="form.company_id" :disabled="!isNew || !canWrite" placeholder="选择主体" style="width:320px">
          <el-option v-for="c in auth.companies" :key="c.id" :value="c.id" :label="c.name" />
        </el-select>
        <span v-if="!isNew" class="hint" style="margin-left:8px">编辑时不能更换所属主体</span>
      </el-form-item>
      <el-form-item label="订阅名称">
        <el-input v-model="form.name" placeholder="如：消防工程、医疗设备维保" />
      </el-form-item>
      <el-form-item label="包含关键词（任一命中即可，逗号分隔）">
        <el-input v-model="form.keywords_include" />
        <div class="hint">建议写具体的业务词：如「消防, 消防设施, 火灾报警, 喷淋」</div>
      </el-form-item>
      <el-form-item label="排除关键词（标题含有就不推）">
        <el-input v-model="form.keywords_exclude" />
        <div class="hint">如「食堂, 物业, 车辆」</div>
      </el-form-item>
      <el-form-item label="地区（省/市名，逗号分隔，留空不限）">
        <el-input v-model="form.regions" />
      </el-form-item>
      <el-form-item label="品目关键词（如：货物, 工程）">
        <el-input v-model="form.categories" />
      </el-form-item>
      <el-form-item label="采购人关键词（如：医院, 学校）">
        <el-input v-model="form.purchaser_keywords" />
      </el-form-item>
      <el-form-item label="预算下限（万元）">
        <el-input v-model="form.budget_min" type="number" style="width:220px" />
      </el-form-item>
      <el-form-item label="预算上限（万元）">
        <el-input v-model="form.budget_max" type="number" style="width:220px" />
      </el-form-item>
      <el-form-item label="公告类型">
        <el-select v-model="form.notice_types" style="width:320px">
          <el-option v-for="o in noticeOptions" :key="o[0]" :value="o[0]" :label="o[1]" />
        </el-select>
      </el-form-item>
      <el-form-item label="启用">
        <el-checkbox v-model="form.enabled">启用</el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button @click="back">取消</el-button>
        <el-button v-if="canWrite" type="primary" :loading="saving" @click="save">保存</el-button>
      </el-form-item>
    </el-form>
  </div>
</template>
