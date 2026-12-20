<template>
  <div v-if="open" class="slide-drawer-backdrop" @click.self="emit('close')">
    <aside class="slide-drawer" role="dialog" aria-modal="true" :aria-label="title" :style="{ width }">
      <header class="slide-drawer-head">
        <div style="min-width: 0">
          <h3 style="overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ title }}</h3>
          <p v-if="subtitle" class="muted small mono" style="margin: 2px 0 0">{{ subtitle }}</p>
        </div>
        <button class="icon-button" type="button" aria-label="关闭抽屉" @click="emit('close')">×</button>
      </header>

      <div class="slide-drawer-body">
        <slot />
      </div>

      <footer v-if="$slots.footer" class="slide-drawer-foot">
        <slot name="footer" />
      </footer>
    </aside>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from "vue";

const props = withDefaults(defineProps<{
  open: boolean;
  title: string;
  subtitle?: string;
  width?: string;
}>(), {
  width: "min(540px, 94vw)",
});

const emit = defineEmits<{ close: [] }>();

function onKeydown(event: KeyboardEvent) {
  if (event.key === "Escape" && props.open) {
    emit("close");
  }
}

onMounted(() => {
  if (typeof document !== "undefined") document.addEventListener("keydown", onKeydown);
});
onUnmounted(() => {
  if (typeof document !== "undefined") document.removeEventListener("keydown", onKeydown);
});
</script>
