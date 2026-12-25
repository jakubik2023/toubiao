<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import * as echarts from 'echarts';
import { get, qs } from '@/api/http';
import { fmtAmount } from '@/utils/format';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';

type ChartInstance = ReturnType<typeof echarts.init>;
const charts: Record<string, ChartInstance> = {};

const monthOptions = [
  { value: 3, label: '近 3 个月' },
  { value: 6, label: '近 6 个月' },
  { value: 12, label: '近 12 个月' },
];
const TREND_KEYS = [
  { key: 'notices', label: '采集', color: '#c6d3e3' },
  { key: 'matches', label: '匹配', color: '#8fa9c8' },
  { key: 'projects', label: '立项', color: '#2c5282' },
  { key: 'submitted', label: '投递', color: '#a8650d' },
  { key: 'won', label: '中标', color: '#2e7d4f' },
 ] as const;
const STATUS_NAMES: Record<string, string> = {
  evaluating: '待评估',
  preparing: '准备中',
  reviewing: '审核中',
  ready: '待投递',
  submitted: '已投递',
  opened: '已开标',
  won: '已中标',
  lost: '未中标',
  abandoned: '已放弃',
};
const STATUS_COLORS = ['#006FF7', '#4C97FA', '#21BF55', '#F4AB00', '#F53F3F', '#80B8FC', '#9092A3', '#B0B2BF', '#2484F8', '#005BD1'];

const cid = ref(0);
const months = ref(6);
const data = ref<any>(null);
const loading = ref(false);
const failed = ref(false);
let reqSeq = 0;

const trendEl = ref<HTMLDivElement | null>(null);
const statusEl = ref<HTMLDivElement | null>(null);
const regionEl = ref<HTMLDivElement | null>(null);
const competitorEl = ref<HTMLDivElement | null>(null);

const trendRows = computed<any[]>(() => data.value?.series || []);
const regionRows = computed<any[]>(() => data.value?.by_region || []);
const competitorRows = computed<any[]>(() => data.value?.competitors || []);
const statusRows = computed(() => (data.value?.by_status || []).map((r: any) => ({ name: statusName(r.status), n: Number(r.n) || 0 })));
const totalProjects = computed(() => (data.value?.by_status || []).reduce((a: number, b: any) => a + (Number(b.n) || 0), 0));

function statusName(status: any): string {
  const k = String(status || '');
  return STATUS_NAMES[k] || k || '未知';
}

function fmtTok(n: any): string {
  const v = +n || 0;
  return v >= 10000 ? (v / 10000).toFixed(1) + '万' : String(v);
}

function regionRate(row: any): string {
  const n = Number(row?.n) || 0;
  if (!n) return '—';
  return Math.round((Number(row?.won) || 0) / n * 100) + '%';
}

function trendOption(rows: any[]): any {
  const max = Math.max(1, ...rows.flatMap((s: any) => TREND_KEYS.map(k => Number(s[k.key]) || 0)));
  const lmax = Math.log10(max + 1);
  const byMonth: Record<string, any> = {};
  rows.forEach((s: any) => { byMonth[String(s.month)] = s; });
  return {
    color: TREND_KEYS.map(k => k.color),
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params: any) => {
        const arr = Array.isArray(params) ? params : [params];
        const month = String(arr[0]?.axisValue ?? '');
        const row = byMonth[month] || {};
        const lines: string[] = [month];
        TREND_KEYS.forEach(k => { lines.push(k.label + '：' + (Number(row[k.key]) || 0)); });
        lines.push('中标金额：' + (fmtAmount(row.won_amount) || '—'));
        return lines.join('<br/>');
      },
    },
    legend: { top: 0, textStyle: { color: '#64677A' } },
    grid: { left: 48, right: 16, top: 40, bottom: 28 },
    xAxis: {
      type: 'category',
      data: rows.map((s: any) => s.month),
      axisTick: { alignWithLabel: true },
      axisLine: { lineStyle: { color: '#DCDDE5' } },
      axisLabel: { color: '#64677A' },
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: lmax,
      splitNumber: 4,
      axisLabel: { color: '#9092A3', formatter: (v: number) => String(Math.round(Math.pow(10, v) - 1)) },
      splitLine: { lineStyle: { color: '#EEF1F5' } },
    },
    series: TREND_KEYS.map(k => ({
      name: k.label,
      type: 'bar',
      barMaxWidth: 16,
      itemStyle: { color: k.color, borderRadius: [1, 1, 0, 0] },
      data: rows.map((s: any) => Math.log10((Number(s[k.key]) || 0) + 1)),
    })),
  };
}

function statusOption(rows: any[]): any {
  return {
    color: STATUS_COLORS,
    tooltip: { trigger: 'item', formatter: '{b}：{c}（{d}%）' },
    legend: { type: 'scroll', bottom: 0, textStyle: { color: '#64677A' } },
    series: [{
      name: '立项状态',
      type: 'pie',
      radius: ['42%', '66%'],
      center: ['50%', '44%'],
      itemStyle: { borderColor: '#fff', borderWidth: 2 },
      label: { formatter: '{b}: {c}', color: '#414352' },
      data: rows.map((r: any) => ({ name: statusName(r.status), value: Number(r.n) || 0 })),
    }],
  };
}

function regionOption(rows: any[]): any {
  return {
    color: ['#006FF7', '#21BF55'],
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    legend: { top: 0, textStyle: { color: '#64677A' } },
    grid: { left: 8, right: 24, top: 32, bottom: 8, containLabel: true },
    xAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: '#EEF1F5' } },
      axisLabel: { color: '#9092A3' },
    },
    yAxis: {
      type: 'category',
      data: rows.map((r: any) => r.region || '未知'),
      inverse: true,
      axisTick: { show: false },
      axisLine: { lineStyle: { color: '#DCDDE5' } },
      axisLabel: { color: '#64677A' },
    },
    series: [
      {
        name: '立项',
        type: 'bar',
        barMaxWidth: 14,
        itemStyle: { color: '#006FF7', borderRadius: [0, 3, 3, 0] },
        data: rows.map((r: any) => Number(r.n) || 0),
      },
      {
        name: '中标',
        type: 'bar',
        barMaxWidth: 14,
        itemStyle: { color: '#21BF55', borderRadius: [0, 3, 3, 0] },
        data: rows.map((r: any) => Number(r.won) || 0),
      },
    ],
  };
}

function competitorOption(rows: any[]): any {
  return {
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    grid: { left: 8, right: 32, top: 12, bottom: 8, containLabel: true },
    xAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: '#EEF1F5' } },
      axisLabel: { color: '#9092A3' },
    },
    yAxis: {
      type: 'category',
      data: rows.map((r: any) => r.winner || '未知'),
      inverse: true,
      axisTick: { show: false },
      axisLine: { lineStyle: { color: '#DCDDE5' } },
      axisLabel: { color: '#64677A', width: 160, overflow: 'truncate' },
    },
    series: [{
      name: '次数',
      type: 'bar',
      barMaxWidth: 14,
      itemStyle: { color: '#4C97FA', borderRadius: [0, 3, 3, 0] },
      label: { show: true, position: 'right', color: '#64677A' },
      data: rows.map((r: any) => Number(r.n) || 0),
    }],
  };
}

function mountChart(key: string, el: HTMLElement | null, option: any) {
  const existing = charts[key];
  if (!el) {
    if (existing) { existing.dispose(); delete charts[key]; }
    return;
  }
  let inst = existing;
  if (!inst || inst.getDom() !== el) {
    if (inst) inst.dispose();
    inst = echarts.init(el);
    charts[key] = inst;
  }
  inst.setOption(option, true);
}

async function renderCharts() {
  if (!data.value) return;
  await nextTick();
  const d = data.value;
  const s = d.series || [];
  const st = d.by_status || [];
  const rg = d.by_region || [];
  const cp = d.competitors || [];
  mountChart('trend', s.length ? trendEl.value : null, trendOption(s));
  mountChart('status', st.length ? statusEl.value : null, statusOption(st));
  mountChart('region', rg.length ? regionEl.value : null, regionOption(rg));
  mountChart('competitor', cp.length ? competitorEl.value : null, competitorOption(cp));
}

async function load() {
  const my = ++reqSeq;
  loading.value = true;
  failed.value = false;
  try {
    const d = await get('/api/stats/overview' + qs({ months: months.value, company_id: cid.value }));
    if (my !== reqSeq) return;
    data.value = d;
    await renderCharts();
  } catch {
    if (my === reqSeq && !data.value) failed.value = true;
  } finally {
    if (my === reqSeq) loading.value = false;
  }
}

function resizeCharts() {
  Object.keys(charts).forEach(k => charts[k].resize());
}

watch([cid, months], () => { load(); });
onMounted(() => {
  window.addEventListener('resize', resizeCharts);
  load();
});
onUnmounted(() => {
  window.removeEventListener('resize', resizeCharts);
  Object.keys(charts).forEach(k => { charts[k].dispose(); delete charts[k]; });
});
</script>

<template>
  <div>
    <PageHeader title="数据看板" sub="采集 → 匹配 → 立项 → 投递 → 中标的转化分析">
      <el-button :loading="loading" @click="load"><el-icon><Refresh /></el-icon>刷新</el-button>
    </PageHeader>

    <div class="toolbar">
      <span>主体：</span>
      <CompanySelect v-model="cid" allow-all width="200px" />
      <span style="margin-left:8px">时间范围：</span>
      <el-select v-model="months" style="width:140px">
        <el-option v-for="o in monthOptions" :key="o.value" :value="o.value" :label="o.label" />
      </el-select>
      <span v-if="loading && data" class="hint">加载中…</span>
      <span class="spacer" />
      <span class="hint">AI 调用统计为全系统近 30 天数据，不随主体与时间范围变化</span>
    </div>

    <div v-if="!data && loading" class="page-card"><div class="empty-box">加载中…</div></div>
    <div v-else-if="!data" class="page-card">
      <div class="empty-box">
        <b>加载失败</b>
        <div class="mt"><el-button @click="load">重试</el-button></div>
      </div>
    </div>

    <template v-else>
      <div class="kpi-grid">
        <router-link class="kpi-card" to="/projects">
          <div class="v mono">{{ totalProjects }}</div>
          <div class="k">近 {{ months }} 个月立项</div>
          <div class="s">按项目创建时间统计</div>
        </router-link>
        <router-link class="kpi-card" to="/projects">
          <div class="v mono">{{ data.decided ? data.won + ' / ' + data.decided : '—' }}</div>
          <div class="k">中标 / 已出结果</div>
          <div class="s">已出结果项目 {{ data.decided || 0 }} 个</div>
        </router-link>
        <router-link class="kpi-card" to="/projects">
          <div class="v mono">{{ data.win_rate === null || data.win_rate === undefined ? '—' : Math.round(data.win_rate * 100) + '%' }}</div>
          <div class="k">中标率</div>
          <div class="s">按已出结果的项目计算</div>
        </router-link>
        <router-link class="kpi-card" to="/settings/llm">
          <div class="v mono">{{ data.ai_usage_30d ? (data.ai_usage_30d.calls || 0) : 0 }}</div>
          <div class="k">近 30 天 AI 调用次数</div>
          <div class="s">输入 {{ fmtTok(data.ai_usage_30d ? data.ai_usage_30d.pt : 0) }}，输出 {{ fmtTok(data.ai_usage_30d ? data.ai_usage_30d.ct : 0) }} tokens</div>
        </router-link>
      </div>

      <div class="page-card mt">
        <div class="section-title" style="margin-top:0">
          <h3>每月漏斗：采集 → 匹配 → 立项 → 投递 → 中标</h3>
          <span class="hint">纵轴为对数刻度；悬停查看具体数字</span>
        </div>
        <div v-if="trendRows.length" ref="trendEl" style="width:100%;height:300px"></div>
        <div v-else class="empty-box">暂无数据</div>
        <el-collapse v-if="trendRows.length" class="mt">
          <el-collapse-item title="查看数据表" name="trend">
            <el-table :data="trendRows" size="small" style="width:100%">
              <el-table-column prop="month" label="月份" width="90" />
              <el-table-column prop="notices" label="采集" align="right" />
              <el-table-column prop="matches" label="匹配" align="right" />
              <el-table-column prop="projects" label="立项" align="right" />
              <el-table-column prop="submitted" label="投递" align="right" />
              <el-table-column prop="won" label="中标" align="right" />
              <el-table-column label="中标金额" align="right">
                <template #default="{ row }">{{ fmtAmount(row.won_amount) || '—' }}</template>
              </el-table-column>
            </el-table>
          </el-collapse-item>
        </el-collapse>
      </div>

      <div class="grid-2 mt">
        <div class="page-card">
          <div class="section-title" style="margin-top:0">
            <h3>按状态分布</h3>
          </div>
          <div v-if="statusRows.length" ref="statusEl" style="width:100%;height:300px"></div>
          <div v-else class="empty-box">暂无数据</div>
          <el-collapse v-if="statusRows.length">
            <el-collapse-item title="查看数据表" name="status">
              <el-table :data="statusRows" size="small">
                <el-table-column prop="name" label="状态" />
                <el-table-column prop="n" label="立项数" align="right" width="100" />
              </el-table>
            </el-collapse-item>
          </el-collapse>
        </div>
        <div class="page-card">
          <div class="section-title" style="margin-top:0">
            <h3>按地区</h3>
          </div>
          <div v-if="regionRows.length" ref="regionEl" style="width:100%;height:300px"></div>
          <div v-else class="empty-box">暂无数据</div>
          <el-table v-if="regionRows.length" :data="regionRows" size="small" class="mt">
            <el-table-column prop="region" label="地区" />
            <el-table-column prop="n" label="立项" align="right" width="72" />
            <el-table-column prop="won" label="中标" align="right" width="72" />
            <el-table-column label="中标率" align="right" width="84">
              <template #default="{ row }">{{ regionRate(row) }}</template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <div class="page-card mt">
        <div class="section-title" style="margin-top:0">
          <h3>常见竞争对手（我方未中标时的中标人）</h3>
        </div>
        <div v-if="competitorRows.length" ref="competitorEl" style="width:100%;height:280px"></div>
        <div v-else class="empty-box">
          <b>暂无数据</b>
          <div class="small">登记未中标结果或系统自动关联中标公告后会出现</div>
        </div>
        <el-table v-if="competitorRows.length" :data="competitorRows" size="small" class="mt">
          <el-table-column prop="winner" label="中标人" />
          <el-table-column prop="n" label="次数" align="right" width="100" />
        </el-table>
      </div>
    </template>
  </div>
</template>
