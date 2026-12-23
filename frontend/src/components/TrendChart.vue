<script setup lang="ts">
import { computed, ref } from 'vue'

interface Point {
  label: string
  value: number
}

const props = withDefaults(defineProps<{
  points: Point[]
  unit?: string
  height?: number
}>(), {
  unit: '',
  height: 236,
})

const W = 760
const PAD = { left: 38, right: 14, top: 18, bottom: 30 }
const plotW = W - PAD.left - PAD.right
const plotH = 212
const gradientId = `trend-fill-${Math.random().toString(36).slice(2, 8)}`

const niceMax = computed(() => {
  const max = Math.max(1, ...props.points.map((p) => p.value))
  const magnitude = Math.pow(10, Math.floor(Math.log10(max)))
  const step = magnitude >= 10 ? magnitude / 2 : 1
  return Math.max(1, Math.ceil(max / step) * step)
})

const coords = computed(() => props.points.map((point, index) => ({
  x: props.points.length <= 1 ? PAD.left + plotW / 2 : PAD.left + (index / (props.points.length - 1)) * plotW,
  y: PAD.top + plotH - (point.value / niceMax.value) * plotH,
  point,
  index,
})))

const linePath = computed(() => coords.value.map((c, i) => `${i === 0 ? 'M' : 'L'}${c.x.toFixed(1)},${c.y.toFixed(1)}`).join(' '))
const areaPath = computed(() => {
  if (!coords.value.length) return ''
  const base = PAD.top + plotH
  const first = coords.value[0]
  const last = coords.value[coords.value.length - 1]
  return `${linePath.value} L${last.x.toFixed(1)},${base} L${first.x.toFixed(1)},${base} Z`
})

const yTicks = computed(() => [0, 0.5, 1].map((ratio) => ({
  value: Math.round(niceMax.value * ratio * 10) / 10,
  y: PAD.top + plotH - ratio * plotH,
})))

const xTicks = computed(() => {
  const count = props.points.length
  if (!count) return []
  if (count <= 8) return coords.value.map((c) => ({ x: c.x, label: c.point.label }))
  const step = count <= 16 ? 3 : 5
  const indexes = new Set<number>()
  for (let i = 0; i < count; i += step) indexes.add(i)
  indexes.add(count - 1)
  return [...indexes].sort((a, b) => a - b).map((i) => ({ x: coords.value[i].x, label: props.points[i].label }))
})

const hover = ref<number | null>(null)
const active = computed(() => (hover.value == null ? null : coords.value[hover.value] ?? null))

function onMove(event: MouseEvent): void {
  const svg = event.currentTarget as SVGElement
  const rect = svg.getBoundingClientRect()
  const viewX = ((event.clientX - rect.left) / rect.width) * W
  const count = coords.value.length
  if (!count) return
  const raw = count <= 1 ? 0 : ((viewX - PAD.left) / plotW) * (count - 1)
  hover.value = Math.min(count - 1, Math.max(0, Math.round(raw)))
}

const tooltipStyle = computed(() => {
  if (!active.value) return {}
  const percent = (active.value.x / W) * 100
  return {
    left: `${Math.min(82, Math.max(18, percent))}%`,
    top: `${Math.max(6, (active.value.y / (PAD.top + plotH + PAD.bottom)) * 100 - 4)}%`,
  }
})

function shortLabel(label: string): string {
  // '2026-09-05' -> '09-05'；其它就原样返回
  return /^\d{4}-\d{2}-\d{2}$/.test(label) ? label.slice(5) : label
}
</script>

<template>
  <div class="trend">
    <div v-if="!points.length" class="trend-empty">这段时间没有数据</div>
    <template v-else>
      <svg
        class="trend-svg"
        :viewBox="`0 0 ${W} ${PAD.top + plotH + PAD.bottom}`"
        role="img"
        aria-label="按日订单数走势"
        @mousemove="onMove"
        @mouseleave="hover = null"
      >
        <defs>
          <linearGradient :id="gradientId" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="#1e5b4c" stop-opacity="0.16" />
            <stop offset="100%" stop-color="#1e5b4c" stop-opacity="0" />
          </linearGradient>
        </defs>

        <g v-for="tick in yTicks" :key="tick.value">
          <line
            :x1="PAD.left" :x2="W - PAD.right" :y1="tick.y" :y2="tick.y"
            stroke="#ded7c8" :stroke-dasharray="tick.value === 0 ? '0' : '3 5'" stroke-width="1"
          />
          <text :x="PAD.left - 9" :y="tick.y + 3" text-anchor="end" class="axis-text">{{ tick.value }}</text>
        </g>

        <path :d="areaPath" :fill="`url(#${gradientId})`" />
        <path :d="linePath" fill="none" stroke="#1e5b4c" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round" />

        <g v-for="c in coords" :key="c.index">
          <circle :cx="c.x" :cy="c.y" r="2.4" fill="#fdfbf6" stroke="#1e5b4c" stroke-width="1.4" opacity="0.9" />
        </g>

        <template v-if="active">
          <line :x1="active.x" :x2="active.x" :y1="PAD.top" :y2="PAD.top + plotH" stroke="#a66c2e" stroke-width="1" stroke-dasharray="3 3" />
          <circle :cx="active.x" :cy="active.y" r="4.5" fill="#a66c2e" stroke="#fdfbf6" stroke-width="2" />
        </template>

        <g v-for="tick in xTicks" :key="`${tick.x}-${tick.label}`">
          <text :x="tick.x" :y="PAD.top + plotH + 19" text-anchor="middle" class="axis-text">{{ shortLabel(tick.label) }}</text>
        </g>
      </svg>

      <div v-if="active" class="trend-tip" :style="tooltipStyle">
        <span class="tip-date">{{ active.point.label }}</span>
        <span class="tip-value num">{{ active.point.value }}<small>{{ unit }}</small></span>
      </div>
    </template>
  </div>
</template>

<style scoped>
.trend {
  position: relative;
  width: 100%;
}

.trend-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.axis-text {
  fill: #928d7d;
  font-family: var(--ops-font-mono);
  font-size: 10px;
}

.trend-empty {
  padding: 48px 0;
  color: var(--ops-text-soft);
  font-size: 13px;
  text-align: center;
}

.trend-tip {
  position: absolute;
  z-index: 2;
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: 6px 10px;
  border: 1px solid var(--ops-border);
  border-radius: 4px;
  background: var(--ops-card-raised);
  box-shadow: var(--ops-shadow-lift);
  transform: translate(-50%, -100%);
  pointer-events: none;
  white-space: nowrap;
}

.tip-date {
  color: var(--ops-text-soft);
  font-family: var(--ops-font-mono);
  font-size: 11px;
}

.tip-value {
  color: var(--ops-text);
  font-size: 14px;
  font-weight: 600;
}

.tip-value small {
  margin-left: 3px;
  color: var(--ops-text-soft);
  font-size: 11px;
  font-weight: 400;
}
</style>
