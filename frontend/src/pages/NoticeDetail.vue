<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ArrowLeft, CircleClose, Download, Plus, Promotion, Refresh, Star, StarFilled } from '@element-plus/icons-vue';
import { get, post } from '@/api/http';
import PageHeader from '@/components/PageHeader.vue';
import DeadlineSeal from '@/components/DeadlineSeal.vue';
import LevelTag from '@/components/LevelTag.vue';
import { useAuthStore } from '@/stores/auth';
import { fmtAmount } from '@/utils/format';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();

const id = computed(() => Number(route.params.id));
const notice = ref<any>(null);
const loading = ref(false);
const activeTab = ref('info');
const fetching = ref(false);
const aiLoading = ref(false);
const statusBusy = ref(false);
const aiCheckId = ref<number | null>(null);
const rematching = ref(false);

let loadSeq = 0;
async function load() {
  if (!id.value || Number.isNaN(id.value)) { notice.value = null; return; }
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const d = await get<any>('/api/notices/' + id.value);
    if (seq !== loadSeq) return;
    notice.value = d;
  } catch (e) {
    if (seq === loadSeq) notice.value = null;
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

watch(id, (v) => {
  if (v) { activeTab.value = 'info'; load(); } else notice.value = null;
}, { immediate: true });

const isManual = computed(() => String(notice.value?.url || '').startsWith('manual://'));
const selectedMatch = computed<any>(() => {
  const list = notice.value?.matches || [];
  if (!list.length) return null;
  return list.find((x: any) => !auth.cid || x.company_id === auth.cid) || list[0];
});
const kvRows = computed<[string, any][]>(() => {
  const n = notice.value;
  if (!n) return [];
  const rows: [string, any][] = [
    ['项目编号', n.project_no],
    ['采购人', n.purchaser],
    ['代理机构', n.agency],
    ['地区', n.region],
    ['品目', n.category],
    ['预算/限价', fmtAmount(n.budget)],
    ['获取文件截止', n.doc_get_end],
    ['投标截止', n.deadline],
    ['开标时间', n.open_time],
    ['保证金', n.bond_text],
    ['联合体', n.joint_venture],
    ['中小企业', n.sme_only ? '专门面向中小企业' : ''],
  ];
  return rows.filter(x => x[1]);
});
const qualificationText = computed(() => {
  const t = notice.value?.qualification_text;
  return t ? String(t).replace(/\n{2,}/g, '\n') : '';
});
const aiErrorText = computed(() => String(notice.value?.ai_summary?.error || '').trim());
const aiHasContent = computed(() => {
  const a = notice.value?.ai_summary;
  if (!a || typeof a !== 'object') return false;
  if (aiErrorText.value) return false;
  for (const k of ['one_line', 'scoring', 'suggestion']) {
    if (String(a[k] || '').trim()) return true;
  }
  for (const k of ['requirements', 'key_dates', 'risks']) {
    if (Array.isArray(a[k]) && a[k].length) return true;
  }
  return false;
});

function goBack() { router.push('/notices'); }
function openDetail(nid: any) { router.push('/notices/' + nid); }
function openProject(pid: any) { router.push('/projects/' + pid); }

async function rematchNotice() {
  const n = notice.value;
  if (!n) return;
  rematching.value = true;
  try {
    await post('/api/notices/' + n.id + '/rematch');
    ElMessage.success('已重新匹配');
    await load();
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    rematching.value = false;
  }
}

async function fetchDetail() {
  const n = notice.value;
  if (!n) return;
  fetching.value = true;
  try {
    await post('/api/notices/' + n.id + '/fetch_detail');
    ElMessage.success('已更新');
    await load();
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    fetching.value = false;
  }
}

async function changeMatchStatus(m: any, st: string) {
  if (!m) return;
  statusBusy.value = true;
  try {
    await post('/api/matches/' + m.id + '/status', { status: st });
    ElMessage.success('已更新');
    await load();
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    statusBusy.value = false;
  }
}

async function footerToggleIgnore() {
  const m = selectedMatch.value;
  if (!m) return;
  if (m.status === 'ignored') { await changeMatchStatus(m, 'new'); return; }
  statusBusy.value = true;
  try {
    await post('/api/matches/' + m.id + '/status', { status: 'ignored' });
    ElMessage.success('已更新');
    router.push('/notices');
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    statusBusy.value = false;
  }
}

async function aiCheck(m: any) {
  if (!m) return;
  aiCheckId.value = m.id;
  try {
    await post('/api/matches/' + m.id + '/ai_check');
    ElMessage.success('AI 复核完成');
    await load();
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    if (aiCheckId.value === m.id) aiCheckId.value = null;
  }
}

async function generateAi() {
  const n = notice.value;
  if (!n) return;
  aiLoading.value = true;
  try {
    const d = await post<any>('/api/notices/' + n.id + '/ai_summary');
    n.ai_summary = d;
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    aiLoading.value = false;
  }
}

function statusLabel(st: string): string {
  const map: Record<string, string> = { new: '未处理', fav: '已收藏', project: '已立项', ignored: '已忽略' };
  return map[st] || st || '未处理';
}

function projectFor(companyId: any): any {
  return (notice.value?.projects || []).find((p: any) => p.company_id === companyId);
}

function winnerNames(row: any): string {
  const list = row && row.winners ? row.winners : [];
  return list.map((w: any) => w.name).filter(Boolean).join('、') || '—';
}
function historyAmount(row: any): string {
  const list = row && row.winners ? row.winners : [];
  const amount = row?.award_amount || ((list[0] || {}) as any).amount;
  return fmtAmount(amount) || '—';
}

// ------------------------------------------------------------ 指派给同事
const assignVisible = ref(false);
const assignLoading = ref(false);
const users = ref<any[]>([]);
const assignForm = reactive<{ uid: number | null }>({ uid: null });
const activeUsers = computed(() => users.value.filter((u: any) => u.active));

async function openAssign() {
  if (!selectedMatch.value) return;
  assignForm.uid = null;
  try {
    const list = await get<any[]>('/api/users');
    users.value = list || [];
    assignVisible.value = true;
  } catch (e) {
    // 错误已由 http 统一提示
  }
}

async function submitAssign() {
  const m = selectedMatch.value;
  if (!m) return;
  if (!assignForm.uid) { ElMessage.warning('请选择要指派的同事'); return; }
  assignLoading.value = true;
  try {
    await post('/api/matches/' + m.id + '/status', { assigned_to: Number(assignForm.uid), status: 'fav' });
    ElMessage.success('已指派并收藏');
    assignVisible.value = false;
    await load();
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    assignLoading.value = false;
  }
}

// ------------------------------------------------------------ 立项准备投标
const projectVisible = ref(false);
const projectLoading = ref(false);
const projectForm = reactive({ company_id: 0 });

function openCreateProject() {
  if (!auth.companies.length) { ElMessage.error('请先在「主体与订阅」里添加投标主体'); return; }
  const m = selectedMatch.value;
  const def = m ? m.company_id : (auth.cid || auth.companies[0].id);
  projectForm.company_id = Number(def);
  projectVisible.value = true;
}

async function submitCreateProject() {
  const n = notice.value;
  if (!n) return;
  if (!projectForm.company_id) { ElMessage.warning('请选择投标主体'); return; }
  projectLoading.value = true;
  try {
    const p = await post<any>('/api/projects', { company_id: Number(projectForm.company_id), notice_id: n.id });
    projectVisible.value = false;
    router.push('/projects/' + p.id);
  } catch (e) {
    // 错误已由 http 统一提示
  } finally {
    projectLoading.value = false;
  }
}
</script>

<template>
  <div class="notice-detail-page" v-loading="loading">
    <PageHeader :title="notice ? notice.title : '标讯详情'">
      <el-button :icon="ArrowLeft" @click="goBack">返回列表</el-button>
      <template v-if="notice">
        <el-button v-for="p in notice.projects || []" :key="p.id" type="primary" @click="openProject(p.id)">
          打开项目：{{ auth.companyName(p.company_id) }}
        </el-button>
        <el-button
          v-if="auth.can('manager', 'sales', 'writer')"
          :type="notice.projects && notice.projects.length ? 'default' : 'primary'"
          :icon="Plus"
          @click="openCreateProject"
        >立项准备投标</el-button>
        <template v-if="selectedMatch">
          <el-button
            :icon="selectedMatch?.status === 'fav' ? StarFilled : Star"
            :loading="statusBusy"
            @click="changeMatchStatus(selectedMatch, selectedMatch?.status === 'fav' ? 'new' : 'fav')"
          >{{ selectedMatch?.status === 'fav' ? '取消收藏' : '收藏' }}</el-button>
          <el-button :icon="CircleClose" :loading="statusBusy" @click="footerToggleIgnore">
            {{ selectedMatch?.status === 'ignored' ? '取消忽略' : '不感兴趣' }}
          </el-button>
          <el-button :icon="Promotion" @click="openAssign">指派给同事</el-button>
        </template>
        <el-button v-if="!isManual" :icon="Refresh" :loading="fetching" @click="fetchDetail">
          {{ notice.detail_fetched ? '重新抓取' : '抓取详情' }}
        </el-button>
      </template>
    </PageHeader>

    <div class="page-card">
      <div v-if="!notice && !loading" class="empty-box">
        <el-empty description="标讯不存在或加载失败">
          <el-button @click="goBack">返回标讯列表</el-button>
        </el-empty>
      </div>

      <template v-if="notice">
        <div class="detail-top">
          <DeadlineSeal :deadline="notice.notice_type === 'tender' ? notice.deadline : ''" />
          <div class="grow">
            <div class="flex">
              <span class="type-tag">{{ notice.type_label || notice.type_name }}</span>
              <a v-if="!isManual" :href="notice.url" target="_blank" rel="noopener">打开原公告</a>
              <span v-else class="muted small">人工导入</span>
            </div>
            <div class="small muted" style="margin-top: 4px">
              {{ notice.source_name }} · 发布 {{ notice.publish_time || '未知' }}{{ notice.detail_fetched ? '' : ' · 尚未抓取详情' }}
            </div>
          </div>
        </div>

        <el-tabs v-model="activeTab">
          <el-tab-pane label="概要与匹配" name="info">
            <div v-if="kvRows.length" class="kv-grid">
              <div v-for="r in kvRows" :key="r[0]" class="kv-item">
                <div class="kv-k">{{ r[0] }}</div>
                <div class="kv-v">{{ r[1] }}</div>
              </div>
            </div>

            <template v-if="notice.winners && notice.winners.length">
              <h4 class="sub-title">中标/成交人</h4>
              <el-table :data="notice.winners" size="small" border>
                <el-table-column prop="name" label="供应商" min-width="180" />
                <el-table-column label="金额" min-width="140">
                  <template #default="{ row }">
                    {{ row.amount ? fmtAmount(row.amount) : (row.amount_text || '') }}
                  </template>
                </el-table-column>
                <el-table-column prop="score" label="得分" width="100" />
              </el-table>
            </template>

            <template v-if="notice.qualification_text">
              <h4 class="sub-title">资格要求（公告原文）</h4>
              <div class="pre-box">{{ qualificationText }}</div>
            </template>

            <div class="match-section-head">
              <h4 class="sub-title">与各投标主体的匹配</h4>
              <el-button size="small" :icon="Refresh" :loading="rematching" @click="rematchNotice">重新匹配</el-button>
            </div>
            <el-empty v-if="!notice.matches || !notice.matches.length" description="没有命中任何主体的订阅" :image-size="60">
              <span class="hint">可以直接「立项准备投标」，或调整订阅关键词</span>
            </el-empty>
            <div v-for="m in notice.matches || []" :key="m.id" class="match-card">
              <div class="match-head">
                <div class="flex match-title">
                  <b>{{ m.company_short || m.company_name }}</b>
                  <LevelTag :level="m.level" :by="m.level_by" />
                  <span class="muted small">{{ Math.round(m.score) }} 分</span>
                </div>
                <div class="flex match-actions">
                  <el-button size="small" :loading="aiCheckId === m.id" @click="aiCheck(m)">AI 复核资格</el-button>
                  <el-button size="small" :disabled="statusBusy" @click="changeMatchStatus(m, m.status === 'fav' ? 'new' : 'fav')">
                    {{ m.status === 'fav' ? '取消收藏' : '收藏' }}
                  </el-button>
                  <el-button size="small" :disabled="statusBusy" @click="changeMatchStatus(m, m.status === 'ignored' ? 'new' : 'ignored')">
                    {{ m.status === 'ignored' ? '取消忽略' : '忽略' }}
                  </el-button>
                  <el-button
                    v-if="m.status === 'project' && projectFor(m.company_id)"
                    size="small"
                    type="primary"
                    plain
                    @click="openProject(projectFor(m.company_id).id)"
                  >打开项目</el-button>
                </div>
              </div>
              <div class="match-body">
                <ul v-if="m.reasons && m.reasons.length" class="reason-list">
                  <li v-for="(r, i) in m.reasons" :key="i">{{ r }}</li>
                </ul>
                <div v-if="m.missing && m.missing.length" class="missing-line">缺少/不满足：{{ m.missing.join('；') }}</div>
                <div class="small muted match-status">状态：{{ statusLabel(m.status) }}</div>
              </div>
            </div>

            <template v-if="notice.duplicates && notice.duplicates.length">
              <h4 class="sub-title">同一项目的其他转载</h4>
              <ul class="plain-list">
                <li v-for="d in notice.duplicates" :key="d.id">
                  <a :href="d.url" target="_blank" rel="noopener">{{ d.title }}</a>
                  <span class="muted small"> {{ d.source_name }}</span>
                  <el-button v-if="d.id !== notice.id" link type="primary" size="small" @click="openDetail(d.id)">查看详情</el-button>
                </li>
              </ul>
            </template>

            <template v-if="notice.attachments && notice.attachments.length">
              <h4 class="sub-title">公告附件</h4>
              <ul class="plain-list">
                <li v-for="(a, i) in notice.attachments" :key="i">
                  <a :href="a.url" target="_blank" rel="noopener"><el-icon><Download /></el-icon> {{ a.name }}</a>
                </li>
              </ul>
              <div class="small muted">立项后可在项目里一键下载附件并自动解析招标文件</div>
            </template>
          </el-tab-pane>

          <el-tab-pane label="AI 解读" name="ai">
            <div v-if="!aiHasContent" class="empty-box">
              <el-empty :description="aiErrorText ? 'AI 解读失败：' + aiErrorText : '还没有 AI 解读'" :image-size="60">
                <div class="hint" style="margin-bottom: 12px">用大白话说清楚：买什么、要什么资质、怎么评分、有什么坑、值不值得投</div>
                <el-button type="primary" :loading="aiLoading" @click="generateAi">{{ notice.ai_summary ? '重新生成 AI 解读' : '生成 AI 解读' }}</el-button>
              </el-empty>
            </div>
            <div v-else class="ai-box">
              <div class="ai-one">{{ notice.ai_summary.one_line || '' }}</div>
              <template v-if="notice.ai_summary.requirements && notice.ai_summary.requirements.length">
                <h4 class="sub-title">资格要求</h4>
                <ul class="plain-list">
                  <li v-for="(x, i) in notice.ai_summary.requirements" :key="i">{{ x }}</li>
                </ul>
              </template>
              <template v-if="notice.ai_summary.scoring">
                <h4 class="sub-title">评分方式</h4>
                <p class="ai-p">{{ notice.ai_summary.scoring }}</p>
              </template>
              <template v-if="notice.ai_summary.key_dates && notice.ai_summary.key_dates.length">
                <h4 class="sub-title">关键时间</h4>
                <ul class="plain-list">
                  <li v-for="(x, i) in notice.ai_summary.key_dates" :key="i">{{ x }}</li>
                </ul>
              </template>
              <template v-if="notice.ai_summary.risks && notice.ai_summary.risks.length">
                <h4 class="sub-title">注意事项</h4>
                <ul class="plain-list">
                  <li v-for="(x, i) in notice.ai_summary.risks" :key="i">{{ x }}</li>
                </ul>
              </template>
              <template v-if="notice.ai_summary.suggestion">
                <h4 class="sub-title">建议</h4>
                <p class="ai-p">{{ notice.ai_summary.suggestion }}</p>
              </template>
              <p class="small muted">AI 解读基于公告原文，仅供参考，以招标文件为准。</p>
            </div>
          </el-tab-pane>

          <el-tab-pane label="公告正文" name="text">
            <div class="pre-box text-box">{{ notice.content_text || '（还没有正文，点「抓取详情」）' }}</div>
          </el-tab-pane>

          <el-tab-pane :label="'甲方历史（' + ((notice.purchaser_history && notice.purchaser_history.length) || 0) + '）'" name="history">
            <el-empty
              v-if="!(notice.purchaser_history && notice.purchaser_history.length)"
              description="还没有这个采购人的中标记录"
              :image-size="60"
            >
              <span class="hint">系统采集到该采购人的中标公告后会自动出现在这里</span>
            </el-empty>
            <el-table v-else :data="notice.purchaser_history" size="small" border>
              <el-table-column label="公告" min-width="260">
                <template #default="{ row }">
                  <el-button link type="primary" @click="openDetail(row.id)">{{ row.title }}</el-button>
                </template>
              </el-table-column>
              <el-table-column label="中标人" min-width="180">
                <template #default="{ row }">{{ winnerNames(row) }}</template>
              </el-table-column>
              <el-table-column label="金额" width="150">
                <template #default="{ row }">{{ historyAmount(row) }}</template>
              </el-table-column>
              <el-table-column label="时间" width="120">
                <template #default="{ row }">{{ (row.publish_time || '').slice(0, 10) }}</template>
              </el-table-column>
            </el-table>
          </el-tab-pane>
        </el-tabs>
      </template>
    </div>

    <el-dialog v-model="assignVisible" title="指派标讯" width="420px" :close-on-click-modal="false">
      <div class="field">
        <label>指派给</label>
        <el-select v-model="assignForm.uid" placeholder="选择同事" style="width: 100%">
          <el-option v-for="u in activeUsers" :key="u.id" :value="u.id" :label="u.display_name + '（' + u.role_name + '）'" />
        </el-select>
      </div>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="assignLoading" @click="submitAssign">指派</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="projectVisible" title="立项准备投标" width="440px" :close-on-click-modal="false">
      <div class="field">
        <label>投标主体</label>
        <el-select v-model="projectForm.company_id" style="width: 100%">
          <el-option v-for="c in auth.companies" :key="c.id" :value="c.id" :label="c.name" />
        </el-select>
      </div>
      <p v-if="notice && notice.projects && notice.projects.length" class="warn-line">
        注意：本系统里已经有主体在投这个项目。存在控股、管理关系或负责人为同一人的单位不得参加同一标段投标。
      </p>
      <p class="hint">立项后会带入公告里的项目编号、采购人、预算、截止时间等信息，可以继续上传招标文件、编写标书。</p>
      <template #footer>
        <el-button @click="projectVisible = false">取消</el-button>
        <el-button type="primary" :loading="projectLoading" @click="submitCreateProject">立项</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.detail-top { display: flex; align-items: flex-start; gap: 12px; padding-bottom: 12px; border-bottom: 1px solid var(--tg-divider); }
.type-tag { display: inline-flex; align-items: center; padding: 0 6px; line-height: 20px; border-radius: 4px; background: var(--tg-selected); color: var(--tg-blue); font-size: 12px; white-space: nowrap; }
.kv-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px 16px; margin-bottom: 8px; }
.kv-item { background: var(--tg-fill); border-radius: 6px; padding: 8px 10px; }
.kv-k { font-size: 12px; color: var(--tg-text-4); line-height: 18px; }
.kv-v { font-size: 13px; color: var(--tg-text-1); line-height: 20px; word-break: break-all; }
.sub-title { font-size: 15px; margin: 18px 0 8px; color: var(--tg-text-1); }
.match-section-head { display: flex; align-items: center; justify-content: space-between; margin: 18px 0 8px; }
.match-section-head .sub-title { margin: 0; }
.pre-box { background: var(--tg-fill); border-radius: 6px; padding: 12px; font-size: 13px; line-height: 22px; color: var(--tg-text-2); white-space: pre-wrap; word-break: break-word; }
.text-box { max-height: 70vh; overflow-y: auto; }
.match-card { border: 1px solid var(--tg-divider); border-radius: 8px; margin-bottom: 10px; overflow: hidden; }
.match-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 10px 12px; background: var(--tg-fill); border-bottom: 1px solid var(--tg-divider); }
.match-title { flex-wrap: wrap; }
.match-actions { flex-wrap: wrap; }
.match-body { padding: 10px 12px; }
.reason-list { margin: 0; padding-left: 18px; font-size: 13px; line-height: 22px; color: var(--tg-text-2); }
.missing-line { margin-top: 8px; font-size: 13px; line-height: 20px; color: var(--tg-warning); }
.match-status { margin-top: 6px; }
.plain-list { margin: 0; padding-left: 18px; font-size: 13px; line-height: 24px; color: var(--tg-text-2); }
.ai-one { background: var(--tg-fill); border-radius: 6px; padding: 12px; font-size: 14px; line-height: 22px; color: var(--tg-text-1); margin-bottom: 8px; }
.ai-p { margin: 0; font-size: 13px; line-height: 22px; color: var(--tg-text-2); }
.field { margin-bottom: 14px; }
.field label { display: block; margin-bottom: 6px; font-size: 13px; color: var(--tg-text-2); }
.warn-line { color: var(--tg-warning); font-size: 13px; line-height: 20px; margin: 0 0 8px; }
@media (max-width: 1100px) {
  .kv-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
