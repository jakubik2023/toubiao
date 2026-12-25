<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';

const props = defineProps<{ title: string; sub?: string }>();
const route = useRoute();

// 顶栏已经展示路由标题；内容区只在标题更具信息量（如详情页的主体/公告名称）时重复展示。
// sub 解释性文案不再展示。
const showTitle = computed(() => {
  const t = (props.title || '').trim();
  const routeTitle = String(route.meta.title || '').trim();
  return !!t && t !== routeTitle;
});
</script>

<template>
  <div v-if="showTitle || $slots.default" class="page-head" :class="{ 'no-title': !showTitle }">
    <div v-if="showTitle">
      <h2>{{ title }}</h2>
    </div>
    <div class="actions"><slot /></div>
  </div>
</template>
