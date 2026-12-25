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
  platform_name: '',
  url: '',
  account_name: '',
  ca_type: '',
  ca_holder: '',
  ca_expire: '',
  note: '',
});
const form = reactive<any>(blank());

function fill(a: any) {
  form.company_id = Number(a.company_id) || defaultCompanyId();
  form.platform_name = a.platform_name || '';
  form.url = a.url || '';
  form.account_name = a.account_name || '';
  form.ca_type = a.ca_type || '';
  form.ca_holder = a.ca_holder || '';
  form.ca_expire = a.ca_expire || '';
  form.note = a.note || '';
}

async function load() {
  if (!auth.companies.length) await auth.loadCompanies();
  if (isNew.value) { Object.assign(form, blank()); return; }
  loading.value = true;
  notFound.value = false;
  try {
    const list = await get<any[]>('/api/platform_accounts');
    const a = (list || []).find((x: any) => Number(x.id) === id.value);
    if (!a) { notFound.value = true; return; }
    row.value = a;
    fill(a);
  } catch {
    notFound.value = true;
  } finally {
    loading.value = false;
  }
}
onMounted(load);

function back() {
  const cid = isNew.value ? form.company_id : (row.value ? row.value.company_id : form.company_id);
  router.push({ path: '/accounts', query: cid ? { company_id: cid } : {} });
}

async function save() {
  if (!canWrite.value) return;
  if (isNew.value && !form.company_id) { ElMessage.warning('请选择主体'); return; }
  if (!String(form.platform_name ?? '').trim()) { ElMessage.warning('请填写平台名称'); return; }
  const payload: Record<string, any> = {
    platform_name: String(form.platform_name ?? '').trim(),
    url: String(form.url ?? '').trim(),
    account_name: String(form.account_name ?? '').trim(),
    ca_type: String(form.ca_type ?? '').trim(),
    ca_holder: String(form.ca_holder ?? '').trim(),
    ca_expire: form.ca_expire || '',
    note: String(form.note ?? '').trim(),
  };
  if (isNew.value) payload.company_id = Number(form.company_id);
  saving.value = true;
  try {
    if (isNew.value) {
      await post<any>('/api/platform_accounts', payload);
    } else {
      await put('/api/platform_accounts/' + id.value, payload);
    }
    back();
  } catch {} finally {
    saving.value = false;
  }
}
async function remove() {
  if (!canWrite.value || !row.value) return;
  try {
    await ElMessageBox.confirm('删除平台账号「' + (row.value.platform_name || form.platform_name || '') + '」？', '删除平台账号', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/platform_accounts/' + id.value);
    ElMessage.success('已删除');
    back();
  } catch {}
}
</script>

<template>
  <PageHeader :title="isNew ? '新增平台账号' : '编辑平台账号'" sub="系统不保存任何平台密码或 CA 口令，请只登记平台名称、账号名和 CA 台账信息。">
    <el-button @click="back">取消</el-button>
    <el-button v-if="canWrite && !notFound" type="primary" :loading="saving" @click="save">保存</el-button>
    <el-button v-if="canWrite && !isNew && row" type="danger" plain @click="remove">删除</el-button>
  </PageHeader>

  <div v-if="loading" class="page-card" v-loading="true" style="min-height:180px"></div>
  <div v-else-if="notFound" class="page-card">
    <div class="empty-box">
      <b>平台账号不存在</b>
      <div>可能已被删除或链接有误</div>
      <el-button class="mt" @click="router.push('/accounts')">返回平台账号与 CA</el-button>
    </div>
  </div>
  <div v-else class="page-card">
    <el-alert v-if="!canWrite" type="warning" :closable="false" show-icon title="当前账号没有新增或修改平台账号的权限" style="margin-bottom:16px" />
    <el-alert v-if="isNew && !auth.companies.length" type="warning" :closable="false" show-icon title="还没有企业主体，请先添加主体后再新增平台账号" style="margin-bottom:16px" />
    <el-form :model="form" label-width="230px" label-position="right">
      <el-form-item label="主体" required>
        <el-select v-model="form.company_id" :disabled="!isNew || !canWrite" placeholder="选择主体" style="width:340px">
          <el-option v-for="c in auth.companies" :key="c.id" :value="c.id" :label="c.name" />
        </el-select>
        <span v-if="!isNew" class="hint" style="margin-left:8px">编辑时不能更换所属主体</span>
      </el-form-item>
      <el-form-item label="平台名称" required>
        <el-input v-model="form.platform_name" />
      </el-form-item>
      <el-form-item label="平台网址">
        <el-input v-model="form.url" placeholder="https://..." />
      </el-form-item>
      <el-form-item label="账号名（不填密码）">
        <el-input v-model="form.account_name" autocomplete="off" />
      </el-form-item>
      <el-form-item label="CA 类型（如：某 CA 中心 U 盾）">
        <el-input v-model="form.ca_type" />
      </el-form-item>
      <el-form-item label="CA 持有人/保管人">
        <el-input v-model="form.ca_holder" />
      </el-form-item>
      <el-form-item label="CA 到期日">
        <el-date-picker v-model="form.ca_expire" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width:220px" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="form.note" />
      </el-form-item>
      <el-form-item>
        <el-button @click="back">取消</el-button>
        <el-button v-if="canWrite" type="primary" :loading="saving" @click="save">保存</el-button>
      </el-form-item>
    </el-form>
    <div class="hint mt">提醒：不要把平台登录密码或 CA 口令记在这里；系统不保存任何密码或口令，也请不要通过备注变相填写。</div>
  </div>
</template>
