<script setup lang="ts">
defineProps<{ title: string; sub?: string }>();
</script>

<template>
  <div class="page-head">
    <div>
      <h2>{{ title }}</h2>
      <div v-if="sub" class="sub">{{ sub }}</div>
    </div>
    <div class="actions"><slot /></div>
  </div>
</template>
