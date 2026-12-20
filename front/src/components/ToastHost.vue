<template>
  <div v-if="items.length" class="toast-stack" role="status" aria-live="polite">
    <div
      v-for="item in items"
      :key="item.id"
      class="toast-item"
      :class="`is-${item.tone}`"
    >
      <span>{{ item.message }}</span>
      <button
        class="icon-button"
        type="button"
        aria-label="关闭提示"
        @click="dismiss(item.id)"
      >×</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { useToast } from "../composables/useToast";

const { items, dismiss } = useToast();
</script>
