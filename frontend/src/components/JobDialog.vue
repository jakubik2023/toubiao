<script setup lang="ts">
import { computed } from 'vue';
import { useJobsStore } from '@/stores/jobs';
const jobs = useJobsStore();
const percent = computed(() => jobs.total ? Math.max(5, Math.round(jobs.progress / jobs.total * 100)) : 30);
</script>

<template>
  <el-dialog v-model="jobs.visible" :title="jobs.title" width="480px" :close-on-click-modal="false" :close-on-press-escape="false" :show-close="false">
    <div class="mb">{{ jobs.message || '处理中…' }}</div>
    <el-progress :percentage="percent" :stroke-width="10" :show-text="false" />
    <template #footer>
      <el-button @click="jobs.background()">在后台继续</el-button>
    </template>
  </el-dialog>
</template>
