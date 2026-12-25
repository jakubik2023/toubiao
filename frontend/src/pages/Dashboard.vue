<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { Refresh } from '@element-plus/icons-vue';
import { get } from '@/api/http';
import { fmtAmount, nowStr, short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import PageHeader from '@/components/PageHeader.vue';
import DeadlineSeal from '@/components/DeadlineSeal.vue';
import LevelTag from '@/components/LevelTag.vue';

interface SetupStep { done: boolean; t: string; s: string; to: string; }
type TagType = 'info' | 'success' | 'warning' | 'danger';

const router = useRouter();
const auth = useAuthStore();
const data = ref<any>(null);
const loading = ref(false);
const err = ref('');

const steps = computed<SetupStep[]>(() => {
  const d = data.value;
  if (!d) return [];
  const s = d.setup || {};
  return [
    { done: (s.companies || 0) > 0, t: '添加投标主体', s: '公司名称、法人、地址等', to: '/companies' },
    { done: (s.subscriptions || 0) > 0, t: '设置订阅关键词', s: '决定每天推什么标', to: '/subscriptions' },
    { done: (s.library || 0) > 0, t: '整理资料库', s: '资质、业绩、人员、方案', to: '/library' },
    { done: !!d.llm_enabled, t: '配置 AI 模型', s: '资格复核、解析、写标', to: '/settings/llm' },
    { done: !!s.notify, t: '接入群机器人', s: '企业微信/钉钉/飞书推送', to: '/settings/notify' },
  ];
});
const remaining = computed(() => steps.value.filter(x => !x.done).length);
const showSetup = computed(() => steps.value.length > 0 && remaining.value > 0);

async function load() {
  loading.value = true;
  err.value = '';
  try {
    data.value = await get('/api/stats/dashboard');
  } catch (e: any) {
    err.value = e?.message || '加载失败';
  } finally {
    loading.value = false;
  }
}

function openNotice(id: any) {
  if (id !== undefined && id !== null) router.push('/notices/' + id);
}

function scoreText(m: any): number {
  return Math.round(Number(m?.score) || 0);
}

function isPast(validTo: any): boolean {
  const t = new Date();
  const p = (n: number) => (n < 10 ? '0' + n : '' + n);
  const today = t.getFullYear() + '-' + p(t.getMonth() + 1) + '-' + p(t.getDate());
  return String(validTo || '') < today;
}

function sourceState(s: any): { text: string; type: TagType; title: string } {
  if (!s?.enabled) return { text: '未启用', type: 'info', title: '' };
  if (s.paused_until && String(s.paused_until) > nowStr()) {
    return { text: '暂停至 ' + String(s.paused_until).slice(5, 16), type: 'danger', title: s.last_message || '' };
  }
  if (s.last_status === 'ok') return { text: '正常', type: 'success', title: '' };
  if (!s.last_status) return { text: '等待首次运行', type: 'info', title: '' };
  return { text: String(s.last_status), type: 'warning', title: s.last_message || '' };
}

onMounted(load);
</script>

<template>
  <div>
    <PageHeader title="工作台" sub="找标 · 读标 · 写标 · 管投标，一屏掌握今日重点">
      <el-button :loading="loading" @click="load"><el-icon><Refresh /></el-icon>刷新数据</el-button>
    </PageHeader>

    <div v-if="!data && loading" class="page-card"><div class="empty-box">加载中…</div></div>
    <div v-else-if="!data && err" class="page-card">
      <div class="empty-box">
        <b>加载失败</b>
        <div>{{ err }}</div>
        <div class="mt"><el-button @click="load">重试</el-button></div>
      </div>
    </div>

    <template v-else-if="data">
      <div v-if="showSetup" class="page-card mb-16">
        <div class="section-title" style="margin-top:0">
          <h3>开始使用（还剩 {{ remaining }} 步）</h3>
        </div>
        <div class="step-grid">
          <router-link v-for="s in steps" :key="s.t" class="step-card" :class="{ done: s.done }" :to="s.to">
            <b>{{ (s.done ? '✓ ' : '') + s.t }}</b>
            <span>{{ s.s }}</span>
          </router-link>
        </div>
        <div v-if="!data.llm_enabled" class="hint mt">
          AI 模型尚未配置：资格复核、招标文件解析与 AI 写标暂不可用{{ auth.can('admin') ? '，请前往「系统设置 → AI 模型」完成配置。' : '，请联系管理员配置。' }}
        </div>
      </div>

      <div class="kpi-grid">
        <router-link class="kpi-card" to="/notices">
          <div class="v mono">{{ data.matches_new }}</div>
          <div class="k">待处理的匹配标讯</div>
          <div class="s">未截止、尚未处理</div>
        </router-link>
        <router-link class="kpi-card" :to="{ path: '/notices', query: { all: '1' } }">
          <div class="v mono">{{ data.notices_today }}</div>
          <div class="k">今日新采集公告</div>
          <div class="s">近 7 天 {{ data.notices_7d }} 条</div>
        </router-link>
        <router-link class="kpi-card" to="/projects">
          <div class="v mono">{{ data.projects_active }}</div>
          <div class="k">准备中的投标</div>
          <div class="s">已投递待开标 {{ data.projects_submitted }} 个</div>
        </router-link>
        <router-link class="kpi-card" to="/projects">
          <div class="v mono">{{ fmtAmount(data.bond_outstanding) || '0' }}</div>
          <div class="k">在途保证金</div>
          <div class="s">已缴纳未退还</div>
        </router-link>
      </div>

      <div class="grid-2 mt">
        <div class="page-card">
          <div class="section-title" style="margin-top:0">
            <h3>今日推荐</h3>
            <router-link to="/notices">全部标讯</router-link>
          </div>
          <div v-if="data.top_matches && data.top_matches.length">
            <div v-for="m in data.top_matches" :key="(m.match_id || '') + '-' + m.id" class="notice-row" @click="openNotice(m.id)">
              <DeadlineSeal :deadline="m.deadline" />
              <div class="grow" style="min-width:0">
                <div class="notice-title">{{ m.title }}</div>
                <div class="notice-meta">
                  <span v-if="m.short_name || m.company_name">{{ m.short_name || m.company_name }}</span>
                  <span v-if="m.region">{{ m.region }}</span>
                  <span v-if="m.budget">预算 {{ fmtAmount(m.budget) }}</span>
                </div>
              </div>
              <div class="rec-side">
                <div class="score-num">{{ scoreText(m) }}<small> 分</small></div>
                <div class="rec-level"><LevelTag :level="m.level" /></div>
              </div>
            </div>
          </div>
          <div v-else class="empty-box">
            <b>还没有推荐</b>
            <div>设置订阅关键词后，系统每天按时采集并推荐</div>
            <div class="mt"><el-button type="primary" plain @click="router.push('/subscriptions')">去设置订阅</el-button></div>
          </div>
        </div>

        <div class="stack">
          <div class="page-card">
            <div class="section-title" style="margin-top:0">
              <h3>近期节点</h3>
            </div>
            <el-table v-if="data.upcoming && data.upcoming.length" :data="data.upcoming" size="small">
              <el-table-column label="时间" width="96">
                <template #default="{ row }"><span class="nowrap mono">{{ String(row.when || '').slice(5, 16) }}</span></template>
              </el-table-column>
              <el-table-column prop="what" label="事项" min-width="110" show-overflow-tooltip />
              <el-table-column label="项目" min-width="120">
                <template #default="{ row }">
                  <router-link :to="'/projects/' + row.project_id" :title="row.project">{{ short(row.project, 22) }}</router-link>
                </template>
              </el-table-column>
            </el-table>
            <div v-else class="empty-box">10 天内没有节点</div>
          </div>

          <div class="page-card">
            <div class="section-title" style="margin-top:0">
              <h3>即将到期的证书</h3>
            </div>
            <el-table v-if="data.expiring && data.expiring.length" :data="data.expiring" size="small">
              <el-table-column prop="name" label="证书" min-width="110" show-overflow-tooltip />
              <el-table-column prop="company_name" label="主体" min-width="100" show-overflow-tooltip />
              <el-table-column label="有效期至" width="110">
                <template #default="{ row }">
                  <el-tag :type="isPast(row.valid_to) ? 'danger' : 'warning'" size="small">{{ row.valid_to }}</el-tag>
                </template>
              </el-table-column>
            </el-table>
            <div v-else class="empty-box">60 天内没有到期的证书</div>
          </div>

          <div class="page-card">
            <div class="section-title" style="margin-top:0">
              <h3>采集状态</h3>
              <router-link v-if="auth.can('manager', 'sales')" to="/sources">管理</router-link>
            </div>
            <el-table v-if="data.sources && data.sources.length" :data="data.sources" size="small">
              <el-table-column prop="name" label="来源" min-width="110" show-overflow-tooltip />
              <el-table-column label="状态" min-width="120">
                <template #default="{ row }">
                  <el-tag :type="sourceState(row).type" :title="sourceState(row).title" size="small">{{ sourceState(row).text }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="上次运行" width="110">
                <template #default="{ row }"><span class="nowrap mono">{{ row.last_run_at ? String(row.last_run_at).slice(5, 16) : '—' }}</span></template>
              </el-table-column>
            </el-table>
            <div v-else class="empty-box">还没有采集来源</div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.rec-side { flex: none; text-align: right; }
.rec-level { margin-top: 4px; }
</style>
