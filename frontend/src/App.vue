<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue';
import { useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import JobDialog from '@/components/JobDialog.vue';
const router = useRouter();
const auth = useAuthStore();
function onExpired() {
  auth.me = null; auth.booted = true; auth.ready = true;
  if (router.currentRoute.value.path !== '/login') router.push({ path: '/login', query: { redirect: router.currentRoute.value.fullPath } });
}
onMounted(() => window.addEventListener('auth-expired', onExpired));
onUnmounted(() => window.removeEventListener('auth-expired', onExpired));
</script>

<template>
  <router-view />
  <JobDialog />
</template>
