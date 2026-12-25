<script setup lang="ts">
defineProps<{ level?: string; by?: string }>();
</script>

<template>
  <span class="level-tag" :class="'lv-' + (level || '待评估')" :title="by === 'ai' ? 'AI 复核结论' : '规则初判'">{{ level || '待评估' }}{{ by === 'ai' ? ' · AI' : '' }}</span>
</template>
