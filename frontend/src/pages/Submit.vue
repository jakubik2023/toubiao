<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { get, post, upload, pickFiles, download } from '@/api/http';
import { short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';
import DeadlineSeal from '@/components/DeadlineSeal.vue';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const jobs = useJobsStore();

const pid = computed(() => Number(route.params.id));
const p = ref<any>(null);
const loading = ref(true);
const statusBusy = ref(false);
const accounts = ref<any[]>([]);
const reviewComment = ref('');
const reviewBusy = ref('');
const delivery = reactive<any>({
  platform_name: '',
  platform_account_id: '',
  ca_holder: '',
  submit_method: 'electronic',
  submitted_at: '',
});
const resultForm = reactive<any>({
  result: 'lost',
  result_amount: '',
  winner: '',
  our_score: '',
  result_note: '',
});
const receipts = ref<number[]>([]);
const receiptFiles = ref<any[]>([]);
const uploadingReceipt = ref(false);
const submitting = ref(false);
const savingResult = ref(false);
const downloading = ref(false);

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
const DOC_STATE: Record<string, string> = { draft: '编写中', reviewing: '待审核', approved: '已审核通过' };
const DOC_STATUS: Record<string, string> = { draft: '标书编写中', reviewing: '标书审核中', approved: '标书已定稿' };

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
    q.budget ? '预算 ' + q.budget : '',
    q.deadline ? '截止 ' + q.deadline : '',
    q.open_time ? '开标 ' + q.open_time : '',
  ].filter(Boolean).join('　');
});
const docState = computed(() => {
  const st = p.value && p.value.doc ? p.value.doc.status : '';
  if (!st) return '还没有标书';
  return DOC_STATE[st] || st;
});
const canReview = computed(() => auth.can('manager', 'reviewer'));
const reviewEvents = computed(() => {
  const list = (p.value && p.value.events) || [];
  return list.filter((e: any) => /审核|提交|退回|通过|标书|强制|定稿/.test(String(e.action || '')));
});

function goTab(name: string | number) {
  const map: Record<string, string> = { overview: '', tender: '/tender', bid: '/bid', check: '/check', submit: '/submit' };
  const target = '/projects/' + pid.value + (map[String(name)] || '');
  if (router.currentRoute.value.path !== target) router.push(target);
}

async function loadAccounts() {
  if (!p.value) return;
  try {
    accounts.value = (await get<any[]>('/api/platform_accounts' + '?company_id=' + encodeURIComponent(String(p.value.company_id || '')), { quiet: true })) || [];
  } catch {
    accounts.value = [];
  }
}

function fillDelivery(data: any) {
  delivery.platform_name = data.platform_name || '';
  delivery.platform_account_id = data.platform_account_id ? String(data.platform_account_id) : '';
  delivery.ca_holder = data.ca_holder || '';
  delivery.submit_method = data.submit_method || 'electronic';
  delivery.submitted_at = data.submitted_at || '';
  receipts.value = (data.receipt_file_ids || []).slice();
}
function fillResult(data: any) {
  resultForm.result = data.result || 'lost';
  resultForm.result_amount = data.result_amount != null ? String(data.result_amount) : '';
  resultForm.winner = data.winner || '';
  resultForm.our_score = data.our_score != null ? String(data.our_score) : '';
  resultForm.result_note = data.result_note || '';
}

async function loadReceiptMeta() {
  if (!receipts.value.length) {
    receiptFiles.value = [];
    return;
  }
  try {
    const fs = (await post<any[]>('/api/files/meta', { ids: receipts.value }, { quiet: true })) || [];
    const map = new Map<number, any>();
    fs.forEach((f: any) => map.set(f.id, f));
    receiptFiles.value = receipts.value.map((id) => map.get(id) || { id, filename: '文件 ' + id });
  } catch {
    receiptFiles.value = receipts.value.map((id) => ({ id, filename: '文件 ' + id }));
  }
}

async function loadProject(mode: 'init' | 'delivery' | 'none' = 'none') {
  const data = await get<any>('/api/projects/' + pid.value);
  p.value = data;
  if (mode === 'init') {
    fillDelivery(data);
    fillResult(data);
    await Promise.all([loadReceiptMeta(), loadAccounts()]);
  } else if (mode === 'delivery') {
    fillDelivery(data);
    await Promise.all([loadReceiptMeta(), loadAccounts()]);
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

async function act(action: string, force = false) {
  if (!p.value) return;
  reviewBusy.value = action;
  try {
    await post('/api/projects/' + pid.value + '/review', { action, comment: reviewComment.value, force }, { quiet: true });
    ElMessage.success(action === 'submit' ? '已提交审核' : action === 'approve' ? '审核通过' : '已退回修改');
    await loadProject('none');
  } catch (e: any) {
    const msg = String((e && e.message) || '操作失败');
    if (action === 'approve' && !force && msg.includes('必须修改')) {
      try {
        await ElMessageBox.confirm(msg + '\n\n确定要强制通过吗？（会记录在项目动态里）', '强制通过', {
          confirmButtonText: '强制通过',
          cancelButtonText: '取消',
          type: 'warning',
        });
      } catch {
        return;
      }
      await act('approve', true);
    } else {
      ElMessage.error(msg);
    }
  } finally {
    reviewBusy.value = '';
  }
}

async function uploadReceipts() {
  const files = await pickFiles(true, 'image/*,.pdf');
  if (!files.length) return;
  uploadingReceipt.value = true;
  try {
    const uploaded = await Promise.all(files.map((x) => upload(x, 'receipt')));
    uploaded.forEach((f: any) => receipts.value.push(f.id));
    await loadReceiptMeta();
    ElMessage.success('回执已上传，请记得点击「登记已投递」保存');
  } finally {
    uploadingReceipt.value = false;
  }
}
function removeReceipt(id: number) {
  receipts.value = receipts.value.filter((x) => x !== id);
  loadReceiptMeta();
}
async function downloadFile(id: number) {
  try {
    await download('/api/files/' + id);
  } catch {
    // http 已提示错误
  }
}

async function submitDelivery() {
  submitting.value = true;
  try {
    const payload: any = {
      platform_name: delivery.platform_name,
      platform_account_id: delivery.platform_account_id === '' ? null : Number(delivery.platform_account_id),
      ca_holder: delivery.ca_holder,
      submit_method: delivery.submit_method,
      submitted_at: delivery.submitted_at,
      receipt_file_ids: receipts.value.slice(),
    };
    await post('/api/projects/' + pid.value + '/submission', payload);
    ElMessage.success('已登记投递');
    await loadProject('delivery');
  } finally {
    submitting.value = false;
  }
}

async function saveResult() {
  savingResult.value = true;
  try {
    await post('/api/projects/' + pid.value + '/result', {
      result: resultForm.result,
      result_amount: resultForm.result_amount === '' ? null : resultForm.result_amount,
      winner: resultForm.winner,
      our_score: resultForm.our_score === '' ? null : resultForm.our_score,
      result_note: resultForm.result_note,
    });
    ElMessage.success('已登记结果');
    await loadProject('none');
  } finally {
    savingResult.value = false;
  }
}

async function downloadAttachments() {
  downloading.value = true;
  try {
    const j: any = await jobs.run('下载公告附件并解析', () => post('/api/projects/' + pid.value + '/download_attachments'));
    const files = (j && j.result && j.result.files) || [];
    const okCount = files.filter((x: any) => x.file_id).length;
    const hasErr = files.some((x: any) => x.error);
    ElMessage.success('已下载 ' + okCount + ' 个附件' + (hasErr ? '（部分失败）' : ''));
    await loadProject('none');
  } finally {
    downloading.value = false;
  }
}

onMounted(async () => {
  loading.value = true;
  try {
    await loadProject('init');
  } finally {
    loading.value = false;
  }
});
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
        </div>
        <div class="project-head-actions">
          <el-select :model-value="p.status" :loading="statusBusy" style="width: 120px" @change="setStatus">
            <el-option v-for="s in STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
          </el-select>
        </div>
      </div>
    </div>

    <div class="page-card mb-16 tab-card">
      <el-tabs :model-value="'submit'" @tab-change="goTab">
        <el-tab-pane v-for="t in TABS" :key="t.name" :label="t.label" :name="t.name" />
      </el-tabs>
    </div>

    <div v-if="loading && !p" class="page-card" v-loading="true" style="height: 120px"></div>
    <template v-else-if="p">
      <div class="grid-2">
        <div class="stack">
          <div class="page-card">
            <h3 class="mb">标书审核</h3>
            <p style="margin: 0 0 8px">当前状态：<b>{{ docState }}</b></p>
            <p class="hint" style="margin: 0 0 12px">流程：编写 → 合规体检 → 提交审核 → 审核通过（定稿）→ 投递。审核通过后标书锁定，修改需先退回。</p>
            <el-input v-model="reviewComment" type="textarea" :rows="3" placeholder="审核意见 / 说明" />
            <div class="flex mt" style="flex-wrap: wrap">
              <el-button v-if="p.doc && p.doc.status === 'draft'" type="primary" :loading="reviewBusy === 'submit'" @click="act('submit')">提交审核</el-button>
              <template v-if="p.doc && p.doc.status === 'reviewing' && canReview">
                <el-button type="primary" :loading="reviewBusy === 'approve'" @click="act('approve')">审核通过</el-button>
                <el-button type="danger" plain :loading="reviewBusy === 'reject'" @click="act('reject')">退回修改</el-button>
              </template>
              <el-button v-if="p.doc" text @click="router.push('/projects/' + pid + '/bid')">打开标书编写</el-button>
              <el-button v-if="!p.doc" type="primary" plain @click="router.push('/projects/' + pid + '/bid')">去创建标书</el-button>
            </div>
            <div v-if="p.doc && p.doc.status === 'reviewing' && !canReview" class="hint mt">只有审核人或负责人可以审核通过 / 退回。</div>
            <div v-if="p.doc && p.doc.status === 'approved'" class="hint mt">标书已审核通过并锁定，修改需先退回。</div>
            <div v-if="p.doc && p.doc.status === 'draft'" class="hint mt">提交审核前，请先在「合规体检」运行一次体检。</div>
          </div>

          <div class="page-card">
            <h3 class="mb">审核记录</h3>
            <el-table :data="reviewEvents" empty-text="暂无审核记录">
              <el-table-column label="时间" width="120">
                <template #default="{ row }">
                  <span class="nowrap">{{ (row.created_at || '').slice(5, 16) }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="user_name" label="人员" width="100" />
              <el-table-column prop="action" label="动作" min-width="120" />
              <el-table-column prop="comment" label="说明" min-width="180" />
            </el-table>
          </div>

          <div v-if="p.notice" class="page-card">
            <div class="flex-between mb">
              <h3 style="margin: 0">招标附件 / 来源公告</h3>
              <el-button v-if="(p.notice.attachments || []).length" size="small" :loading="downloading" @click="downloadAttachments">下载招标附件并解析</el-button>
            </div>
            <div class="small mb">
              来源公告：<router-link :to="'/notices/' + p.notice.id">{{ short(p.notice.title, 60) }}</router-link>
              <a v-if="p.notice.url" :href="p.notice.url" target="_blank" rel="noopener" class="muted" style="margin-left: 8px">原文链接</a>
            </div>
            <ul v-if="(p.notice.attachments || []).length" class="plain-list">
              <li v-for="(a, i) in p.notice.attachments" :key="i">
                <a :href="a.url" target="_blank" rel="noopener">{{ a.name || a.url }}</a>
              </li>
            </ul>
            <div v-else class="hint">公告没有附件</div>
          </div>
        </div>

        <div class="stack">
          <div class="page-card">
            <h3 class="mb">投递登记</h3>
            <div class="req mb">系统不代替投递：电子投标请由经办人使用 CA 证书在官方平台加密上传；投递成功后在这里登记并上传回执截图，便于追溯。</div>
            <el-form label-position="top">
              <el-form-item label="投递平台">
                <el-input v-model="delivery.platform_name" placeholder="例如：某省公共资源交易平台" />
              </el-form-item>
              <el-form-item label="平台账号（台账）">
                <el-select v-model="delivery.platform_account_id" style="width: 100%">
                  <el-option value="" label="—" />
                  <el-option
                    v-for="a in accounts"
                    :key="a.id"
                    :value="String(a.id)"
                    :label="a.platform_name + ' / ' + (a.account_name || '') + (a.ca_holder ? ' / CA：' + a.ca_holder : '')"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="CA 证书持有人/经办人">
                <el-input v-model="delivery.ca_holder" />
              </el-form-item>
              <el-form-item label="投递方式">
                <el-select v-model="delivery.submit_method" style="width: 100%">
                  <el-option value="electronic" label="电子投标（CA 加密上传）" />
                  <el-option value="paper" label="纸质递交" />
                  <el-option value="both" label="电子 + 纸质" />
                </el-select>
              </el-form-item>
              <el-form-item label="投递时间">
                <el-input v-model="delivery.submitted_at" placeholder="留空则记为现在（YYYY-MM-DD HH:mm）" />
              </el-form-item>
            </el-form>
            <div class="flex" style="flex-wrap: wrap; align-items: center">
              <el-button :loading="uploadingReceipt" @click="uploadReceipts">上传回执</el-button>
              <span class="small muted">支持图片 / PDF，可多选</span>
            </div>
            <div class="receipt-list mt">
              <div v-if="!receiptFiles.length" class="hint">还没有上传回执</div>
              <div v-for="f in receiptFiles" :key="f.id" class="receipt-row">
                <a href="#" @click.prevent="downloadFile(f.id)">{{ f.filename }}</a>
                <el-button link type="danger" size="small" @click="removeReceipt(f.id)">移除</el-button>
              </div>
            </div>
            <div class="flex" style="justify-content: flex-end; margin-top: 12px">
              <el-button type="primary" :loading="submitting" @click="submitDelivery">登记已投递</el-button>
            </div>
          </div>

          <div class="page-card">
            <h3 class="mb">开标结果与复盘</h3>
            <el-form label-position="top">
              <el-form-item label="结果">
                <el-select v-model="resultForm.result" style="width: 100%">
                  <el-option value="won" label="中标" />
                  <el-option value="lost" label="未中标" />
                  <el-option value="failed" label="流标/废标" />
                  <el-option value="abandoned" label="放弃投标" />
                </el-select>
              </el-form-item>
              <el-form-item label="中标金额（元）">
                <el-input v-model="resultForm.result_amount" type="number" min="0" />
              </el-form-item>
              <el-form-item label="中标人">
                <el-input v-model="resultForm.winner" />
              </el-form-item>
              <el-form-item label="我方得分">
                <el-input v-model="resultForm.our_score" type="number" />
              </el-form-item>
              <el-form-item label="复盘：失分点 / 经验">
                <el-input v-model="resultForm.result_note" type="textarea" :rows="3" />
              </el-form-item>
            </el-form>
            <p class="hint">登记结果后，本项目的技术方案会自动存入「历史标书」，以后写同类标书时可被检索复用。</p>
            <div class="flex" style="justify-content: flex-end">
              <el-button type="primary" :loading="savingResult" @click="saveResult">登记结果</el-button>
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.project-head { display: flex; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.project-head-main { flex: 1; min-width: 0; }
.project-title { font-size: 18px; line-height: 26px; font-weight: 500; color: var(--tg-text-1); margin: 0; }
.project-head-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
.tab-card { padding: 0 16px; }
.tab-card :deep(.el-tabs__header) { margin-bottom: 0; }
.req { background: var(--tg-fill); border-left: 3px solid var(--tg-blue); padding: 10px 12px; border-radius: 4px; color: var(--tg-text-2); white-space: pre-wrap; line-height: 22px; font-size: 12px; }
.plain-list { margin: 0; padding-left: 20px; line-height: 24px; }
.receipt-list { display: flex; flex-direction: column; gap: 4px; }
.receipt-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 13px; }
</style>
