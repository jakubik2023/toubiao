<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { get, qs } from '@/api/http';
import { fmtAmount } from '@/utils/format';
import { useAuthStore } from '@/stores/auth';
import PageHeader from '@/components/PageHeader.vue';
import CompanySelect from '@/components/CompanySelect.vue';
import DeadlineSeal from '@/components/DeadlineSeal.vue';

const router = useRouter();
const auth = useAuthStore();

const COLS: [string, string][] = [
  ['evaluating', '待评估'],
  ['preparing', '准备中'],
  ['reviewing', '审核中'],
  ['ready', '待投递'],
  ['submitted', '已投递'],
  ['opened', '已开标'],
];
const DONE = ['won', 'lost', 'abandoned'];
const ALL_STATUSES: [string, string][] = [
  ...COLS,
  ['won', '已中标'],
  ['lost', '未中标'],
  ['abandoned', '已放弃'],
];
const DOC_STATUS: Record<string, string> = { draft: '标书编写中', reviewing: '标书审核中', approved: '标书已定稿' };

const items = ref<any[]>([]);
const loading = ref(false);
const companyId = ref(0);
const status = ref('');
const q = ref('');

const activeCols = computed(() => {
  const cols = status.value ? COLS.filter(c => c[0] === status.value) : COLS;
  return cols.map(c => ({ key: c[0], label: c[1], items: items.value.filter(p => p.status === c[0]) }));
});
const doneItems = computed(() => items.value.filter(p => DONE.includes(p.status)));

async function load() {
  loading.value = true;
  try {
    const d = await get<any>('/api/projects' + qs({ company_id: companyId.value, q: q.value.trim(), status: status.value }));
    items.value = d.items || [];
  } catch {
    items.value = [];
  } finally {
    loading.value = false;
  }
}

function cardDeadline(p: any) {
  return ['submitted', 'opened'].includes(p.status) ? p.open_time : p.deadline;
}
function docStatus(p: any) {
  return p.doc_status ? (DOC_STATUS[p.doc_status] || p.doc_status) : '未建标书';
}
function openProject(id: number) {
  router.push('/projects/' + id);
}
function newProject() {
  router.push('/projects/new');
}

watch([companyId, status], () => { load(); });
onMounted(() => { load(); });
</script>

<template>
  <div>
    <PageHeader title="投标项目" sub="从立项、招标文件解析到投递、开标复盘的全过程跟踪">
      <el-button v-if="auth.can('manager', 'sales', 'writer')" type="primary" @click="newProject">手动新建项目</el-button>
    </PageHeader>

    <div class="page-card">
      <div class="toolbar">
        <CompanySelect v-model="companyId" allow-all width="180px" />
        <el-select v-model="status" clearable placeholder="全部状态" style="width: 140px">
          <el-option v-for="s in ALL_STATUSES" :key="s[0]" :label="s[1]" :value="s[0]" />
        </el-select>
        <el-input v-model="q" placeholder="搜索项目名称/编号/采购人" clearable style="width: 260px" @keyup.enter="load" @clear="load" />
        <el-button @click="load">查询</el-button>
      </div>

      <div v-loading="loading" style="min-height: 160px">
        <div v-if="!loading && !items.length" class="empty-box">
          <b>还没有投标项目</b>
          <div>在标讯中心打开一条标讯，点「立项准备投标」；或者手动新建</div>
          <el-button v-if="auth.can('manager', 'sales', 'writer')" type="primary" class="mt" @click="newProject">手动新建项目</el-button>
        </div>

        <template v-else>
          <div v-if="activeCols.length" class="kanban mb-16">
            <div v-for="col in activeCols" :key="col.key" class="kcol">
              <h4 class="kcol-head">{{ col.label }}<span>{{ col.items.length }}</span></h4>
              <div v-for="p in col.items" :key="p.id" class="pcard" @click="openProject(p.id)">
                <div class="pcard-main">
                  <div class="pcard-name">{{ p.name }}</div>
                  <div class="pcard-meta">{{ p.company_name }} · {{ docStatus(p) }}</div>
                  <div v-if="p.owner_name" class="pcard-meta">负责人 {{ p.owner_name }}</div>
                </div>
                <DeadlineSeal :deadline="cardDeadline(p)" small />
              </div>
              <div v-if="!col.items.length" class="kcol-empty">暂无项目</div>
            </div>
          </div>

          <template v-if="doneItems.length">
            <div class="section-title"><h3>已结束（{{ doneItems.length }}）</h3></div>
            <el-table :data="doneItems" style="width: 100%">
              <el-table-column label="项目" min-width="260">
                <template #default="{ row }">
                  <router-link :to="'/projects/' + row.id">{{ row.name }}</router-link>
                </template>
              </el-table-column>
              <el-table-column prop="company_name" label="主体" min-width="140" />
              <el-table-column label="结果" width="110">
                <template #default="{ row }">
                  <el-tag :type="row.status === 'won' ? 'success' : row.status === 'lost' ? 'danger' : 'info'" effect="light">{{ row.status_name }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="winner" label="中标人" min-width="140" />
              <el-table-column label="金额" width="150">
                <template #default="{ row }">{{ fmtAmount(row.result_amount || row.bid_amount) || '—' }}</template>
              </el-table-column>
              <el-table-column label="开标" width="120">
                <template #default="{ row }">{{ (row.open_time || '').slice(0, 10) || '—' }}</template>
              </el-table-column>
            </el-table>
          </template>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.kanban { display: grid; grid-template-columns: repeat(6, minmax(190px, 1fr)); gap: 12px; overflow-x: auto; padding-bottom: 4px; }
.kcol { background: var(--tg-fill); border-radius: 8px; padding: 10px; min-height: 120px; }
.kcol-head { display: flex; align-items: center; justify-content: space-between; font-size: 13px; font-weight: 500; color: var(--tg-text-2); margin: 0 0 8px; padding: 2px 2px 6px; border-bottom: 1px solid var(--tg-divider); }
.kcol-head span { font-size: 12px; color: var(--tg-text-4); font-weight: 400; }
.kcol-empty { text-align: center; color: var(--tg-text-4); font-size: 12px; padding: 18px 0; }
.pcard { display: flex; align-items: flex-start; gap: 8px; background: #fff; border: 1px solid var(--tg-divider); border-radius: 8px; padding: 10px; margin-bottom: 8px; cursor: pointer; transition: border-color .15s; }
.pcard:hover { border-color: var(--tg-blue); }
.pcard-main { flex: 1; min-width: 0; }
.pcard-name { font-size: 13px; font-weight: 500; color: var(--tg-text-1); line-height: 20px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.pcard-meta { margin-top: 4px; font-size: 12px; line-height: 18px; color: var(--tg-text-4); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
