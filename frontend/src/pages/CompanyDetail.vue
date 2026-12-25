<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, del, qs } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const notFound = ref(false);
const c = ref<any>(null);
const subs = ref<any[]>([]);
const rematching = ref(false);
const canEdit = computed(() => auth.can('manager', 'sales', 'writer'));
const canDelete = computed(() => auth.can('admin'));
const canWriteSub = computed(() => auth.can('manager', 'sales'));

function show(v: any) { return v === null || v === undefined || v === '' ? '—' : v; }
function budgetText(s: any) {
  return (s.budget_min || s.budget_max) ? (s.budget_min || 0) + ' ~ ' + (s.budget_max || '不限') : '不限';
}

async function load() {
  const id = Number(route.params.id) || 0;
  if (!id) { notFound.value = true; c.value = null; return; }
  loading.value = true;
  notFound.value = false;
  try {
    const [detail, subList, all] = await Promise.all([
      get<any>('/api/companies/' + id),
      get<any[]>('/api/subscriptions' + qs({ company_id: id })),
      get<any[]>('/api/companies', { quiet: true }).catch(() => []),
    ]);
    const row = (all || []).find((x: any) => Number(x.id) === id);
    c.value = {
      ...detail,
      library_count: row ? (row.library_count || 0) : 0,
      subscription_count: row ? (row.subscription_count || 0) : (subList || []).length,
    };
    subs.value = subList || [];
  } catch {
    notFound.value = true;
    c.value = null;
    subs.value = [];
  } finally {
    loading.value = false;
  }
}
onMounted(load);
watch(() => route.params.id, () => { load(); });

function setCurrent() {
  if (!c.value) return;
  auth.setCompany(c.value.id);
  ElMessage.success('已将「' + (c.value.short_name || c.value.name) + '」设为当前主体');
}
function openLibrary() {
  if (!c.value) return;
  auth.setCompany(c.value.id);
  router.push('/library');
}
function openProjects() {
  if (!c.value) return;
  auth.setCompany(c.value.id);
  router.push('/projects');
}
function goNewSub() {
  if (!c.value) return;
  router.push({ path: '/subscriptions/new', query: { company_id: c.value.id, from: '/companies/' + c.value.id } });
}
function subEditPath(row: any) {
  return { path: '/subscriptions/' + row.id + '/edit', query: c.value ? { from: '/companies/' + c.value.id } : {} };
}
function previewSub(row: any) {
  if (!c.value) return;
  router.push({ path: '/subscriptions', query: { company_id: c.value.id, preview: row.id } });
}
async function rematch() {
  if (!canWriteSub.value) return;
  rematching.value = true;
  try {
    const r = await post<any>('/api/subscriptions/rematch', { days: 7 });
    ElMessage.success('扫描 ' + r.scanned + ' 条公告，匹配 ' + r.matched + ' 条');
  } catch {} finally {
    rematching.value = false;
  }
}
async function removeCompany() {
  if (!c.value) return;
  try {
    await ElMessageBox.confirm('删除主体「' + c.value.name + '」及其资料库、订阅？有投标项目的主体不能删除。', '删除主体', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/companies/' + c.value.id);
    ElMessage.success('已删除');
    await auth.loadCompanies();
    router.push('/companies');
  } catch {}
}
</script>

<template>
  <PageHeader
    :title="c ? (c.short_name || c.name) : '主体概览'"
    :sub="c ? (c.short_name && c.short_name !== c.name ? c.name : '投标主体') : ''"
  >
    <el-button @click="router.push('/companies')">返回列表</el-button>
    <el-button v-if="c && canEdit" type="primary" @click="router.push('/companies/' + c.id + '/edit')">编辑信息</el-button>
    <el-button v-if="c && canDelete" type="danger" plain @click="removeCompany">删除主体</el-button>
  </PageHeader>

  <div v-if="loading" class="page-card" v-loading="true" style="min-height:180px"></div>
  <div v-else-if="notFound || !c" class="page-card">
    <div class="empty-box">
      <b>主体不存在</b>
      <div>可能已被删除或链接有误</div>
      <el-button class="mt" @click="router.push('/companies')">返回企业主体</el-button>
    </div>
  </div>
  <template v-else>
    <div class="page-card">
      <div class="section-title" style="margin-top:0">
        <h3>基本信息</h3>
        <div class="flex">
          <el-tag v-if="auth.cid === c.id" type="primary">当前主体</el-tag>
          <el-button v-if="auth.cid !== c.id" size="small" @click="setCurrent">设为当前主体</el-button>
        </div>
      </div>
      <el-descriptions :column="2" border>
        <el-descriptions-item label="主体全称">{{ show(c.name) }}</el-descriptions-item>
        <el-descriptions-item label="简称">{{ show(c.short_name) }}</el-descriptions-item>
        <el-descriptions-item label="统一社会信用代码">{{ show(c.credit_code) }}</el-descriptions-item>
        <el-descriptions-item label="法定代表人">{{ show(c.legal_person) }}</el-descriptions-item>
        <el-descriptions-item label="法定代表人职务">{{ show(c.legal_person_title) }}</el-descriptions-item>
        <el-descriptions-item label="注册资本">{{ show(c.reg_capital) }}</el-descriptions-item>
        <el-descriptions-item label="成立日期">{{ show(c.founded_date) }}</el-descriptions-item>
        <el-descriptions-item label="中小企业">{{ c.is_sme ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="注册地址" :span="2">{{ show(c.address) }}</el-descriptions-item>
        <el-descriptions-item label="邮编">{{ show(c.postcode) }}</el-descriptions-item>
        <el-descriptions-item label="联系电话">{{ show(c.phone) }}</el-descriptions-item>
        <el-descriptions-item label="电子邮箱">{{ show(c.email) }}</el-descriptions-item>
        <el-descriptions-item label="传真">{{ show(c.fax) }}</el-descriptions-item>
        <el-descriptions-item label="投标授权代表/联系人">{{ show(c.contact_person) }}</el-descriptions-item>
        <el-descriptions-item label="联系人电话">{{ show(c.contact_phone) }}</el-descriptions-item>
        <el-descriptions-item label="开户银行">{{ show(c.bank_name) }}</el-descriptions-item>
        <el-descriptions-item label="银行账号">{{ show(c.bank_account_note) }}</el-descriptions-item>
        <el-descriptions-item label="从业人员（人）">{{ show(c.staff_count) }}</el-descriptions-item>
        <el-descriptions-item label="上年营业收入（万元）">{{ show(c.annual_revenue_wan) }}</el-descriptions-item>
        <el-descriptions-item label="主营行业" :span="2">{{ show(c.industries) }}</el-descriptions-item>
        <el-descriptions-item label="经营范围" :span="2">{{ show(c.business_scope) }}</el-descriptions-item>
        <el-descriptions-item label="公司简介" :span="2">{{ show(c.intro) }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ show(c.created_at) }}</el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ show(c.updated_at) }}</el-descriptions-item>
      </el-descriptions>
    </div>

    <div class="page-card mt-16">
      <div class="section-title" style="margin-top:0"><h3>关联入口</h3></div>
      <div class="toolbar" style="margin-bottom:0">
        <el-button @click="openLibrary">企业资料库（{{ c.library_count || 0 }} 条）</el-button>
        <el-button @click="router.push({ path: '/subscriptions', query: { company_id: c.id } })">订阅规则（{{ c.subscription_count || subs.length }}）</el-button>
        <el-button @click="openProjects">投标项目</el-button>
        <el-button @click="router.push({ path: '/accounts', query: { company_id: c.id } })">平台账号与 CA</el-button>
      </div>
    </div>

    <div class="page-card mt-16">
      <div class="section-title" style="margin-top:0">
        <h3>订阅（{{ subs.length }}）</h3>
        <div class="flex">
          <el-button
            v-if="canWriteSub"
            size="small"
            :loading="rematching"
            title="订阅改动后，对最近 7 天已采集的公告重新匹配"
            @click="rematch"
          >用最近 7 天公告重新匹配</el-button>
          <el-button v-if="canWriteSub" size="small" type="primary" @click="goNewSub">新增订阅</el-button>
        </div>
      </div>
      <el-table :data="subs" style="width:100%">
        <el-table-column label="名称" min-width="170">
          <template #default="{ row }">
            <router-link v-if="canWriteSub" :to="subEditPath(row)">{{ row.name }}</router-link>
            <span v-else>{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column label="包含关键词" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">{{ row.keywords_include || '—' }}</template>
        </el-table-column>
        <el-table-column label="排除" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.keywords_exclude || '—' }}</template>
        </el-table-column>
        <el-table-column label="地区" min-width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.regions || '—' }}</template>
        </el-table-column>
        <el-table-column label="预算（万元）" min-width="120">
          <template #default="{ row }">{{ budgetText(row) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="previewSub(row)">预览效果</el-button>
            <el-button v-if="canWriteSub" link type="primary" @click="router.push(subEditPath(row))">编辑</el-button>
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
</template>
