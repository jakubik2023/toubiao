<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { errorMessage, get, post, put } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const loading = ref(false);
const saving = ref(false);
const digestLoading = ref(false);
const error = ref('');
const loaded = ref(false);
const nextRuns = ref<Record<string, any>>({});
const digestVisible = ref(false);
const digestText = ref('');

const KEYS = [
  'crawl_enabled', 'crawl_hours', 'crawl_detail_policy', 'crawl_lookback_days',
  'crawl_keep_days', 'crawl_respect_robots', 'crawl_user_agent', 'digest_time',
  'reminder_time', 'remind_days', 'expire_warn_days', 'digest_top_n', 'system_name',
] as const;

const form = reactive<any>({
  crawl_enabled: true,
  crawl_hours: '',
  crawl_detail_policy: 'matched',
  crawl_lookback_days: 3,
  crawl_keep_days: 30,
  crawl_respect_robots: true,
  crawl_user_agent: '',
  digest_time: '08:30',
  reminder_time: '09:00',
  remind_days: '',
  expire_warn_days: 30,
  digest_top_n: 10,
  system_name: '',
});

function apply(d: any) {
  const s = d?.settings || {};
  for (const k of KEYS) {
    if (k in s) form[k] = s[k];
  }
  nextRuns.value = d?.next_runs || {};
  if ('llm_enabled' in (d || {})) auth.llmEnabled = !!d.llm_enabled;
}

async function load() {
  if (!auth.can()) return;
  loading.value = true;
  error.value = '';
  try {
    const d = await get('/api/settings', { quiet: true });
    apply(d);
    loaded.value = true;
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    loading.value = false;
  }
}

function validNumbers() {
  for (const k of ['crawl_lookback_days', 'crawl_keep_days', 'expire_warn_days', 'digest_top_n']) {
    const v = form[k];
    if (v === null || v === undefined || v === '' || !Number.isFinite(Number(v))) {
      ElMessage.warning('请填写有效的数值');
      return false;
    }
  }
  return true;
}

async function save() {
  if (!validNumbers()) return;
  saving.value = true;
  try {
    const d = await put('/api/settings', { ...form });
    apply(d);
    ElMessage.success('已保存');
  } catch {
    // 错误已由请求层提示
  } finally {
    saving.value = false;
  }
}

async function runDigest() {
  digestLoading.value = true;
  try {
    const r = await post('/api/digest/run', {});
    digestText.value = (r?.markdown || '') + '\n\n已生成提醒 ' + (r?.reminders ?? 0) + ' 条';
    digestVisible.value = true;
  } catch {
    // 错误已由请求层提示
  } finally {
    digestLoading.value = false;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader title="采集与提醒" sub="配置定时采集、详情抓取策略、早报与期限提醒，并可立即生成一份早报预览。">
    <el-button v-if="auth.can() && loaded" :loading="loading" @click="load">刷新</el-button>
  </PageHeader>

  <div v-if="!auth.can()" class="page-card">
    <div class="empty-box"><b>无权访问</b>只有管理员可以修改系统设置</div>
  </div>

  <template v-else>
    <div v-if="error" class="page-card mb-16">
      <el-alert type="error" :closable="false" show-icon :title="'加载失败：' + error" />
      <div class="mt"><el-button @click="load">重试</el-button></div>
    </div>

    <div v-if="loaded" class="page-card">
      <el-form label-position="top" @submit.prevent>
        <div class="section-title" style="margin-top:0"><h3>定时采集</h3></div>
        <el-form-item>
          <el-checkbox v-model="form.crawl_enabled">启用定时采集</el-checkbox>
        </el-form-item>
        <el-form-item label="每天哪些整点采集（逗号分隔）">
          <el-input v-model="form.crawl_hours" placeholder="如 8,10,14,16" />
          <div class="hint">政府采购网地方公开招标栏目更新很快，建议工作时间每 1~2 小时一次</div>
        </el-form-item>
        <div class="grid-2">
          <el-form-item label="详情抓取策略">
            <el-select v-model="form.crawl_detail_policy" style="width:100%">
              <el-option label="只抓标题命中订阅的（推荐，请求少）" value="matched" />
              <el-option label="全部抓取（更全，请求多）" value="all" />
              <el-option label="不抓详情" value="none" />
            </el-select>
          </el-form-item>
          <el-form-item label="采集最近几天">
            <el-input-number v-model="form.crawl_lookback_days" :min="1" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="未关注公告保留天数">
            <el-input-number v-model="form.crawl_keep_days" :min="0" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="form.crawl_respect_robots">遵守 robots.txt（建议保持开启）</el-checkbox>
          </el-form-item>
        </div>
        <el-form-item label="采集 User-Agent">
          <el-input v-model="form.crawl_user_agent" />
        </el-form-item>

        <div class="section-title"><h3>早报与提醒</h3></div>
        <div class="grid-2">
          <el-form-item label="每日早报时间">
            <el-input v-model="form.digest_time" placeholder="08:30" />
          </el-form-item>
          <el-form-item label="每日提醒时间">
            <el-input v-model="form.reminder_time" placeholder="09:00" />
          </el-form-item>
          <el-form-item label="节点提前提醒天数（逗号分隔）">
            <el-input v-model="form.remind_days" placeholder="如 7,3,1" />
          </el-form-item>
          <el-form-item label="证书到期提前提醒天数">
            <el-input-number v-model="form.expire_warn_days" :min="0" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="早报推荐条数">
            <el-input-number v-model="form.digest_top_n" :min="1" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="系统名称">
            <el-input v-model="form.system_name" />
          </el-form-item>
        </div>
      </el-form>

      <div class="hint mt">
        下次运行：采集 {{ nextRuns.crawl || '—' }}，早报 {{ nextRuns.digest || '—' }}，提醒 {{ nextRuns.reminders || '—' }}
      </div>

      <div class="actions-row">
        <el-button :loading="digestLoading" @click="runDigest">{{ digestLoading ? '生成中' : '立即生成早报' }}</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </div>
    </div>

    <div v-else-if="loading" class="page-card">
      <div class="empty-box">正在加载…</div>
    </div>
  </template>

  <el-dialog v-model="digestVisible" title="早报预览" width="760px">
    <pre class="pre-box">{{ digestText }}</pre>
    <template #footer>
      <el-button type="primary" @click="digestVisible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.actions-row {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
.pre-box {
  margin: 0;
  padding: 12px;
  max-height: 60vh;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--tg-fill);
  border-radius: 4px;
  font-size: 13px;
  line-height: 20px;
  color: var(--tg-text-2);
  font-family: inherit;
}
</style>
