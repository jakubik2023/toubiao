<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { del, errorMessage, get, post, put, qs } from '@/api/http';
import { fmtMd, nowStr, short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import { useJobsStore } from '@/stores/jobs';

const auth = useAuthStore();
const jobs = useJobsStore();
const route = useRoute();
const router = useRouter();

const TYPE_FALLBACK: Record<string, string> = {
  ccgp_list: '中国政府采购网·栏目列表',
  ccgp_search: '中国政府采购网·关键词搜索（低频）',
  ggzy: '全国公共资源交易平台（实验性）',
  custom_list: '自定义列表页（省市交易中心/企业采购平台）',
};
const TYPE_DESCRIPTIONS: Record<string, string> = {
  ccgp_list: '按栏目增量采集中央/地方公告（招标、磋商、更正、中标、成交）。',
  ccgp_search: '按启用订阅的关键词搜索中国政府采购网（低频）。',
  ggzy: '全国公共资源交易平台（实验性）。',
  custom_list: '自定义列表页',
};

const allowed = computed(() => auth.can('admin'));
const isEdit = computed(() => !!route.params.id);
const sourceId = computed(() => Number(route.params.id));
const canRun = computed(() => auth.can('manager', 'sales'));

const loading = ref(false);
const loaded = ref(false);
const loadError = ref('');
const notFound = ref(false);
const meta = ref<any>({});
const allSources = ref<any[]>([]);
const source = ref<any>(null);

const form = reactive({
  name: '',
  description: '',
  enabled: true,
  type: 'custom_list',
});
const config = reactive<Record<string, any>>({});

const saving = ref(false);
const deleting = ref(false);
const running = ref(false);
const resuming = ref(false);
const testing = ref(false);
const testResult = ref<any>(null);
const testError = ref('');

const runs = ref<any[]>([]);
const runsLoading = ref(false);
const runsLoaded = ref(false);
const runsError = ref('');

const pageTitle = computed(() => isEdit.value ? '来源设置：' + (source.value?.name || '') : '添加自定义来源');
const typeLabel = computed(() => source.value?.type_name || meta.value?.types?.[form.type] || TYPE_FALLBACK[form.type] || form.type);
const typeOptions = computed(() => {
  const types = meta.value?.types && Object.keys(meta.value.types).length ? meta.value.types : TYPE_FALLBACK;
  return Object.keys(types).map((k: string) => ({ value: k, label: types[k] }));
});
const channels = computed(() => {
  const ch = meta.value?.ccgp_channels || {};
  return Object.keys(ch).map((k: string) => ({ key: k, label: ch[k]?.label || k, verified: !!ch[k]?.verified }));
});
const paused = computed(() => !!source.value?.paused_until && String(source.value.paused_until).slice(0, 16) > nowStr());
const firstDetailFields = computed<{ key: string; val: any }[]>(() => {
  const fields = testResult.value?.first_detail?.fields;
  if (!fields || typeof fields !== 'object') return [];
  return Object.keys(fields).map((key: string) => ({ key, val: fields[key] }));
});
const testItems = computed<any[]>(() => Array.isArray(testResult.value?.items) ? testResult.value.items : []);

function numOr(v: any, d: number) {
  const n = Number(v);
  return v !== null && v !== undefined && v !== '' && Number.isFinite(n) ? n : d;
}

function toObj(v: any) {
  if (v && typeof v === 'object') return v;
  if (typeof v === 'string') {
    try { return JSON.parse(v); } catch { return {}; }
  }
  return {};
}

function defaultChannels(): string[] {
  const ch = meta.value?.ccgp_channels || {};
  const keys = Object.keys(ch);
  const verified = keys.filter((k: string) => ch[k]?.verified === true);
  return verified.length ? verified : keys;
}

function defaultConfig(type: string, saved?: any): Record<string, any> {
  const hasSaved = !!saved && typeof saved === 'object';
  const c: any = hasSaved ? saved : {};
  if (type === 'ccgp_list') {
    return {
      channels: Array.isArray(c.channels) ? [...c.channels] : (hasSaved ? [] : defaultChannels()),
      max_pages: numOr(c.max_pages, 25),
      lookback_days: numOr(c.lookback_days, 3),
      interval: numOr(c.interval, 4),
      max_details: numOr(c.max_details, 300),
    };
  }
  if (type === 'ccgp_search') {
    return {
      days: numOr(c.days, 2),
      pages: numOr(c.pages, 1),
      max_keywords: numOr(c.max_keywords, 6),
      interval: numOr(c.interval, 40),
      bid_type: c.bid_type !== null && c.bid_type !== undefined && String(c.bid_type) !== '' ? String(c.bid_type) : '1',
    };
  }
  if (type === 'ggzy') {
    return {
      classify: Array.isArray(c.classify) ? c.classify.join(',') : (c.classify !== null && c.classify !== undefined && String(c.classify) !== '' ? String(c.classify) : '02,01'),
      max_pages: numOr(c.max_pages, 2),
      interval: numOr(c.interval, 30),
      keyword: c.keyword || '',
    };
  }
  if (type === 'custom_list') {
    return {
      list_url: c.list_url || '',
      pages: numOr(c.pages, 1),
      interval: numOr(c.interval, 5),
      item_selector: c.item_selector || '',
      link_pattern: c.link_pattern || '',
      region: c.region || '',
    };
  }
  return { ...c };
}

function applyTypeConfig(type: string, saved?: any) {
  const next = defaultConfig(type, saved);
  Object.keys(config).forEach(k => delete config[k]);
  Object.assign(config, next);
}

function onTypeChange(t: string) {
  const defaults = Object.values(TYPE_DESCRIPTIONS);
  if (!form.description || defaults.includes(form.description)) form.description = TYPE_DESCRIPTIONS[t] || '';
  applyTypeConfig(t);
  testResult.value = null;
  testError.value = '';
}

function collectConfig(): Record<string, any> {
  const c: any = config;
  if (form.type === 'ccgp_list') {
    return {
      channels: Array.isArray(c.channels) ? [...c.channels] : [],
      max_pages: Number(c.max_pages) || 25,
      lookback_days: Number(c.lookback_days) || 3,
      interval: Math.max(2, Number(c.interval) || 4),
      max_details: Number(c.max_details) || 300,
    };
  }
  if (form.type === 'ccgp_search') {
    return {
      days: Number(c.days) || 2,
      pages: Number(c.pages) || 1,
      max_keywords: Number(c.max_keywords) || 6,
      interval: Math.max(20, Number(c.interval) || 40),
      bid_type: c.bid_type !== null && c.bid_type !== undefined && String(c.bid_type) !== '' ? String(c.bid_type) : '1',
    };
  }
  if (form.type === 'ggzy') {
    return {
      classify: String(c.classify || '02,01').split(',').filter((x: string) => !!x),
      max_pages: Number(c.max_pages) || 2,
      interval: Math.max(15, Number(c.interval) || 30),
      keyword: String(c.keyword || ''),
    };
  }
  if (form.type === 'custom_list') {
    return {
      list_url: String(c.list_url || '').trim(),
      pages: Number(c.pages) || 1,
      interval: Math.max(2, Number(c.interval) || 5),
      item_selector: String(c.item_selector || '').trim(),
      link_pattern: String(c.link_pattern || '').trim(),
      region: String(c.region || '').trim(),
    };
  }
  return { ...c };
}

function validate(): string {
  if (!String(form.name || '').trim()) return '请填写来源名称';
  if (form.type === 'custom_list') {
    const url = String(config.list_url || '').trim();
    if (!url) return '请填写列表页地址（http/https）';
    if (!/^https?:\/\//.test(url)) return '请填写列表页地址（http/https）';
  }
  return '';
}

async function loadRuns() {
  if (!isEdit.value || !source.value) return;
  runsLoading.value = true;
  runsError.value = '';
  try {
    const rows = await get<any[]>('/api/crawl/runs' + qs({ source_id: sourceId.value, limit: 20 }), { quiet: true });
    runs.value = Array.isArray(rows) ? rows : [];
    runsLoaded.value = true;
  } catch (e) {
    runsError.value = errorMessage(e);
    runs.value = [];
  } finally {
    runsLoading.value = false;
  }
}

async function loadAll() {
  loading.value = true;
  loadError.value = '';
  notFound.value = false;
  try {
    const d = await get('/api/sources', { quiet: true });
    meta.value = d || {};
    allSources.value = Array.isArray(d?.sources) ? d.sources : [];
    if (isEdit.value) {
      const found = allSources.value.find((s: any) => String(s.id) === String(route.params.id));
      if (!found) {
        notFound.value = true;
        source.value = null;
        loaded.value = true;
        return;
      }
      source.value = found;
      form.name = found.name || '';
      form.description = found.description || '';
      form.enabled = !!found.enabled;
      form.type = found.type || 'custom_list';
      applyTypeConfig(form.type, toObj(found.config));
      await loadRuns();
    } else {
      source.value = null;
      form.name = '';
      form.type = 'custom_list';
      form.description = TYPE_DESCRIPTIONS.custom_list;
      form.enabled = true;
      applyTypeConfig(form.type);
    }
    loaded.value = true;
  } catch (e) {
    loadError.value = errorMessage(e);
  } finally {
    loading.value = false;
  }
}

async function save() {
  if (saving.value) return;
  const msg = validate();
  if (msg) { ElMessage.warning(msg); return; }
  saving.value = true;
  try {
    const payload: any = {
      name: String(form.name || '').trim(),
      description: form.description || '',
      enabled: form.enabled ? 1 : 0,
      config: collectConfig(),
    };
    if (isEdit.value) {
      await put('/api/sources/' + sourceId.value, payload);
    } else {
      await post('/api/sources', { ...payload, type: form.type });
    }
    ElMessage.success('已保存');
    router.push('/sources');
  } catch {
    // 错误已由请求层提示
  } finally {
    saving.value = false;
  }
}

async function removeSource() {
  if (!source.value || deleting.value) return;
  try {
    await ElMessageBox.confirm(
      '删除来源「' + source.value.name + '」？已采集的公告会保留。',
      '删除来源',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    );
  } catch {
    return;
  }
  deleting.value = true;
  try {
    await del('/api/sources/' + sourceId.value);
    ElMessage.success('已删除');
    router.push('/sources');
  } catch {
    // 错误已由请求层提示
  } finally {
    deleting.value = false;
  }
}

async function runSourceNow() {
  if (!source.value || running.value) return;
  running.value = true;
  try {
    const job = await jobs.run('采集：' + source.value.name, () => post('/api/sources/' + sourceId.value + '/run'));
    const r = job?.result || {};
    ElMessage.success(r.message || r.skipped || '完成');
  } catch {
    // 错误已由请求层或任务层提示
  } finally {
    running.value = false;
    await loadRuns();
  }
}

async function resumeSource() {
  if (!source.value || resuming.value) return;
  resuming.value = true;
  try {
    await put('/api/sources/' + sourceId.value, { resume: true });
    ElMessage.success('已解除暂停');
    if (source.value) source.value.paused_until = null;
  } catch {
    // 错误已由请求层提示
  } finally {
    resuming.value = false;
  }
}

async function testCustom() {
  if (testing.value) return;
  testing.value = true;
  testError.value = '';
  testResult.value = null;
  try {
    const r = await post('/api/sources/test', { config: collectConfig() }, { quiet: true });
    testResult.value = r || { count: 0, items: [] };
  } catch (e) {
    const msg = errorMessage(e);
    testError.value = msg;
    ElMessage.error(msg);
  } finally {
    testing.value = false;
  }
}

function runStatusType(st: any): 'success' | 'primary' | 'danger' | 'info' {
  if (st === 'ok') return 'success';
  if (st === 'running') return 'primary';
  if (!st) return 'info';
  return 'danger';
}

function firstLine(msg: any) {
  return String(msg || '').split('\n')[0];
}

onMounted(() => {
  if (!allowed.value) return;
  loadAll();
});
</script>

<template>
  <div>
    <template v-if="!allowed">
      <PageHeader title="来源设置" />
      <div class="empty-box">
        <b>只有管理员可以修改采集来源</b>
      </div>
    </template>

    <template v-else>
      <PageHeader :title="pageTitle" :sub="isEdit ? '修改采集来源的名称、配置与启用状态' : '填写来源信息与采集配置，保存后生效'">
        <el-button @click="router.push('/sources')">返回列表</el-button>
        <el-button v-if="isEdit && source && canRun" :loading="running" @click="runSourceNow">立即运行</el-button>
      </PageHeader>

      <div v-if="loadError" class="page-card">
        <el-alert type="error" :closable="false" show-icon :title="'加载采集来源失败：' + loadError" class="mb" />
        <el-button :loading="loading" @click="loadAll">重试</el-button>
      </div>

      <div v-else-if="notFound" class="page-card">
        <el-alert type="error" :closable="false" show-icon title="来源不存在或已被删除" class="mb" />
        <el-button @click="router.push('/sources')">返回列表</el-button>
      </div>

      <div v-else-if="loading && !loaded" v-loading="true" class="page-card" style="min-height: 140px"></div>

      <template v-else-if="loaded">
        <div v-if="isEdit && paused" class="page-card mb-16 paused-box">
          <div>
            <b>该来源已暂停采集</b>
            <div class="small muted">暂停至 {{ fmtMd(source?.paused_until) }}。系统遇到「访问过于频繁」或验证码时会自动暂停，不会识别或绕过验证码。</div>
          </div>
          <el-button type="warning" :loading="resuming" @click="resumeSource">解除暂停</el-button>
        </div>

        <div class="page-card">
          <div class="section-title">基本信息</div>
          <el-form label-position="top" @submit.prevent>
            <div class="grid-2">
              <el-form-item label="来源名称" required>
                <el-input v-model="form.name" placeholder="如：云南省公共资源交易中心·政府采购" maxlength="100" />
              </el-form-item>
              <el-form-item label="来源类型">
                <el-select v-if="!isEdit" v-model="form.type" style="width: 100%" @change="onTypeChange">
                  <el-option v-for="t in typeOptions" :key="t.value" :label="t.label" :value="t.value" />
                </el-select>
                <div v-else class="flex" style="align-items: center; gap: 8px; flex-wrap: wrap">
                  <el-tag effect="plain">{{ typeLabel }}</el-tag>
                  <span class="hint">来源类型创建后不可修改</span>
                </div>
              </el-form-item>
            </div>
            <el-form-item label="说明">
              <el-input v-model="form.description" placeholder="可选，便于识别该来源" />
            </el-form-item>
            <el-form-item label="状态">
              <el-switch v-model="form.enabled" active-text="启用此来源" inactive-text="停用" />
            </el-form-item>
          </el-form>
        </div>

        <div class="page-card mt-16">
          <div class="section-title">采集配置</div>
          <el-form label-position="top" @submit.prevent>
            <template v-if="form.type === 'ccgp_list'">
              <el-form-item label="采集栏目">
                <el-checkbox-group v-model="config.channels" class="channel-grid">
                  <el-checkbox v-for="c in channels" :key="c.key" :value="c.key" class="channel-item">
                    {{ c.label }}<span v-if="!c.verified" class="muted">（未实测）</span>
                  </el-checkbox>
                </el-checkbox-group>
                <div class="hint">未勾选任何栏目时，将按系统默认栏目采集。</div>
              </el-form-item>
              <div class="grid-2">
                <el-form-item label="每个栏目最多翻页（每页 20 条，站点最多 25 页）">
                  <el-input-number v-model="config.max_pages" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="只采集最近几天的公告">
                  <el-input-number v-model="config.lookback_days" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="请求间隔（秒，建议 ≥ 3）">
                  <el-input-number v-model="config.interval" :min="2" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="单次最多抓取详情数">
                  <el-input-number v-model="config.max_details" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
              </div>
            </template>

            <template v-else-if="form.type === 'ccgp_search'">
              <div class="grid-2">
                <el-form-item label="搜索最近几天">
                  <el-input-number v-model="config.days" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="每个关键词取几页（每页 20 条）">
                  <el-input-number v-model="config.pages" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="每次最多搜索几个关键词">
                  <el-input-number v-model="config.max_keywords" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="请求间隔（秒，最少 20，建议 40）">
                  <el-input-number v-model="config.interval" :min="20" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
              </div>
              <div class="hint">关键词取自所有启用订阅的「包含关键词」。该站搜索限频很严，请保持低频。</div>
            </template>

            <template v-else-if="form.type === 'ggzy'">
              <div class="grid-2">
                <el-form-item label="业务类型">
                  <el-select v-model="config.classify" style="width: 100%">
                    <el-option label="政府采购 + 工程建设" value="02,01" />
                    <el-option label="仅政府采购" value="02" />
                    <el-option label="仅工程建设" value="01" />
                  </el-select>
                </el-form-item>
                <el-form-item label="每类最多翻页">
                  <el-input-number v-model="config.max_pages" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="请求间隔（秒，最少 15）">
                  <el-input-number v-model="config.interval" :min="15" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="关键词（可选）">
                  <el-input v-model="config.keyword" placeholder="可选" />
                </el-form-item>
              </div>
              <div class="hint">实验性来源：该平台限频严格，可能要求图形验证码；遇到会自动暂停。</div>
            </template>

            <template v-else>
              <div class="hint mb-16">适合省市公共资源交易中心、高校/医院/国企的采购公告栏目。只填列表页地址也可以，系统会自动识别标题里含「公告/招标/采购/中标」的链接；先点「测试」看效果再保存。</div>
              <el-form-item label="公告列表页地址" required>
                <el-input v-model="config.list_url" placeholder="https://example.gov.cn/col/col123/index.html" />
                <div class="hint">翻页时用 {page} 表示页码，如 https://example.gov.cn/list_{page}.html</div>
              </el-form-item>
              <div class="grid-2">
                <el-form-item label="翻几页">
                  <el-input-number v-model="config.pages" :min="1" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
                <el-form-item label="请求间隔（秒）">
                  <el-input-number v-model="config.interval" :min="2" :precision="0" controls-position="right" style="width: 100%" />
                </el-form-item>
              </div>
              <el-form-item label="列表项 CSS 选择器（可留空自动识别）">
                <el-input v-model="config.item_selector" placeholder="如 ul.news-list li" />
              </el-form-item>
              <el-form-item label="详情链接需匹配的正则（可留空）">
                <el-input v-model="config.link_pattern" placeholder="如 /jyxx/.*\.html" />
              </el-form-item>
              <el-form-item label="默认地区（列表页没有地区时使用）">
                <el-input v-model="config.region" placeholder="如：云南" />
              </el-form-item>
              <div class="rule-example mt-16">
                <div class="small muted mb">解析规则示例</div>
                <pre class="log-pre">列表页地址：https://example.gov.cn/list_{page}.html
列表项 CSS 选择器：ul.news-list li
详情链接正则：/jyxx/.*\.html
默认地区：云南（可选）</pre>
              </div>
            </template>
          </el-form>

          <div v-if="form.type === 'custom_list' && (testing || testError || testResult)" class="test-result mt-16">
            <div v-if="testing" class="hint">正在抓取测试…</div>
            <el-alert v-else-if="testError" type="error" :closable="false" show-icon :title="testError" />
            <template v-else-if="testResult">
              <div class="section-title" style="margin-top: 0">解析到 {{ testResult.count ?? 0 }} 条：</div>
              <el-table v-if="testItems.length" :data="testItems" size="small" style="width: 100%" class="mb">
                <el-table-column prop="title" label="标题" min-width="260" show-overflow-tooltip />
                <el-table-column prop="publish_time" label="日期" width="150" />
                <el-table-column prop="notice_type" label="类型" width="100" />
              </el-table>
              <div v-else class="hint">没有解析到公告，请检查列表页地址或解析规则。</div>
              <details v-if="testResult.first_detail" open class="detail-preview mt-16">
                <summary class="small">第一条详情解析效果</summary>
                <dl v-if="firstDetailFields.length" class="kv">
                  <template v-for="f in firstDetailFields" :key="f.key">
                    <dt>{{ f.key }}</dt>
                    <dd>{{ short(String(f.val ?? ''), 120) }}</dd>
                  </template>
                </dl>
                <pre v-if="testResult.first_detail.text_preview" class="text-pre small muted">{{ testResult.first_detail.text_preview }}</pre>
              </details>
            </template>
          </div>
        </div>

        <div v-if="isEdit && source" v-loading="runsLoading" class="page-card mt-16">
          <div class="flex-between mb-16">
            <div class="section-title" style="margin: 0">最近运行记录（本来源）</div>
            <el-button :loading="runsLoading" @click="loadRuns">刷新</el-button>
          </div>
          <el-alert v-if="runsError" type="error" :closable="false" show-icon :title="'加载运行记录失败：' + runsError" class="mb" />
          <el-table v-if="runs.length" :data="runs" style="width: 100%">
            <el-table-column label="开始" width="120">
              <template #default="{ row }"><span class="nowrap">{{ fmtMd(row.started_at) }}</span></template>
            </el-table-column>
            <el-table-column label="结果" width="105">
              <template #default="{ row }">
                <el-tag size="small" :type="runStatusType(row.status)">{{ row.status || '—' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="列表 / 新增 / 详情" width="150">
              <template #default="{ row }">
                <span class="nowrap">{{ row.list_count ?? 0 }} / {{ row.new_count ?? 0 }} / {{ row.detail_count ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column label="请求数" width="85">
              <template #default="{ row }">{{ row.request_count ?? 0 }}</template>
            </el-table-column>
            <el-table-column label="日志" min-width="240">
              <template #default="{ row }">
                <details v-if="row.message" class="run-log">
                  <summary class="small">{{ short(firstLine(row.message), 40) }}</summary>
                  <pre class="log-pre">{{ row.message }}</pre>
                </details>
                <span v-else class="small muted">—</span>
              </template>
            </el-table-column>
          </el-table>
          <div v-else-if="runsLoaded && !runsError" class="empty-box">
            <b>还没有运行记录</b>
          </div>
        </div>

        <div class="page-card mt-16 form-footer">
          <div class="footer-left">
            <el-button v-if="isEdit" type="danger" plain :loading="deleting" @click="removeSource">删除来源</el-button>
            <el-button v-if="form.type === 'custom_list'" :loading="testing" @click="testCustom">{{ testing ? '测试中…' : '测试' }}</el-button>
          </div>
          <div class="footer-right">
            <el-button @click="router.push('/sources')">取消</el-button>
            <el-button type="primary" :loading="saving" @click="save">保存</el-button>
          </div>
        </div>
      </template>
    </template>
  </div>
</template>

<style scoped>
.paused-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.channel-grid {
  display: flex;
  flex-wrap: wrap;
  width: 100%;
}
.channel-item {
  width: 48%;
  margin-right: 0;
}
.channel-item :deep(.el-checkbox__label) {
  white-space: normal;
}
.rule-example .log-pre {
  margin-top: 0;
}
.form-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.footer-left, .footer-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.footer-left .el-button + .el-button, .footer-right .el-button + .el-button {
  margin-left: 0;
}
.kv {
  display: grid;
  grid-template-columns: 120px 1fr;
  gap: 6px 12px;
  margin: 10px 0;
}
.kv dt {
  color: var(--tg-text-4);
}
.kv dd {
  margin: 0;
  word-break: break-word;
}
.log-pre {
  margin: 6px 0 0;
  padding: 8px 10px;
  max-height: 240px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--tg-fill);
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--tg-text-3);
}
.text-pre {
  margin: 10px 0 0;
  padding: 10px;
  max-height: 260px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--tg-fill);
  border-radius: 4px;
  line-height: 1.6;
}
.run-log summary {
  cursor: pointer;
  color: var(--tg-text-2);
}
.test-result {
  border-top: 1px solid var(--tg-divider);
  padding-top: 16px;
}
</style>
