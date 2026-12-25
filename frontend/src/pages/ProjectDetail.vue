<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { del, get, post } from '@/api/http';
import { fmtAmount, short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import DeadlineSeal from '@/components/DeadlineSeal.vue';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const pid = computed(() => Number(route.params.id));
const p = ref<any>(null);
const loading = ref(true);
const statusBusy = ref(false);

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
const TABS = [
  { name: 'overview', label: '概览与节点' },
  { name: 'tender', label: '招标文件与清单' },
  { name: 'bid', label: '标书编写' },
  { name: 'check', label: '合规体检' },
  { name: 'submit', label: '审核与投递' },
];
const DOC_STATUS: Record<string, string> = { draft: '标书编写中', reviewing: '标书审核中', approved: '标书已定稿' };
const BOND_STATUS: Record<string, string> = { none: '无需/未缴', paid: '已缴纳', refunded: '已退还', forfeited: '被没收' };

const deadline = computed(() => {
  if (!p.value) return '';
  return ['submitted', 'opened'].includes(p.value.status) ? p.value.open_time : p.value.deadline;
});
const metaLine = computed(() => {
  const q = p.value;
  if (!q) return '';
  return [
    q.company_name,
    q.project_no ? '编号 ' + q.project_no : '',
    q.purchaser,
    q.budget ? '预算 ' + fmtAmount(q.budget) : '',
    q.deadline ? '截止 ' + q.deadline : '',
    q.open_time ? '开标 ' + q.open_time : '',
  ].filter(Boolean).join('　');
});

function goTab(name: string | number) {
  const map: Record<string, string> = { overview: '', tender: '/tender', bid: '/bid', check: '/check', submit: '/submit' };
  const target = '/projects/' + pid.value + (map[String(name)] || '');
  if (router.currentRoute.value.path !== target) router.push(target);
}
function bondName(s: string) {
  return BOND_STATUS[s] || s || '—';
}
function winnersText(winners: any[]) {
  const parts = (winners || []).map((w: any) => String(w.name || '') + (w.amount != null && w.amount !== '' ? '（' + fmtAmount(w.amount) + '）' : ''));
  return parts.filter(Boolean).join('、') || '未识别';
}

async function load() {
  loading.value = true;
  try {
    p.value = await get<any>('/api/projects/' + pid.value);
  } finally {
    loading.value = false;
  }
}

async function setStatus(st: any) {
  if (!p.value || st === p.value.status) return;
  statusBusy.value = true;
  try {
    p.value = await post<any>('/api/projects/' + pid.value + '/status', { status: st });
    ElMessage.success('状态已更新');
  } finally {
    statusBusy.value = false;
  }
}

async function removeProject() {
  if (!p.value) return;
  try {
    await ElMessageBox.confirm('删除项目「' + p.value.name + '」？会同时删除招标文件解析、标书章节、体检记录和项目动态，且不可恢复。', '删除项目', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    });
  } catch {
    return;
  }
  await del('/api/projects/' + pid.value);
  ElMessage.success('项目已删除');
  router.push('/projects');
}

onMounted(() => { load(); });
</script>

<template>
  <div>
    <div v-if="p" class="page-card mb-16">
      <div class="project-head">
        <DeadlineSeal :deadline="deadline" />
        <div class="project-head-main">
          <div class="flex" style="flex-wrap: wrap">
            <h2 class="project-title">{{ p.name }}</h2>
            <el-tag type="primary" effect="light">{{ p.status_name }}</el-tag>
            <el-tag v-if="p.doc" :type="p.doc.status === 'approved' ? 'success' : p.doc.status === 'reviewing' ? 'warning' : 'info'" effect="light">
              {{ DOC_STATUS[p.doc.status] || p.doc.status }}
            </el-tag>
          </div>
          <div class="hint mt">{{ metaLine || '暂无项目信息' }}</div>
          <div v-if="p.notice" class="small mt">
            来源公告：<router-link :to="'/notices/' + p.notice.id">{{ short(p.notice.title, 60) }}</router-link>
            <a v-if="p.notice.url" :href="p.notice.url" target="_blank" rel="noopener" class="muted" style="margin-left: 8px">原文链接</a>
          </div>
          <div v-if="p.same_notice_projects && p.same_notice_projects.length" class="warn-box mt">
            串标风险：本系统中「{{ p.same_notice_projects.map((x: any) => x.company_name).join('、') }}」也在投这个项目。存在控股、管理关系或负责人为同一人的单位不得参加同一标段投标，请负责人确认。
          </div>
        </div>
        <div class="project-head-actions">
          <el-select :model-value="p.status" :loading="statusBusy" style="width: 120px" @change="setStatus">
            <el-option v-for="s in STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
          </el-select>
          <el-button type="primary" plain @click="router.push('/projects/' + pid + '/edit')">编辑项目</el-button>
          <el-button v-if="auth.can('admin', 'manager')" type="danger" plain @click="removeProject">删除</el-button>
        </div>
      </div>
    </div>

    <div class="page-card mb-16 tab-card">
      <el-tabs :model-value="'overview'" @tab-change="goTab">
        <el-tab-pane v-for="t in TABS" :key="t.name" :label="t.label" :name="t.name" />
      </el-tabs>
    </div>

    <div v-if="loading && !p" class="page-card" v-loading="true" style="height: 120px"></div>
    <div v-else-if="!p" class="page-card empty-box">项目不存在或加载失败</div>

    <div v-else class="grid-2">
      <div class="page-card">
        <div class="flex-between mb">
          <h3 style="margin: 0">项目信息与节点</h3>
          <el-button type="primary" plain size="small" @click="router.push('/projects/' + pid + '/edit')">编辑项目</el-button>
        </div>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="投标主体">{{ p.company_name || '—' }}</el-descriptions-item>
          <el-descriptions-item label="项目编号">{{ p.project_no || '—' }}</el-descriptions-item>
          <el-descriptions-item label="采购人/招标人">{{ p.purchaser || '—' }}</el-descriptions-item>
          <el-descriptions-item label="代理机构">{{ p.agency || '—' }}</el-descriptions-item>
          <el-descriptions-item label="地区">{{ p.region || '—' }}</el-descriptions-item>
          <el-descriptions-item label="预算/最高限价">{{ p.budget ? fmtAmount(p.budget) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="报名/获取文件截止">{{ p.signup_deadline || '—' }}</el-descriptions-item>
          <el-descriptions-item label="答疑/澄清截止">{{ p.clarify_deadline || '—' }}</el-descriptions-item>
          <el-descriptions-item label="投标截止">{{ p.deadline || '—' }}</el-descriptions-item>
          <el-descriptions-item label="开标时间">{{ p.open_time || '—' }}</el-descriptions-item>
          <el-descriptions-item label="保证金">{{ p.bond_amount != null && p.bond_amount !== '' ? fmtAmount(p.bond_amount) : '—' }}</el-descriptions-item>
          <el-descriptions-item label="保证金缴纳截止">{{ p.bond_deadline || '—' }}</el-descriptions-item>
          <el-descriptions-item label="保证金状态">{{ bondName(p.bond_status) }}</el-descriptions-item>
          <el-descriptions-item label="缴纳日期">{{ p.bond_paid_at || '—' }}</el-descriptions-item>
          <el-descriptions-item label="退还日期">{{ p.bond_refunded_at || '—' }}</el-descriptions-item>
          <el-descriptions-item label="负责人">{{ p.owner_name || '—' }}</el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">
            <span style="white-space: pre-wrap">{{ p.note || '—' }}</span>
          </el-descriptions-item>
        </el-descriptions>
      </div>

      <div class="stack">
        <div v-if="p.result_notice" class="page-card">
          <h3 class="mb">已关联的结果公告</h3>
          <p style="margin: 0 0 8px">
            <router-link :to="'/notices/' + p.result_notice.id">{{ p.result_notice.title }}</router-link>
          </p>
          <p style="margin: 0 0 8px">中标人：{{ winnersText(p.result_notice.winners) }}</p>
          <p class="hint" style="margin: 0">到「审核与投递」里确认并登记最终结果。</p>
        </div>

        <div class="page-card">
          <h3 class="mb">项目动态</h3>
          <el-timeline v-if="(p.events || []).length">
            <el-timeline-item v-for="e in p.events" :key="e.id" :timestamp="(e.created_at || '').slice(5, 16)" placement="top">
              <div class="event-line">
                <span class="event-action">{{ e.action }}</span>
                <span v-if="e.user_name" class="muted small">{{ e.user_name }}</span>
              </div>
              <div v-if="e.comment" class="small muted" style="white-space: pre-wrap">{{ e.comment }}</div>
            </el-timeline-item>
          </el-timeline>
          <div v-else class="empty-box">暂无记录</div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.project-head { display: flex; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.project-head-main { flex: 1; min-width: 0; }
.project-title { font-size: 18px; line-height: 26px; font-weight: 500; color: var(--tg-text-1); margin: 0; }
.project-head-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
.tab-card { padding: 0 16px; }
.tab-card :deep(.el-tabs__header) { margin-bottom: 0; }
.warn-box { background: #FFF6DC; border-left: 3px solid var(--tg-warning); color: #A87500; padding: 8px 10px; border-radius: 4px; font-size: 12px; line-height: 20px; }
.event-line { display: flex; align-items: center; gap: 8px; }
.event-action { font-size: 13px; font-weight: 500; color: var(--tg-text-1); }
</style>
