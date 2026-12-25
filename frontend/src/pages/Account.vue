<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { SwitchButton } from '@element-plus/icons-vue';
import { post, put } from '@/api/http';
import { useAuthStore } from '@/stores/auth';
import PageHeader from '@/components/PageHeader.vue';

const auth = useAuthStore();
const router = useRouter();
const me = computed<any>(() => auth.me || {});
const roleName = computed(() => auth.roleName || me.value.role_name || me.value.role || '');

const displayName = ref(auth.me?.display_name || auth.me?.username || '');
const savingName = ref(false);
const savingPw = ref(false);
const quitDone = ref(false);
const pw = reactive({ old_password: '', new_password: '', confirm_password: '' });

watch(() => auth.me?.display_name, (v) => {
  displayName.value = v || auth.me?.username || '';
});

async function saveDisplayName() {
  if (!auth.can('admin')) { ElMessage.warning('仅管理员可修改显示名'); return; }
  const v = displayName.value.trim();
  if (!v) { ElMessage.warning('请填写显示名'); return; }
  if (v === (auth.me?.display_name || '')) { ElMessage.info('显示名未变化'); return; }
  const uid = me.value.id;
  if (!uid) { ElMessage.warning('账号信息尚未加载，请稍后重试'); return; }
  savingName.value = true;
  try {
    await put('/api/users/' + uid, { display_name: v });
    await auth.boot(true);
    ElMessage.success('显示名已保存');
  } catch { /* 错误已由 http 层提示 */ } finally {
    savingName.value = false;
  }
}

async function changePassword() {
  if (!pw.old_password) { ElMessage.warning('请输入原密码'); return; }
  if (pw.new_password.length < 8) { ElMessage.warning('密码至少 8 位'); return; }
  if (!/[A-Za-z]/.test(pw.new_password) || !/[0-9]/.test(pw.new_password)) {
    ElMessage.warning('密码需同时包含字母和数字');
    return;
  }
  if (pw.new_password !== pw.confirm_password) { ElMessage.warning('两次输入的新密码不一致'); return; }
  savingPw.value = true;
  try {
    await post('/api/auth/password', { old_password: pw.old_password, new_password: pw.new_password });
    ElMessage.success('密码已修改');
    pw.old_password = '';
    pw.new_password = '';
    pw.confirm_password = '';
  } catch { /* 错误已由 http 层提示 */ } finally {
    savingPw.value = false;
  }
}

async function logout() {
  try {
    await ElMessageBox.confirm('退出后需要重新登录。', '退出登录', {
      confirmButtonText: '退出登录', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  await auth.logout();
  router.push('/login');
}

async function quitProgram() {
  try {
    await ElMessageBox.confirm('退出后定时采集也会停止。下次双击「AI投标系统」即可重新打开。', '退出程序', {
      confirmButtonText: '退出程序', cancelButtonText: '取消', type: 'warning',
    });
  } catch { return; }
  try {
    await post('/api/desktop/quit');
    quitDone.value = true;
  } catch { /* 错误已由 http 层提示 */ }
}
</script>

<template>
  <div>
    <PageHeader title="我的账号" sub="查看账号信息、修改显示名与登录密码">
      <el-button v-if="auth.desktop && auth.can('admin')" type="danger" plain :icon="SwitchButton" @click="quitProgram">退出程序</el-button>
      <el-button type="danger" plain :icon="SwitchButton" @click="logout">退出登录</el-button>
    </PageHeader>

    <div class="grid-2">
      <div class="page-card">
        <div class="section-title" style="margin-top:0">
          <h3>账号信息</h3>
        </div>
        <div class="info-list">
          <div class="info-row"><span class="info-k">用户名</span><span class="info-v">{{ me.username }}</span></div>
          <div class="info-row"><span class="info-k">显示名</span><span class="info-v">{{ me.display_name || me.username }}</span></div>
          <div class="info-row"><span class="info-k">角色</span><span class="info-v">{{ roleName }}</span></div>
          <div v-if="me.phone" class="info-row"><span class="info-k">电话</span><span class="info-v">{{ me.phone }}</span></div>
          <div class="info-row"><span class="info-k">系统名称</span><span class="info-v">{{ auth.systemName }}</span></div>
        </div>

        <div class="section-title">
          <h3>显示名</h3>
        </div>
        <el-form label-position="top" @submit.prevent="saveDisplayName">
          <el-form-item label="显示名（顶栏与操作记录中展示）">
            <el-input v-model="displayName" :disabled="!auth.can('admin')" maxlength="40" placeholder="请输入显示名" @keyup.enter="saveDisplayName" />
          </el-form-item>
          <div class="flex">
            <el-button type="primary" :loading="savingName" :disabled="!auth.can('admin')" @click="saveDisplayName">保存显示名</el-button>
            <span class="hint">{{ auth.can('admin') ? '修改后顶栏名称将同步更新。' : '显示名由管理员在「系统设置 → 用户与角色」中修改。' }}</span>
          </div>
        </el-form>
      </div>

      <div class="page-card">
        <div class="section-title" style="margin-top:0">
          <h3>修改密码</h3>
        </div>
        <el-form label-position="top" @submit.prevent="changePassword">
          <el-form-item label="原密码">
            <el-input v-model="pw.old_password" type="password" show-password autocomplete="current-password" placeholder="请输入原密码" />
          </el-form-item>
          <el-form-item label="新密码（至少 8 位，含字母和数字）">
            <el-input v-model="pw.new_password" type="password" show-password autocomplete="new-password" placeholder="请输入新密码" />
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input v-model="pw.confirm_password" type="password" show-password autocomplete="new-password" placeholder="请再次输入新密码" @keyup.enter="changePassword" />
          </el-form-item>
          <el-button type="primary" :loading="savingPw" @click="changePassword">修改密码</el-button>
        </el-form>
        <div class="hint mt">修改成功后当前会话保持登录，下次登录请使用新密码。</div>
      </div>
    </div>

    <div v-if="auth.desktop" class="page-card mt-16">
      <div class="section-title" style="margin-top:0">
        <h3>本机版运行信息</h3>
      </div>
      <div class="info-list">
        <div class="info-row"><span class="info-k">运行模式</span><span class="info-v">本机版 · 数据只保存在这台电脑上</span></div>
        <div class="info-row"><span class="info-k">数据位置</span><span class="info-v mono">{{ auth.dataDir || '—' }}</span></div>
      </div>
      <div class="hint mt">关闭浏览器标签不会停止后台（定时采集照常进行）。要停止，点上方「退出程序」，或再次双击「AI投标系统」选择「停止运行」。</div>
    </div>

    <div v-if="quitDone" class="quit-mask">
      <div class="page-card quit-card">
        <h3>已退出</h3>
        <div class="hint mt">AI投标系统已停止运行，可以关闭这个页面了。下次双击「AI投标系统」即可重新打开。</div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.info-list { border: 1px solid var(--tg-divider); border-radius: 8px; overflow: hidden; }
.info-row { display: flex; align-items: flex-start; gap: 12px; padding: 8px 12px; border-bottom: 1px solid var(--tg-divider); font-size: 13px; }
.info-row:last-child { border-bottom: none; }
.info-k { width: 84px; flex: none; color: var(--tg-text-4); }
.info-v { color: var(--tg-text-1); word-break: break-all; }
.quit-mask { position: fixed; inset: 0; z-index: 9999; background: var(--tg-page); display: grid; place-items: center; padding: 24px; }
.quit-card { width: 420px; max-width: 100%; text-align: center; padding: 32px 24px; }
</style>
