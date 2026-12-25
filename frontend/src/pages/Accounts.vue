<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import { get } from '@/api/http';
import { daysLeft } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const rows = ref<any[]>([]);
const companyId = ref(Number(route.query.company_id) || 0);
const canWrite = computed(() => auth.can('manager', 'sales'));
const filtered = computed(() => companyId.value ? rows.value.filter(a => Number(a.company_id) === companyId.value) : rows.value);

function platformUrl(u: any) {
  const s = String(u || '').trim();
  return /^https?:\/\//i.test(s) ? s : '';
}
function caTagType(expire: any): 'danger' | 'warning' | 'info' {
  const d = daysLeft(expire);
  if (d === null) return 'info';
  if (d < 0) return 'danger';
  if (d <= 30) return 'warning';
  return 'info';
}

async function load() {
  loading.value = true;
  try {
    if (!auth.companies.length) await auth.loadCompanies();
    const list = await get<any[]>('/api/platform_accounts');
    rows.value = list || [];
  } catch {
    rows.value = [];
  } finally {
    loading.value = false;
  }
}
onMounted(load);
watch(() => route.query.company_id, v => { companyId.value = Number(v) || 0; });

function goNew() {
  router.push({ path: '/accounts/new', query: companyId.value ? { company_id: companyId.value } : {} });
}
function goEdit(row: any) {
  if (!canWrite.value) return;
  router.push({ path: '/accounts/' + row.id + '/edit', query: companyId.value ? { company_id: companyId.value } : {} });
}
</script>

<template>
  <PageHeader title="平台账号与 CA" sub="记录各投标平台的注册情况和 CA 数字证书（U 盾）的持有人、到期日，到期前系统会提醒。系统不保存任何平台密码或 CA 口令。">
    <el-button v-if="canWrite" type="primary" @click="goNew">新增平台账号</el-button>
  </PageHeader>
  <div class="page-card">
    <div class="toolbar">
      <span class="small muted">主体</span>
      <CompanySelect v-model="companyId" allowAll width="220px" />
      <span class="spacer" />
      <span class="small muted">共 {{ filtered.length }} 条记录</span>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>
    <el-table v-loading="loading" :data="filtered" row-key="id" style="width:100%">
      <el-table-column label="主体" min-width="170">
        <template #default="{ row }">{{ row.company_name || auth.companyName(row.company_id) || '—' }}</template>
      </el-table-column>
      <el-table-column label="平台" min-width="170">
        <template #default="{ row }">
          <a v-if="platformUrl(row.url)" :href="platformUrl(row.url)" target="_blank" rel="noopener">{{ row.platform_name }}</a>
          <span v-else>{{ row.platform_name || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="账号名" min-width="140">
        <template #default="{ row }">{{ row.account_name || '—' }}</template>
      </el-table-column>
      <el-table-column label="CA 类型" min-width="150">
        <template #default="{ row }">{{ row.ca_type || '—' }}</template>
      </el-table-column>
      <el-table-column label="CA 持有人" min-width="120">
        <template #default="{ row }">{{ row.ca_holder || '—' }}</template>
      </el-table-column>
      <el-table-column label="CA 到期" width="130">
        <template #default="{ row }">
          <el-tag v-if="row.ca_expire" :type="caTagType(row.ca_expire)">{{ row.ca_expire }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="备注" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.note || '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button v-if="canWrite" link type="primary" @click="goEdit(row)">编辑</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <div class="empty-box">
          <b>还没有平台账号</b>
          <div>建议把常投的交易平台都登记上，避免临近截止才发现没注册或 CA 过期</div>
        </div>
      </template>
    </el-table>
  </div>
</template>
