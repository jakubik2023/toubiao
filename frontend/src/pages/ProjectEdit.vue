<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { get, post, put } from '@/api/http';
import { short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import PageHeader from '@/components/PageHeader.vue';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const isEdit = computed(() => !!route.params.id);
const pid = computed(() => Number(route.params.id || 0));
const loading = ref(false);
const saving = ref(false);
const notice = ref<any>(null);
const sameProjects = ref<any[]>([]);
const noticeId = ref<number | null>(null);
const originalStatus = ref('');
const canEditBond = computed(() => auth.can('manager', 'finance', 'sales'));

const STATUSES: [string, string][] = [
  ['evaluating', '待评估'],
  ['preparing', '准备中'],
  ['reviewing', '审核中'],
  ['ready', '待投递'],
  ['submitted', '已投递'],
  ['opened', '已开标'],
  ['won', '已中标'],
  ['lost', '未中标'],
  ['abandoned', '已放弃'],
];
const BOND_STATUSES: [string, string][] = [
  ['none', '无需/未缴'],
  ['paid', '已缴纳'],
  ['refunded', '已退还'],
  ['forfeited', '被没收'],
];

const form = reactive<any>({
  company_id: 0,
  name: '',
  project_no: '',
  purchaser: '',
  agency: '',
  region: '',
  budget: '',
  signup_deadline: '',
  clarify_deadline: '',
  deadline: '',
  open_time: '',
  bond_amount: '',
  bond_deadline: '',
  bond_status: 'none',
  bond_paid_at: '',
  bond_refunded_at: '',
  note: '',
  status: 'preparing',
});

const noticeWarning = computed(() => {
  if (!sameProjects.value.length) return '';
  if (isEdit.value) {
    const names = sameProjects.value.map((x: any) => x.company_name).filter(Boolean).join('、');
    return names ? '本系统中「' + names + '」也在投这个项目。' : '本系统中还有其他主体在投这个项目。';
  }
  return '本系统里已经有主体在投这个项目。';
});

function noticeTitle(n: any) {
  const raw = String((n && (n.project_name || n.title)) || '');
  const cleaned = raw.replace(/(的)?(公开招标|竞争性磋商|竞争性谈判|询价|单一来源|招标|采购)?公告.*$/, '');
  return cleaned || raw;
}

async function loadNotice(nid: number) {
  const n = await get<any>('/api/notices/' + nid);
  notice.value = n;
  noticeId.value = n.id;
  sameProjects.value = n.projects || [];
  if (!form.name) form.name = n.project_name || noticeTitle(n);
  if (!form.project_no) form.project_no = n.project_no || '';
  if (!form.purchaser) form.purchaser = n.purchaser || '';
  if (!form.agency) form.agency = n.agency || '';
  if (!form.region) form.region = n.region || '';
  if (!form.budget && n.budget != null) form.budget = String(n.budget);
  if (!form.deadline) form.deadline = n.deadline || '';
  if (!form.open_time) form.open_time = n.open_time || '';
  if (!form.signup_deadline) form.signup_deadline = n.doc_get_end || '';
}

async function load() {
  loading.value = true;
  try {
    if (!auth.companies.length) await auth.loadCompanies();
    if (isEdit.value) {
      const p = await get<any>('/api/projects/' + pid.value);
      Object.keys(form).forEach((k) => {
        if (p[k] === undefined || p[k] === null) return;
        if (k === 'budget' || k === 'bond_amount') form[k] = String(p[k]);
        else if (k !== 'company_id' && k !== 'status') form[k] = p[k];
      });
      form.company_id = p.company_id || 0;
      form.status = p.status || 'preparing';
      form.bond_status = p.bond_status || 'none';
      originalStatus.value = p.status || '';
      if (p.notice) {
        notice.value = p.notice;
        noticeId.value = p.notice.id;
      }
      sameProjects.value = p.same_notice_projects || [];
    } else {
      const cid = Number(route.query.company_id || 0);
      const hasCid = auth.companies.some((c: any) => c.id === cid);
      const hasAuthCid = auth.companies.some((c: any) => c.id === auth.cid);
      form.company_id = hasCid ? cid : (hasAuthCid ? auth.cid : (auth.companies[0]?.id || 0));
      const nid = Number(route.query.notice_id || route.query.notice || 0);
      if (nid) await loadNotice(nid);
    }
  } finally {
    loading.value = false;
  }
}

async function save() {
  if (!String(form.name || '').trim()) {
    ElMessage.warning('请填写项目名称');
    return;
  }
  if (!isEdit.value && !form.company_id) {
    ElMessage.warning('请选择投标主体');
    return;
  }
  saving.value = true;
  try {
    const payload: any = {
      name: form.name,
      project_no: form.project_no,
      purchaser: form.purchaser,
      agency: form.agency,
      region: form.region,
      budget: form.budget === '' ? null : form.budget,
      signup_deadline: form.signup_deadline,
      clarify_deadline: form.clarify_deadline,
      deadline: form.deadline,
      open_time: form.open_time,
      note: form.note,
    };
    payload.bond_amount = form.bond_amount === '' ? null : form.bond_amount;
    payload.bond_deadline = form.bond_deadline;
    if (canEditBond.value) {
      payload.bond_status = form.bond_status;
      payload.bond_paid_at = form.bond_paid_at;
      payload.bond_refunded_at = form.bond_refunded_at;
    }
    if (isEdit.value) {
      await put<any>('/api/projects/' + pid.value, payload);
      if (form.status && form.status !== originalStatus.value) {
        await post('/api/projects/' + pid.value + '/status', { status: form.status });
      }
      ElMessage.success('已保存');
      router.push('/projects/' + pid.value);
    } else {
      const body: any = { ...payload, company_id: form.company_id, status: form.status || 'preparing' };
      if (noticeId.value) body.notice_id = noticeId.value;
      const p = await post<any>('/api/projects', body);
      ElMessage.success('项目已创建');
      router.push('/projects/' + p.id);
    }
  } finally {
    saving.value = false;
  }
}

function cancel() {
  if (isEdit.value) router.push('/projects/' + pid.value);
  else router.push('/projects');
}

onMounted(() => { load(); });
</script>

<template>
  <div>
    <PageHeader :title="isEdit ? '编辑项目' : '新建投标项目'" :sub="isEdit ? '修改项目基本信息、时间节点和保证金登记' : '关联来源标讯可自动带入项目名称、编号、采购人和时间节点'">
      <el-button @click="cancel">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </PageHeader>

    <div v-loading="loading">
      <div v-if="!isEdit && !auth.companies.length" class="page-card">
        <div class="empty-box">
          <b>还没有投标主体</b>
          <div>请先在「公司主体」里添加投标主体，再新建项目</div>
          <el-button type="primary" class="mt" @click="router.push('/companies')">去添加主体</el-button>
        </div>
      </div>

      <template v-else>
        <div v-if="notice" class="page-card mb-16">
          <div class="flex" style="gap: 8px; flex-wrap: wrap; align-items: center">
            <span class="small muted">来源公告：</span>
            <router-link :to="'/notices/' + notice.id">{{ short(notice.title || notice.project_name || '', 80) }}</router-link>
            <a v-if="notice.url" :href="notice.url" target="_blank" rel="noopener" class="small">原文链接</a>
          </div>
          <div v-if="noticeWarning" class="warn-box mt">
            串标风险：{{ noticeWarning }}存在控股、管理关系或负责人为同一人的单位不得参加同一标段投标，请负责人确认。
          </div>
        </div>

        <div class="page-card">
          <el-form label-position="top">
            <h3 class="mb">基本信息</h3>
            <div class="form-grid">
              <el-form-item label="投标主体" required>
                <el-select v-model="form.company_id" :disabled="isEdit" style="width: 100%" placeholder="请选择投标主体">
                  <el-option v-for="c in auth.companies" :key="c.id" :label="c.name" :value="c.id" />
                </el-select>
              </el-form-item>
              <el-form-item label="项目状态">
                <el-select v-model="form.status" style="width: 100%">
                  <el-option v-for="s in STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
                </el-select>
              </el-form-item>
              <el-form-item label="项目名称" required class="full">
                <el-input v-model="form.name" placeholder="例如：某某单位某某系统采购项目" />
              </el-form-item>
              <el-form-item label="项目编号">
                <el-input v-model="form.project_no" placeholder="招标编号 / 项目编号" />
              </el-form-item>
              <el-form-item label="采购人/招标人">
                <el-input v-model="form.purchaser" />
              </el-form-item>
              <el-form-item label="代理机构">
                <el-input v-model="form.agency" />
              </el-form-item>
              <el-form-item label="地区">
                <el-input v-model="form.region" />
              </el-form-item>
              <el-form-item label="预算/最高限价（元）">
                <el-input v-model="form.budget" type="number" min="0" placeholder="预算金额（元）" />
              </el-form-item>
            </div>

            <h3 class="mb mt-16">时间节点</h3>
            <div class="form-grid">
              <el-form-item label="报名/获取文件截止">
                <el-input v-model="form.signup_deadline" placeholder="YYYY-MM-DD HH:mm" />
              </el-form-item>
              <el-form-item label="答疑/澄清截止">
                <el-input v-model="form.clarify_deadline" placeholder="YYYY-MM-DD HH:mm" />
              </el-form-item>
              <el-form-item label="投标截止">
                <el-input v-model="form.deadline" placeholder="YYYY-MM-DD HH:mm" />
              </el-form-item>
              <el-form-item label="开标时间">
                <el-input v-model="form.open_time" placeholder="YYYY-MM-DD HH:mm" />
              </el-form-item>
            </div>

            <div class="flex-between mt-16">
              <h3 style="margin: 0">保证金</h3>
              <span class="hint">保证金状态由财务/商务/负责人维护</span>
            </div>
            <div class="form-grid mt">
              <el-form-item label="保证金（元）">
                <el-input v-model="form.bond_amount" type="number" min="0" />
              </el-form-item>
              <el-form-item label="保证金缴纳截止">
                <el-input v-model="form.bond_deadline" placeholder="YYYY-MM-DD HH:mm" />
              </el-form-item>
              <el-form-item label="保证金状态">
                <el-select v-model="form.bond_status" style="width: 100%" :disabled="!canEditBond">
                  <el-option v-for="s in BOND_STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
                </el-select>
              </el-form-item>
              <el-form-item label="缴纳日期">
                <el-input v-model="form.bond_paid_at" :disabled="!canEditBond" placeholder="YYYY-MM-DD" />
              </el-form-item>
              <el-form-item label="退还日期">
                <el-input v-model="form.bond_refunded_at" :disabled="!canEditBond" placeholder="YYYY-MM-DD" />
              </el-form-item>
            </div>
            <el-alert v-if="!canEditBond" type="info" :closable="false" title="保证金状态、缴纳日期、退还日期由财务/商务/负责人维护；当前角色保存时将保留原有状态信息。" class="mb" />

            <h3 class="mb mt-16">备注</h3>
            <el-form-item>
              <el-input v-model="form.note" type="textarea" :rows="3" placeholder="备注" />
            </el-form-item>
          </el-form>

          <div class="flex" style="justify-content: flex-end">
            <el-button @click="cancel">取消</el-button>
            <el-button type="primary" :loading="saving" @click="save">保存</el-button>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.full { grid-column: 1 / -1; }
.warn-box { background: #FFF6DC; border-left: 3px solid var(--tg-warning); color: #A87500; padding: 8px 10px; border-radius: 4px; font-size: 12px; line-height: 20px; }
</style>