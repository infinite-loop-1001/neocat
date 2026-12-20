<template>
  <div class="page-header">
    <div class="page-header-left">
      <slot name="leading" />
      <h2>{{ title }}</h2>
      <span v-if="breadcrumb" class="panel-breadcrumb">{{ breadcrumb }}</span>
      <slot name="meta" />
    </div>
    <div class="page-header-right">
      <slot />
    </div>
  </div>
</template>

<script setup lang="ts">
defineProps<{
  title: string;
  breadcrumb?: string;
}>();
</script>
