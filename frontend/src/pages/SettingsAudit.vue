<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import PageHeader from '@/components/PageHeader.vue';
import { errorMessage, get } from '@/api/http';
import { short } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const loading = ref(false);
const error = ref('');
const loaded = ref(false);
const rows = ref<any[]>([]);
const keyword = ref('');
const actionFilter = ref('');

const actions = computed(() =>
  Array.from(new Set(rows.value.map(r => r.action).filter(Boolean))).sort() as string[],
);

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return rows.value.filter(r => {
    if (actionFilter.value && r.action !== actionFilter.value) return false;
    if (!kw) return true;
    return [r.username, r.action, r.target, r.detail].some(v => String(v ?? '').toLowerCase().includes(kw));
  });
});

async function load() {
  if (!auth.can()) return;
  loading.value = true;
  error.value = '';
  try {
    const data = await get<any[]>('/api/audit?limit=300', { quiet: true });
    rows.value = Array.isArray(data) ? data : [];
    loaded.value = true;
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader title="操作日志（最近 300 条）" sub="按时间倒序显示最近的系统操作记录，支持按关键词与动作筛选。">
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
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="搜索用户 / 操作 / 对象 / 说明" clearable style="width:260px" />
        <el-select v-model="actionFilter" placeholder="全部操作" clearable style="width:180px">
          <el-option v-for="a in actions" :key="a" :label="a" :value="a" />
        </el-select>
        <span class="spacer" />
        <span class="small muted">共 {{ filtered.length }} 条<template v-if="filtered.length !== rows.length">（全部 {{ rows.length }} 条）</template></span>
      </div>
      <el-table v-loading="loading" :data="filtered" row-key="id" style="width:100%">
        <el-table-column label="时间" width="180">
          <template #default="{ row }"><span class="mono nowrap">{{ row.created_at || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="用户" width="130">
          <template #default="{ row }">{{ row.username || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170">
          <template #default="{ row }">{{ row.action || '—' }}</template>
        </el-table-column>
        <el-table-column label="对象" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.target || '—' }}</template>
        </el-table-column>
        <el-table-column label="说明" min-width="320">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.detail"
              :content="String(row.detail)"
              placement="top"
              :disabled="String(row.detail).length <= 80"
            >
              <span class="small muted">{{ short(row.detail, 80) }}</span>
            </el-tooltip>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-box">
            <b>还没有操作日志</b>
            <div>系统会记录登录、数据修改与导出等操作</div>
          </div>
        </template>
      </el-table>
    </div>

    <div v-else-if="loading" class="page-card">
      <div class="empty-box">正在加载…</div>
    </div>
  </template>
</template>
