<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { errorMessage, get, post, put } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

type ChannelKey = 'wecom' | 'dingtalk' | 'feishu';

const auth = useAuthStore();
const loading = ref(false);
const saving = ref(false);
const testing = ref(false);
const error = ref('');
const loaded = ref(false);
const testVisible = ref(false);
const testText = ref('');

const KEYS = [
  'notify_wecom_webhook', 'notify_dingtalk_webhook', 'notify_dingtalk_secret',
  'notify_feishu_webhook', 'notify_feishu_secret',
] as const;

const form = reactive<any>({
  notify_wecom_webhook: '',
  notify_dingtalk_webhook: '',
  notify_dingtalk_secret: '',
  notify_feishu_webhook: '',
  notify_feishu_secret: '',
});

const channelOn = reactive<Record<ChannelKey, boolean>>({ wecom: false, dingtalk: false, feishu: false });
const persistedOn = reactive<Record<ChannelKey, boolean>>({ wecom: false, dingtalk: false, feishu: false });

const CHANNELS: Record<ChannelKey, { webhook: string; secret?: string; label: string }> = {
  wecom: { webhook: 'notify_wecom_webhook', label: '企业微信' },
  dingtalk: { webhook: 'notify_dingtalk_webhook', secret: 'notify_dingtalk_secret', label: '钉钉' },
  feishu: { webhook: 'notify_feishu_webhook', secret: 'notify_feishu_secret', label: '飞书' },
};
const CHANNEL_KEYS: ChannelKey[] = ['wecom', 'dingtalk', 'feishu'];

function isMasked(v: string) {
  return v.includes('…') || v === '已设置';
}

function apply(d: any) {
  const s = d?.settings || {};
  for (const k of KEYS) {
    if (k in s) form[k] = s[k];
  }
  for (const key of CHANNEL_KEYS) {
    const on = String(form[CHANNELS[key].webhook] || '').trim() !== '';
    channelOn[key] = on;
    persistedOn[key] = on;
  }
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

async function toggleChannel(key: ChannelKey, val: boolean) {
  if (!val && persistedOn[key]) {
    try {
      await ElMessageBox.confirm(
        '关闭' + CHANNELS[key].label + '通道并保存后，会清除该通道已保存的 Webhook' + (CHANNELS[key].secret ? '与密钥' : '') + '。确定关闭吗？',
        '关闭推送通道',
        { type: 'warning', confirmButtonText: '关闭', cancelButtonText: '取消' },
      );
    } catch {
      return;
    }
  }
  channelOn[key] = val;
}

function checkWebhook(key: ChannelKey) {
  const v = String(form[CHANNELS[key].webhook] || '').trim();
  return v !== '';
}

async function save() {
  for (const key of CHANNEL_KEYS) {
    if (channelOn[key] && !checkWebhook(key)) {
      ElMessage.warning('请填写' + CHANNELS[key].label + '群机器人 Webhook，或关闭该通道');
      return;
    }
  }
  const payload: any = {};
  for (const key of CHANNEL_KEYS) {
    const ch = CHANNELS[key];
    if (channelOn[key]) {
      const raw = String(form[ch.webhook] ?? '');
      payload[ch.webhook] = isMasked(raw) ? raw : raw.trim();
      if (ch.secret) payload[ch.secret] = String(form[ch.secret] ?? '');
    } else {
      payload[ch.webhook] = '';
      if (ch.secret) payload[ch.secret] = '';
    }
  }
  saving.value = true;
  try {
    const d = await put('/api/settings', payload);
    apply(d);
    ElMessage.success('已保存');
  } catch {
    // 错误已由请求层提示
  } finally {
    saving.value = false;
  }
}

async function sendTest() {
  testing.value = true;
  try {
    const r = await post('/api/settings/notify_test', {});
    const results = Array.isArray(r?.results) ? r.results : [String(r?.results ?? '')];
    testText.value = results.join('\n');
    testVisible.value = true;
  } catch {
    // 错误已由请求层提示
  } finally {
    testing.value = false;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader title="群机器人推送" sub="配置企业微信、钉钉、飞书群机器人，推送新标讯、每日早报、截止节点与证书/CA 到期提醒。">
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
        title="配置后，系统会推送：新匹配到的标讯、每日早报、截止节点提醒、证书/CA 到期提醒。在群设置里添加「自定义机器人」即可拿到 Webhook 地址。钉钉若设置了关键词安全校验，请把关键词设为「标讯」。"
      />
      <p class="hint mt">关闭通道并保存会清除该通道已保存的 Webhook 与密钥；密钥保存后脱敏显示，不修改时保持原值。</p>

      <el-form label-position="top" @submit.prevent>
        <div class="channel-block">
          <div class="channel-head">
            <div class="flex">
              <h4>企业微信</h4>
              <el-tag :type="persistedOn.wecom ? 'success' : 'info'" size="small">{{ persistedOn.wecom ? '已配置' : '未配置' }}</el-tag>
            </div>
            <div class="flex">
              <span class="small muted">启用</span>
              <el-switch :model-value="channelOn.wecom" @update:model-value="toggleChannel('wecom', $event)" />
            </div>
          </div>
          <el-form-item label="企业微信群机器人 Webhook">
            <el-input v-model="form.notify_wecom_webhook" type="password" show-password autocomplete="off" :disabled="!channelOn.wecom" />
          </el-form-item>
        </div>

        <div class="channel-block">
          <div class="channel-head">
            <div class="flex">
              <h4>钉钉</h4>
              <el-tag :type="persistedOn.dingtalk ? 'success' : 'info'" size="small">{{ persistedOn.dingtalk ? '已配置' : '未配置' }}</el-tag>
            </div>
            <div class="flex">
              <span class="small muted">启用</span>
              <el-switch :model-value="channelOn.dingtalk" @update:model-value="toggleChannel('dingtalk', $event)" />
            </div>
          </div>
          <el-form-item label="钉钉群机器人 Webhook">
            <el-input v-model="form.notify_dingtalk_webhook" type="password" show-password autocomplete="off" :disabled="!channelOn.dingtalk" />
          </el-form-item>
          <el-form-item label="钉钉加签密钥（可选）">
            <el-input v-model="form.notify_dingtalk_secret" type="password" show-password autocomplete="off" :disabled="!channelOn.dingtalk" />
          </el-form-item>
        </div>

        <div class="channel-block">
          <div class="channel-head">
            <div class="flex">
              <h4>飞书</h4>
              <el-tag :type="persistedOn.feishu ? 'success' : 'info'" size="small">{{ persistedOn.feishu ? '已配置' : '未配置' }}</el-tag>
            </div>
            <div class="flex">
              <span class="small muted">启用</span>
              <el-switch :model-value="channelOn.feishu" @update:model-value="toggleChannel('feishu', $event)" />
            </div>
          </div>
          <el-form-item label="飞书群机器人 Webhook">
            <el-input v-model="form.notify_feishu_webhook" type="password" show-password autocomplete="off" :disabled="!channelOn.feishu" />
          </el-form-item>
          <el-form-item label="飞书签名校验密钥（可选）">
            <el-input v-model="form.notify_feishu_secret" type="password" show-password autocomplete="off" :disabled="!channelOn.feishu" />
          </el-form-item>
        </div>
      </el-form>

      <p class="hint">测试推送使用已保存的配置，修改后请先保存再测试。</p>

      <div class="actions-row">
        <el-button :loading="testing" @click="sendTest">{{ testing ? '发送中' : '发送测试消息' }}</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </div>
    </div>

    <div v-else-if="loading" class="page-card">
      <div class="empty-box">正在加载…</div>
    </div>
  </template>

  <el-dialog v-model="testVisible" title="推送测试结果" width="680px">
    <pre class="pre-box">{{ testText }}</pre>
    <template #footer>
      <el-button type="primary" @click="testVisible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.channel-block {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--tg-divider);
}
.channel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}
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
