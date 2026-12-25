<script setup lang="ts">
import { computed } from 'vue';
import { useAuthStore } from '@/stores/auth';
const auth = useAuthStore();
const props = withDefaults(defineProps<{ modelValue: number; allowAll?: boolean; width?: string }>(), { allowAll: false, width: '180px' });
const emit = defineEmits<{ (e: 'update:modelValue', v: number): void }>();
const val = computed({ get: () => props.modelValue, set: (v: number) => emit('update:modelValue', Number(v)) });
</script>

<template>
  <el-select v-model="val" :style="{ width }" placeholder="选择主体">
    <el-option v-if="allowAll" :value="0" label="全部主体" />
    <el-option v-for="c in auth.companies" :key="c.id" :value="c.id" :label="c.short_name || c.name" />
  </el-select>
</template>
