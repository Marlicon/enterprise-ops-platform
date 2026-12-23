<script setup lang="ts">
import { computed } from 'vue'

interface Item {
  label: string
  value: number
}

const props = withDefaults(defineProps<{
  items: Item[]
  unit?: string
}>(), {
  unit: '',
})

const max = computed(() => Math.max(1, ...props.items.map((item) => item.value)))
const total = computed(() => props.items.reduce((sum, item) => sum + item.value, 0))

function width(value: number): string {
  return `${Math.max(2, (value / max.value) * 100)}%`
}

function share(value: number): string {
  if (!total.value) return '0%'
  return `${Math.round((value / total.value) * 100)}%`
}
</script>

<template>
  <div class="bars">
    <div v-if="!items.length" class="bars-empty">暂无数据</div>
    <div v-for="(item, index) in items" :key="item.label" class="bar-row">
      <span class="bar-rank">{{ String(index + 1).padStart(2, '0') }}</span>
      <span class="bar-label">{{ item.label }}</span>
      <div class="bar-track" aria-hidden="true">
        <div class="bar-fill" :style="{ width: width(item.value) }"></div>
      </div>
      <span class="bar-value num">{{ item.value }}<small v-if="unit">{{ unit }}</small></span>
      <span class="bar-share num">{{ share(item.value) }}</span>
    </div>
  </div>
</template>

<style scoped>
.bars {
  display: grid;
  gap: 2px;
}

.bar-row {
  display: grid;
  grid-template-columns: 22px 50px minmax(0, 1fr) 54px 38px;
  align-items: center;
  gap: 10px;
  padding: 7px 0;
}

.bar-rank {
  color: var(--ops-text-faint);
  font-family: var(--ops-font-mono);
  font-size: 10px;
}

.bar-label {
  color: var(--ops-text);
  font-size: 12.5px;
}

.bar-track {
  height: 8px;
  border-radius: 2px;
  background: #eee9de;
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  border-radius: 2px;
  background: var(--ops-accent);
  transition: width 0.25s ease;
}

.bar-row:first-child .bar-fill {
  background: var(--ops-copper);
}

.bar-value {
  color: var(--ops-text);
  font-size: 12.5px;
  font-weight: 500;
  text-align: right;
}

.bar-value small {
  margin-left: 2px;
  color: var(--ops-text-faint);
  font-size: 10.5px;
  font-weight: 400;
}

.bar-share {
  color: var(--ops-text-faint);
  font-size: 11px;
  text-align: right;
}

.bars-empty {
  padding: 30px 0;
  color: var(--ops-text-soft);
  font-size: 12.5px;
  text-align: center;
}
</style>
