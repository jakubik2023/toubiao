<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, put, del } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const saving = ref(false);
const notFound = ref(false);
const formRef = ref<FormInstance>();
const originalName = ref('');
const original = ref<any>({});

const id = computed(() => Number(route.params.id) || 0);
const isNew = computed(() => !id.value);
const canSave = computed(() => isNew.value ? auth.can('manager', 'sales') : auth.can('manager', 'sales', 'writer'));
const canDelete = computed(() => !isNew.value && auth.can('admin'));

const blank = () => ({
  name: '',
  short_name: '',
  credit_code: '',
  legal_person: '',
  legal_person_title: '法定代表人',
  reg_capital: '',
  founded_date: '',
  address: '',
  postcode: '',
  phone: '',
  email: '',
  fax: '',
  contact_person: '',
  contact_phone: '',
  bank_name: '',
  bank_account_note: '',
  staff_count: '',
  annual_revenue_wan: '',
  industries: '',
  business_scope: '',
  intro: '',
  is_sme: true,
});
const form = reactive<any>(blank());
const rules: FormRules = {
  name: [{ required: true, message: '请填写主体全称（与营业执照一致）', trigger: 'blur' }],
};

function fill(c: any) {
  const b: any = blank();
  for (const k of Object.keys(b)) {
    if (k === 'is_sme') continue;
    const v = c[k];
    b[k] = v === null || v === undefined ? (k === 'legal_person_title' ? '法定代表人' : '') : String(v);
  }
  b.is_sme = c.is_sme === undefined || c.is_sme === null ? true : Boolean(Number(c.is_sme));
  b.legal_person_title = c.legal_person_title || '法定代表人';
  Object.assign(form, b);
  originalName.value = c.name || '';
  original.value = c;
}

async function load() {
  if (isNew.value) { Object.assign(form, blank()); return; }
  loading.value = true;
  notFound.value = false;
  try {
    const c = await get<any>('/api/companies/' + id.value);
    if (!c) { notFound.value = true; return; }
    fill(c);
  } catch {
    notFound.value = true;
  } finally {
    loading.value = false;
  }
}
onMounted(load);

async function save() {
  if (!canSave.value) return;
  if (!formRef.value) return;
  const valid = await formRef.value.validate().catch(() => false);
  if (!valid) return;
  const payload: Record<string, any> = {};
  for (const k of Object.keys(blank())) {
    if (k === 'is_sme') payload[k] = form.is_sme ? 1 : 0;
    else payload[k] = String(form[k] ?? '').trim();
  }
  saving.value = true;
  try {
    if (isNew.value) {
      const saved = await post<any>('/api/companies', payload);
      ElMessage.success('已保存');
      await auth.loadCompanies();
      const newId = saved && saved.id ? saved.id : id.value;
      if (newId) router.push('/companies/' + newId); else router.push('/companies');
    } else {
      await put('/api/companies/' + id.value, payload);
      ElMessage.success('已保存');
      await auth.loadCompanies();
      router.push('/companies/' + id.value);
    }
  } catch {} finally {
    saving.value = false;
  }
}
async function remove() {
  if (!canDelete.value) return;
  try {
    await ElMessageBox.confirm('删除主体「' + (original.value.name || form.name) + '」及其资料库、订阅？有投标项目的主体不能删除。', '删除主体', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await del('/api/companies/' + id.value);
    ElMessage.success('已删除');
    await auth.loadCompanies();
    router.push('/companies');
  } catch {}
}
function cancel() {
  if (!isNew.value) router.push('/companies/' + id.value);
  else router.push('/companies');
}
</script>

<template>
  <PageHeader
    :title="isNew ? '添加主体' : '编辑主体'"
    :sub="isNew ? '填写公司基本信息，投标函、授权书等格式文件会自动用这些信息填写' : (originalName || '修改主体基本信息')"
  >
    <el-button @click="cancel">取消</el-button>
    <el-button v-if="canSave" type="primary" :loading="saving" @click="save">保存</el-button>
    <el-button v-if="canDelete" type="danger" plain @click="remove">删除主体</el-button>
  </PageHeader>

  <div v-if="loading" class="page-card" v-loading="true" style="min-height:180px"></div>
  <div v-else-if="notFound" class="page-card">
    <div class="empty-box">
      <b>主体不存在</b>
      <div>可能已被删除或链接有误</div>
      <el-button class="mt" @click="router.push('/companies')">返回企业主体</el-button>
    </div>
  </div>
  <div v-else class="page-card">
    <el-alert v-if="!canSave" type="warning" :closable="false" show-icon title="当前账号没有保存该主体的权限" style="margin-bottom:16px" />
    <el-form ref="formRef" :model="form" :rules="rules" label-width="210px" label-position="right">
      <el-form-item label="主体全称（与营业执照一致）" prop="name">
        <el-input v-model="form.name" />
      </el-form-item>
      <el-form-item label="简称">
        <el-input v-model="form.short_name" />
      </el-form-item>
      <el-form-item label="统一社会信用代码">
        <el-input v-model="form.credit_code" />
      </el-form-item>
      <el-form-item label="法定代表人">
        <el-input v-model="form.legal_person" />
      </el-form-item>
      <el-form-item label="法定代表人职务">
        <el-input v-model="form.legal_person_title" />
      </el-form-item>
      <el-form-item label="注册资本（如：2000万元）">
        <el-input v-model="form.reg_capital" />
      </el-form-item>
      <el-form-item label="成立日期">
        <el-date-picker v-model="form.founded_date" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width:200px" />
      </el-form-item>
      <el-form-item label="注册地址">
        <el-input v-model="form.address" />
      </el-form-item>
      <el-form-item label="邮编">
        <el-input v-model="form.postcode" />
      </el-form-item>
      <el-form-item label="联系电话">
        <el-input v-model="form.phone" />
      </el-form-item>
      <el-form-item label="电子邮箱">
        <el-input v-model="form.email" />
      </el-form-item>
      <el-form-item label="传真">
        <el-input v-model="form.fax" />
      </el-form-item>
      <el-form-item label="投标授权代表/联系人">
        <el-input v-model="form.contact_person" />
      </el-form-item>
      <el-form-item label="联系人电话">
        <el-input v-model="form.contact_phone" />
      </el-form-item>
      <el-form-item label="开户银行">
        <el-input v-model="form.bank_name" />
      </el-form-item>
      <el-form-item label="银行账号（仅用于填写投标函，可留空）">
        <el-input v-model="form.bank_account_note" />
      </el-form-item>
      <el-form-item label="从业人员（人）">
        <el-input v-model="form.staff_count" type="number" style="width:180px" />
      </el-form-item>
      <el-form-item label="上年营业收入（万元）">
        <el-input v-model="form.annual_revenue_wan" type="number" style="width:180px" />
      </el-form-item>
      <el-form-item label="主营行业（逗号分隔）">
        <el-input v-model="form.industries" />
      </el-form-item>
      <el-form-item label="经营范围">
        <el-input v-model="form.business_scope" type="textarea" :rows="3" />
      </el-form-item>
      <el-form-item label="公司简介">
        <el-input v-model="form.intro" type="textarea" :rows="3" />
      </el-form-item>
      <el-form-item label="属于中小企业">
        <el-checkbox v-model="form.is_sme">属于中小企业（影响「专门面向中小企业」项目的判断）</el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button @click="cancel">取消</el-button>
        <el-button v-if="canSave" type="primary" :loading="saving" @click="save">保存</el-button>
      </el-form-item>
    </el-form>
  </div>
</template>
