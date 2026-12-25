<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { errorMessage, get, post, put } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const loading = ref(false);
const saving = ref(false);
const testing = ref(false);
const error = ref('');
const loaded = ref(false);
const presets = ref<Record<string, any>>({});
const llmEnabled = ref(false);
const testResult = ref('');
const testError = ref('');
const testOk = ref(false);

const KEYS = [
  'llm_preset', 'llm_provider', 'llm_base_url', 'llm_model', 'llm_api_key',
  'llm_temperature', 'llm_timeout', 'llm_max_tokens', 'ai_auto_check_top_n',
] as const;

const form = reactive<any>({
  llm_preset: '',
  llm_provider: 'none',
  llm_base_url: '',
  llm_model: '',
  llm_api_key: '',
  llm_temperature: 0.2,
  llm_timeout: 60,
  llm_max_tokens: 2000,
  ai_auto_check_top_n: 0,
});

const presetOptions = computed(() =>
  Object.entries(presets.value).map(([value, p]: any) => ({ value, label: p?.label || value })),
);

function apply(d: any) {
  const s = d?.settings || {};
  for (const k of KEYS) {
    if (k in s) form[k] = s[k];
  }
  presets.value = d?.presets || {};
  llmEnabled.value = !!d?.llm_enabled;
  auth.llmEnabled = llmEnabled.value;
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

function onPresetChange(k: string) {
  const p = presets.value[k];
  if (!p) return;
  form.llm_provider = p.provider;
  form.llm_base_url = p.base_url;
  form.llm_model = p.model;
}

function validNumbers() {
  for (const k of ['llm_temperature', 'llm_timeout', 'llm_max_tokens', 'ai_auto_check_top_n']) {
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

async function test() {
  testing.value = true;
  testResult.value = '';
  testError.value = '';
  testOk.value = false;
  const payload: any = {
    provider: form.llm_provider,
    base_url: form.llm_base_url,
    model: form.llm_model,
  };
  const key = String(form.llm_api_key || '');
  if (key && !key.includes('…') && key !== '已设置') payload.api_key = key;
  try {
    const r = await post('/api/settings/llm_test', payload, { quiet: true });
    testOk.value = true;
    testResult.value = '连接成功（' + r.seconds + ' 秒）：' + r.reply;
  } catch (e) {
    testOk.value = false;
    testError.value = errorMessage(e);
  } finally {
    testing.value = false;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader title="AI 模型" sub="配置大模型接口，用于资格复核、标讯解读、招标文件解析、方案起草与合规体检。">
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
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="AI 用于：资格比对复核、标讯大白话解读、招标文件深度解析、技术方案起草与改写、合规体检逐条核对。调用时会把招标文件内容和企业资料摘要发送给所选模型服务商。标书属于商业机密，建议选用国内合规的模型服务，或用 Ollama 私有化部署，数据不出内网。"
      />

      <div class="toolbar mt-16">
        <el-select v-model="form.llm_preset" placeholder="选择常用模型快速填写…" style="width:280px" @change="onPresetChange">
          <el-option label="选择常用模型快速填写…" value="" />
          <el-option v-for="o in presetOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-tag :type="llmEnabled ? 'success' : 'info'">{{ llmEnabled ? '已启用' : '未启用' }}</el-tag>
      </div>

      <el-form label-position="top" @submit.prevent>
        <div class="grid-2">
          <el-form-item label="接口类型">
            <el-select v-model="form.llm_provider" style="width:100%">
              <el-option label="不使用 AI" value="none" />
              <el-option label="OpenAI 兼容接口（DeepSeek/通义/豆包/智谱/Kimi/Ollama 等）" value="openai" />
              <el-option label="Anthropic Claude" value="anthropic" />
            </el-select>
          </el-form-item>
          <el-form-item label="模型名称">
            <el-input v-model="form.llm_model" />
          </el-form-item>
        </div>

        <el-form-item label="接口地址（Base URL）">
          <el-input v-model="form.llm_base_url" />
        </el-form-item>

        <el-form-item label="API Key">
          <el-input v-model="form.llm_api_key" type="password" show-password autocomplete="off" />
          <div class="hint">保存后只显示首尾几位；本地 Ollama 可留空</div>
        </el-form-item>

        <div class="grid-2">
          <el-form-item label="温度（0~1，越低越稳）">
            <el-input-number v-model="form.llm_temperature" :min="0" :max="1" :step="0.1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="超时（秒）">
            <el-input-number v-model="form.llm_timeout" :min="1" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="单次最大输出 tokens">
            <el-input-number v-model="form.llm_max_tokens" :min="1" :step="100" controls-position="right" style="width:100%" />
          </el-form-item>
          <el-form-item label="每次采集后自动 AI 复核资格的条数（0 关闭）">
            <el-input-number v-model="form.ai_auto_check_top_n" :min="0" :step="1" controls-position="right" style="width:100%" />
          </el-form-item>
        </div>
      </el-form>

      <div v-if="testResult || testError" class="test-result" :class="testOk ? 'ok' : 'bad'">
        {{ testOk ? testResult : testError }}
      </div>

      <div class="actions-row">
        <el-button :loading="testing" @click="test">{{ testing ? '测试中' : '测试连接' }}</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </div>
    </div>

    <div v-else-if="loading" class="page-card">
      <div class="empty-box">正在加载…</div>
    </div>
  </template>
</template>

<style scoped>
.test-result {
  margin-top: 4px;
  font-size: 13px;
  line-height: 20px;
  word-break: break-word;
}
.test-result.ok { color: var(--tg-success); }
.test-result.bad { color: var(--tg-danger); }
.actions-row {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
</style>
