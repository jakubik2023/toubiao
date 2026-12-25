<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { User, Lock, Key } from '@element-plus/icons-vue';
import { useAuthStore } from '@/stores/auth';
import { get } from '@/api/http';

const auth = useAuthStore();
const router = useRouter();
const route = useRoute();
const form = reactive({ username: '', password: '', captcha_id: '', captcha_code: '' });
const captchaImage = ref('');
const captchaLoading = ref(false);
const captchaError = ref('');
const loading = ref(false);

async function loadCaptcha() {
  if (captchaLoading.value) return;
  captchaLoading.value = true;
  captchaError.value = '';
  try {
    const d = await get<any>('/api/auth/captcha', { quiet: true });
    captchaImage.value = d.image || '';
    form.captcha_id = d.captcha_id || '';
    form.captcha_code = '';
    if (!captchaImage.value) captchaError.value = '验证码加载失败，点击重试';
  } catch {
    captchaImage.value = '';
    form.captcha_id = '';
    captchaError.value = '验证码加载失败，点击重试';
  } finally {
    captchaLoading.value = false;
  }
}

onMounted(loadCaptcha);

async function submit() {
  if (!form.username.trim() || !form.password) { ElMessage.warning('请输入用户名和密码'); return; }
  if (!form.captcha_code.trim()) { ElMessage.warning('请输入图形验证码'); return; }
  if (!form.captcha_id) { await loadCaptcha(); ElMessage.warning('验证码已失效，请重新输入'); return; }
  loading.value = true;
  try {
    await auth.login(form.username.trim(), form.password, form.captcha_id, form.captcha_code.trim());
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/') ? route.query.redirect : '/dashboard';
    router.replace(redirect);
  } catch (e: any) {
    ElMessage.error(e.message || '登录失败');
    await loadCaptcha();
  } finally { loading.value = false; }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="brand"><div class="mark">标</div><div><h2>AI智能投标系统</h2><div class="hint">招投标情报 · 标书编制 · 合规体检</div></div></div>
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名">
          <el-input v-model="form.username" size="large" placeholder="请输入用户名" :prefix-icon="User" autocomplete="username" @keyup.enter="submit" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" size="large" type="password" show-password placeholder="请输入密码" :prefix-icon="Lock" autocomplete="current-password" @keyup.enter="submit" />
        </el-form-item>
        <el-form-item label="验证码">
          <div class="captcha-row">
            <el-input v-model="form.captcha_code" size="large" maxlength="4" placeholder="请输入图形验证码" :prefix-icon="Key" autocomplete="off" @keyup.enter="submit" />
            <button type="button" class="captcha-img" :disabled="captchaLoading" title="点击刷新验证码" aria-label="点击刷新验证码" @click="loadCaptcha">
              <img v-if="captchaImage" :src="captchaImage" alt="图形验证码" />
              <span v-else>{{ captchaError || '加载中…' }}</span>
            </button>
          </div>
        </el-form-item>
        <el-button type="primary" size="large" style="width:100%;margin-top:8px" :loading="loading" @click="submit">登录</el-button>
      </el-form>
      <div class="hint" style="margin-top:16px">首次部署的初始管理员密码保存在服务器 data/初始管理员密码.txt。</div>
    </div>
  </div>
</template>

<style scoped>
.login-page { min-height: 100%; display: grid; place-items: center; background: var(--tg-page); padding: 24px; }
.login-card { width: 400px; max-width: 100%; background: #fff; border-radius: 12px; padding: 32px 32px 24px; box-shadow: 0 8px 32px rgba(42,43,51,.06); }
.brand { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
.mark { width: 44px; height: 44px; border-radius: 10px; background: var(--tg-blue); color: #fff; display: grid; place-items: center; font-size: 20px; font-weight: 600; }
.brand h2 { font-size: 20px; line-height: 28px; }
.captcha-row { display: flex; align-items: center; gap: 10px; width: 100%; }
.captcha-row :deep(.el-input) { flex: 1; min-width: 0; }
.captcha-img { flex: 0 0 128px; width: 128px; height: 40px; padding: 0; border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); background: #F5F8FF; overflow: hidden; cursor: pointer; display: grid; place-items: center; color: #909399; font-size: 12px; }
.captcha-img:hover { border-color: var(--tg-blue); }
.captcha-img:disabled { cursor: wait; opacity: .7; }
.captcha-img img { display: block; width: 100%; height: 100%; object-fit: cover; }
</style>
