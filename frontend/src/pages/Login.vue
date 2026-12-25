<script setup lang="ts">
import { reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { User, Lock } from '@element-plus/icons-vue';
import { useAuthStore } from '@/stores/auth';
const auth = useAuthStore();
const router = useRouter();
const route = useRoute();
const form = reactive({ username: '', password: '' });
const loading = ref(false);
async function submit() {
  if (!form.username.trim() || !form.password) { ElMessage.warning('请输入用户名和密码'); return; }
  loading.value = true;
  try {
    await auth.login(form.username.trim(), form.password);
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/') ? route.query.redirect : '/dashboard';
    router.replace(redirect);
  } catch (e: any) { ElMessage.error(e.message || '登录失败'); } finally { loading.value = false; }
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
</style>
