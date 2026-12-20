<template>
  <div ref="rootRef" class="machine-picker-dropdown">
    <button
      class="machine-picker-trigger"
      :class="{ 'is-open': open }"
      type="button"
      aria-haspopup="true"
      :aria-expanded="open"
      @click="toggleOpen"
    >
      <span class="mono" style="color: var(--muted)">实例</span>
      <span class="strong mono">{{ triggerLabel }}</span>
      <svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true">
        <path d="M4 6l4 4 4-4" />
      </svg>
    </button>

    <div v-if="open" class="machine-picker machine-picker-popover" :class="{ 'align-right': align === 'right' }">
      <div class="machine-head">
        <input
          ref="searchInputRef"
          v-model="q"
          class="field"
          placeholder="搜索实例 IP / Host..."
          aria-label="搜索实例"
        />
        <span class="field-note">已选 {{ selected.length }} 台</span>
        <button class="btn btn-ghost btn-sm" type="button" @click="selectAllFiltered">全选</button>
        <button class="btn btn-ghost btn-sm" type="button" @click="clear">返回全部机器聚合</button>
      </div>

      <ul class="machine-list">
        <li v-for="row in pagedFiltered" :key="row.instance">
          <label class="machine-item">
            <input type="checkbox" :checked="selected.includes(row.instance)" @change="toggle(row.instance)" />
            <span class="mono">{{ row.instance }}</span>
            <span v-if="row.value !== undefined" class="num machine-value">{{ row.value }}</span>
          </label>
        </li>
        <li v-if="!filtered.length" class="empty">没有匹配的实例</li>
      </ul>

      <PaginationBar
        v-if="showPager && filtered.length > pageSize"
        :total="filtered.length"
        :page="page"
        :page-size="pageSize"
        :page-sizes="[]"
        unit="台"
        compact
        aria-label="实例列表分页"
        @update:page="page = $event"
      />

      <p v-if="hint" class="hint">{{ hint }}</p>
      <p v-else class="field-note" style="margin: 0">未勾选时展示全部实例聚合；勾选后仅查询所选实例。</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import PaginationBar from "./PaginationBar.vue";

export interface MachineOption {
  instance: string;
  /** 该实例的参考数值（如窗口内合计）；没有这个概念时不传，不显示数字。 */
  value?: number;
}

const props = withDefaults(defineProps<{
  machines: MachineOption[];
  modelValue: string[];
  /** 不传时用简洁说明。 */
  hint?: string;
  align?: "left" | "right";
  pageSize?: number;
  showPager?: boolean;
}>(), {
  align: "left",
  pageSize: 6,
  showPager: true,
});
const emit = defineEmits<{ "update:modelValue": [string[]] }>();

const rootRef = ref<HTMLElement | null>(null);
const searchInputRef = ref<HTMLInputElement | null>(null);
const open = ref(false);
const q = ref("");
const page = ref(1);
const selected = computed(() => props.modelValue);

const filtered = computed(() => {
  const keyword = q.value.trim().toLowerCase();
  return keyword ? props.machines.filter((m) => m.instance.toLowerCase().includes(keyword)) : props.machines;
});

const pagedFiltered = computed(() => {
  if (!props.showPager || filtered.value.length <= props.pageSize) return filtered.value;
  const start = (page.value - 1) * props.pageSize;
  return filtered.value.slice(start, start + props.pageSize);
});

const triggerLabel = computed(() => {
  const total = props.machines.length;
  if (!selected.value.length) return `全部 (${total} 台)`;
  return `已选 ${selected.value.length} / ${total} 台`;
});

watch(q, () => {
  page.value = 1;
});

watch(() => filtered.value.length, (len) => {
  const maxPage = Math.max(1, Math.ceil(len / Math.max(1, props.pageSize)));
  if (page.value > maxPage) page.value = maxPage;
});

async function toggleOpen() {
  open.value = !open.value;
  if (open.value) {
    await nextTick();
    searchInputRef.value?.focus();
  }
}

function toggle(instance: string) {
  const next = selected.value.includes(instance)
    ? selected.value.filter((x) => x !== instance)
    : [...selected.value, instance];
  emit("update:modelValue", next);
}

function selectAllFiltered() {
  const merged = new Set([...selected.value, ...filtered.value.map((m) => m.instance)]);
  emit("update:modelValue", [...merged]);
}

function clear() {
  emit("update:modelValue", []);
}

function handleOutside(event: MouseEvent) {
  const target = event.target as Node | null;
  if (open.value && rootRef.value && target && !rootRef.value.contains(target)) {
    open.value = false;
  }
}

function handleKeydown(event: KeyboardEvent) {
  if (event.key === "Escape" && open.value) {
    open.value = false;
  }
}

onMounted(() => {
  if (typeof document !== "undefined") {
    document.addEventListener("mousedown", handleOutside);
    document.addEventListener("keydown", handleKeydown);
  }
});

onUnmounted(() => {
  if (typeof document !== "undefined") {
    document.removeEventListener("mousedown", handleOutside);
    document.removeEventListener("keydown", handleKeydown);
  }
});
</script>
