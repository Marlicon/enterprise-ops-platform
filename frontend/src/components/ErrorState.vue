<script setup lang="ts">
defineProps<{ message: string }>()
defineEmits<{ retry: [] }>()
</script>

<template>
  <div class="error-state">
    <div class="error-mark">!</div>
    <div class="error-text">{{ message }}</div>
    <el-button size="small" @click="$emit('retry')">重试</el-button>
  </div>
</template>

<style scoped>
.error-state {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  border: 1px dashed #f0c2c2;
  border-radius: 8px;
  background: #fff8f8;
  color: var(--ops-danger);
}

.error-mark {
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: var(--ops-danger);
  color: #ffffff;
  font-weight: 600;
}

.error-text {
  flex: 1;
  font-size: 13px;
}
</style>
