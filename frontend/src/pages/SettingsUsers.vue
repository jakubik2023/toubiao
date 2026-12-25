<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import PageHeader from '@/components/PageHeader.vue';
import { get, post, put, errorMessage } from '@/api/http';
import { useAuthStore } from '@/stores/auth';

const ROLE_FALLBACK: Record<string, string> = {
  admin: '管理员',
  manager: '负责人',
  sales: '商务',
  writer: '标书编写',
  reviewer: '审核',
  finance: '财务',
};

const auth = useAuthStore();
const loading = ref(false);
const error = ref('');
const loaded = ref(false);
const users = ref<any[]>([]);

const roleMap = computed<Record<string, string>>(() =>
  auth.roles && Object.keys(auth.roles).length ? auth.roles : ROLE_FALLBACK,
);
const roleOptions = computed(() => Object.entries(roleMap.value).map(([value, label]) => ({ value, label })));

const editVisible = ref(false);
const editing = ref<any>(null);
const savingUser = ref(false);
const userForm = reactive<any>({
  username: '',
  display_name: '',
  role: 'sales',
  phone: '',
  password: '',
  active: true,
});

const pwdVisible = ref(false);
const pwdTarget = ref<any>(null);
const pwdValue = ref('');
const savingPwd = ref(false);

function isSelf(u: any) {
  return !!u && u.id !== undefined && Number(u.id) === Number(auth.me?.id);
}

function userLabel(u: any) {
  const name = u?.display_name || u?.username || '';
  return u?.username && u?.display_name && u.display_name !== u.username ? name + '（' + u.username + '）' : name;
}

function roleName(u: any) {
  return u?.role_name || roleMap.value[u?.role] || u?.role || '—';
}

async function load() {
  if (!auth.can()) return;
  loading.value = true;
  error.value = '';
  try {
    const list = await get<any[]>('/api/users', { quiet: true });
    users.value = Array.isArray(list) ? list : [];
    loaded.value = true;
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    loading.value = false;
  }
}

function openUser(u: any | null) {
  editing.value = u || null;
  if (u) {
    Object.assign(userForm, {
      username: u.username || '',
      display_name: u.display_name || '',
      role: u.role || 'sales',
      phone: u.phone || '',
      password: '',
      active: !!u.active,
    });
  } else {
    Object.assign(userForm, { username: '', display_name: '', role: 'sales', phone: '', password: '', active: true });
  }
  editVisible.value = true;
}

function passwordError(pw: string) {
  if (!pw || pw.length < 8) return '密码至少 8 位';
  if (!/[A-Za-z]/.test(pw) || !/\d/.test(pw)) return '密码需同时包含字母和数字';
  return '';
}

async function saveUser() {
  const target = editing.value;
  if (!target && !String(userForm.username || '').trim()) {
    ElMessage.warning('请填写用户名');
    return;
  }
  if (!userForm.role) {
    ElMessage.warning('请选择角色');
    return;
  }
  if (!target || userForm.password) {
    const err = passwordError(String(userForm.password || ''));
    if (err) {
      ElMessage.warning(err);
      return;
    }
  }
  savingUser.value = true;
  try {
    if (target) {
      const payload: any = {
        display_name: userForm.display_name,
        role: userForm.role,
        phone: userForm.phone,
        active: userForm.active ? 1 : 0,
      };
      if (userForm.password) payload.password = userForm.password;
      await put('/api/users/' + target.id, payload);
    } else {
      const payload: any = {
        username: String(userForm.username || '').trim(),
        display_name: userForm.display_name,
        role: userForm.role,
        phone: userForm.phone,
        password: userForm.password,
      };
      await post('/api/users', payload);
    }
    ElMessage.success('已保存');
    editVisible.value = false;
    await load();
    if (target && isSelf(target)) await auth.boot(true);
  } catch {
    // 错误已由请求层提示
  } finally {
    savingUser.value = false;
  }
}

function openResetPassword(u: any) {
  pwdTarget.value = u;
  pwdValue.value = '';
  pwdVisible.value = true;
}

async function savePassword() {
  const target = pwdTarget.value;
  if (!target) return;
  const err = passwordError(pwdValue.value);
  if (err) {
    ElMessage.warning(err);
    return;
  }
  savingPwd.value = true;
  try {
    await put('/api/users/' + target.id, { password: pwdValue.value });
    ElMessage.success('密码已重置');
    pwdVisible.value = false;
    await load();
  } catch {
    // 错误已由请求层提示
  } finally {
    savingPwd.value = false;
  }
}

async function toggleActive(u: any) {
  if (isSelf(u) && u.active) {
    ElMessage.warning('不能停用当前登录账号');
    return;
  }
  const enabling = !u.active;
  try {
    await ElMessageBox.confirm(
      enabling
        ? '确定启用用户「' + userLabel(u) + '」？启用后该用户可以登录系统。'
        : '确定停用用户「' + userLabel(u) + '」？停用后该用户无法登录系统。',
      enabling ? '启用用户' : '停用用户',
      { type: 'warning', confirmButtonText: enabling ? '启用' : '停用', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  try {
    await put('/api/users/' + u.id, { active: enabling ? 1 : 0 });
    ElMessage.success(enabling ? '已启用' : '已停用');
    await load();
    if (isSelf(u)) await auth.boot(true);
  } catch {
    // 错误已由请求层提示
  }
}


onMounted(load);
</script>

<template>
  <PageHeader title="用户与角色" sub="维护系统登录账号与角色权限；角色决定各模块可执行的操作。">
    <template v-if="auth.can()">
      <el-button :loading="loading" @click="load">刷新</el-button>
      <el-button type="primary" @click="openUser(null)">新增用户</el-button>
    </template>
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
      <p class="hint mb-16">角色：管理员（全部）· 负责人（业务全部 + 审核）· 商务（找标、立项、订阅）· 标书编写 · 审核 · 财务（保证金）。</p>
      <el-table v-loading="loading" :data="users" row-key="id" style="width:100%">
        <el-table-column label="用户名" min-width="140">
          <template #default="{ row }">
            <span>{{ row.username || '—' }}</span>
            <el-tag v-if="isSelf(row)" type="info" size="small" style="margin-left:6px">当前账号</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="姓名" min-width="120">
          <template #default="{ row }">{{ row.display_name || '—' }}</template>
        </el-table-column>
        <el-table-column label="角色" min-width="110">
          <template #default="{ row }">{{ roleName(row) }}</template>
        </el-table-column>
        <el-table-column label="电话" min-width="140">
          <template #default="{ row }">{{ row.phone || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.active ? 'success' : 'info'">{{ row.active ? '正常' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="232" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" @click="openUser(row)">编辑</el-button>
              <el-button link type="primary" @click="openResetPassword(row)">重置密码</el-button>
              <el-button
                link
                :type="row.active ? 'warning' : 'success'"
                :disabled="isSelf(row) && row.active"
                :title="isSelf(row) && row.active ? '不能停用当前登录账号' : ''"
                @click="toggleActive(row)"
              >{{ row.active ? '停用' : '启用' }}</el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-box">
            <b>还没有用户</b>
            <div>点击「新增用户」创建登录账号</div>
          </div>
        </template>
      </el-table>
    </div>

    <div v-else-if="loading" class="page-card">
      <div class="empty-box">正在加载…</div>
    </div>
  </template>

  <el-dialog v-model="editVisible" :title="editing ? '编辑用户' : '新增用户'" width="520px" :close-on-click-modal="false">
    <el-form label-position="top" @submit.prevent>
      <el-form-item label="用户名（登录用）">
        <el-input v-model="userForm.username" :disabled="!!editing" autocomplete="off" />
      </el-form-item>
      <el-form-item label="姓名">
        <el-input v-model="userForm.display_name" autocomplete="off" />
      </el-form-item>
      <el-form-item label="角色">
        <el-select v-model="userForm.role" style="width:100%" :disabled="!!editing && isSelf(editing)">
          <el-option v-for="o in roleOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <div v-if="!!editing && isSelf(editing)" class="hint">当前登录账号不可停用或降级角色</div>
      </el-form-item>
      <el-form-item label="电话">
        <el-input v-model="userForm.phone" autocomplete="off" />
      </el-form-item>
      <el-form-item :label="editing ? '重置密码（不改留空）' : '初始密码（至少 8 位，含字母和数字）'">
        <el-input v-model="userForm.password" type="password" show-password autocomplete="new-password" />
      </el-form-item>
      <el-form-item v-if="editing">
        <el-checkbox v-model="userForm.active" :disabled="isSelf(editing)">账号启用</el-checkbox>
        <div v-if="isSelf(editing)" class="hint">当前登录账号不可停用或降级</div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="editVisible = false">取消</el-button>
      <el-button type="primary" :loading="savingUser" @click="saveUser">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="pwdVisible" title="重置密码" width="480px" :close-on-click-modal="false">
    <p class="hint mb-16">为用户「{{ userLabel(pwdTarget) }}」设置新密码，保存后需使用新密码登录。</p>
    <el-form label-position="top" @submit.prevent>
      <el-form-item label="新密码（至少 8 位，含字母和数字）">
        <el-input v-model="pwdValue" type="password" show-password autocomplete="new-password" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pwdVisible = false">取消</el-button>
      <el-button type="primary" :loading="savingPwd" @click="savePassword">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.row-actions {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 2px;
}
.row-actions .el-button {
  margin-left: 0;
  padding: 0 5px;
}
</style>