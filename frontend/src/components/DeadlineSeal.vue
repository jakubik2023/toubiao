<script setup lang="ts">
import { computed } from 'vue';
import { daysLeft } from '@/utils/format';
const props = defineProps<{ deadline?: string; small?: boolean }>();
const d = computed(() => daysLeft(props.deadline));
const cls = computed(() => {
  if (d.value === null) return 'unk'; if (d.value! < 0) return 'over';
  if (d.value === 0) return ''; return d.value! <= 3 ? '' : d.value! <= 7 ? 'mid' : 'far';
});
const title = computed(() => d.value === null ? '截止时间未知（抓取详情或上传招标文件后显示）' : d.value < 0 ? '已截止：' + props.deadline : d.value === 0 ? '今天截止：' + props.deadline : '截止：' + props.deadline);
</script>

<template>
  <div class="seal" :class="[cls, { sm: small }]" :title="title">
    <template v-if="d === null"><b>未知</b><small>截止</small></template>
    <template v-else-if="d < 0"><b>止</b><small>已截止</small></template>
    <template v-else-if="d === 0"><b>今</b><small>天截止</small></template>
    <template v-else><b>{{ d }}</b><small>天截止</small></template>
  </div>
</template>
