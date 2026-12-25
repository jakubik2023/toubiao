<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { del } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const router = useRouter();
const loading = ref(false);
const keyword = ref('');
const rows = ref<any[]>([]);
const canAdd = computed(() => auth.can('manager', 'sales'));
const canEdit = computed(() => auth.can('manager', 'sales', 'writer'));
const canDelete = computed(() => auth.can('admin'));
const filtered = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  if (!q) return rows.value;
  return rows.value.filter(c => [c.name, c.short_name, c.credit_code, c.legal_person, c.contact_person, c.contact_phone]
    .some(v => String(v || '').toLowerCase().includes(q)));
});

async function load() {
  loading.value = true;
  try {
    const list = await auth.loadCompanies();
    rows.value = list || [];
  } catch {
    rows.value = [];
  } finally {
    loading.value = false;
  }
}
onMounted(load);

function goDetail(c: any) { router.push('/companies/' + c.id); }
function goEdit(c: any) { router.push('/companies/' + c.id + '/edit'); }
function goNew() { router.push('/companies/new'); }
function openLibrary(c: any) { auth.setCompany(c.id); router.push('/library'); }
function setCurrent(c: any) {
  auth.setCompany(c.id);
  ElMessage.success('已将「' + (c.short_name || c.name) + '」设为当前主体');
}
async function remove(c: any) {
  try {
    await ElMessageBox.confirm('删除主体「' + c.name + '」及其资料库、订阅？有投标项目的主体不能删除。', '删除主体', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/companies/' + c.id);
    ElMessage.success('已删除');
    await load();
  } catch {}
}
</script>

<template>
  <PageHeader title="企业主体" sub="一个主体就是一家可以独立投标的公司。集团可以添加多家子公司，资料互相隔离。订阅决定系统每天给这个主体推荐哪些标讯。">
    <el-button v-if="canAdd" type="primary" @click="goNew">添加主体</el-button>
  </PageHeader>
  <div class="page-card">
    <div class="toolbar">
      <el-input v-model="keyword" clearable placeholder="搜索名称、简称、信用代码、法定代表人" style="width:280px" />
      <span class="spacer" />
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>
    <el-table v-loading="loading" :data="filtered" row-key="id" style="width:100%">
      <el-table-column label="主体" min-width="240">
        <template #default="{ row }">
          <router-link :to="'/companies/' + row.id" style="font-weight:500">{{ row.short_name || row.name }}</router-link>
          <el-tag v-if="auth.cid === row.id" size="small" style="margin-left:6px">当前主体</el-tag>
          <div v-if="row.short_name && row.short_name !== row.name" class="small muted">{{ row.name }}</div>
        </template>
      </el-table-column>
      <el-table-column label="法定代表人" min-width="110">
        <template #default="{ row }">{{ row.legal_person || '—' }}</template>
      </el-table-column>
      <el-table-column label="统一社会信用代码" min-width="180">
        <template #default="{ row }">{{ row.credit_code || '—' }}</template>
      </el-table-column>
      <el-table-column label="注册资本" min-width="120">
        <template #default="{ row }">{{ row.reg_capital || '—' }}</template>
      </el-table-column>
      <el-table-column label="地址" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">{{ row.address || '—' }}</template>
      </el-table-column>
      <el-table-column label="联系人" min-width="150">
        <template #default="{ row }">{{ [row.contact_person, row.contact_phone].filter(Boolean).join(' ') || '—' }}</template>
      </el-table-column>
      <el-table-column label="中小企业" width="90">
        <template #default="{ row }">{{ row.is_sme ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="资料库" width="90">
        <template #default="{ row }">
          <el-button link type="primary" @click="openLibrary(row)">{{ row.library_count || 0 }} 条</el-button>
        </template>
      </el-table-column>
      <el-table-column label="订阅" width="80">
        <template #default="{ row }">
          <router-link :to="{ path: '/subscriptions', query: { company_id: row.id } }">{{ row.subscription_count || 0 }}</router-link>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="goDetail(row)">详情</el-button>
          <el-button v-if="canEdit" link type="primary" @click="goEdit(row)">编辑</el-button>
          <el-button link type="primary" @click="openLibrary(row)">资料库</el-button>
          <el-button v-if="auth.cid !== row.id" link @click="setCurrent(row)">设为当前</el-button>
          <el-button v-if="canDelete" link type="danger" @click="remove(row)">删除</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <div class="empty-box">
          <b>还没有投标主体</b>
          <div>先添加你们公司的基本信息，投标函、授权书等格式文件会自动用这些信息填写</div>
        </div>
      </template>
    </el-table>
  </div>
</template>
