<template>
  <div v-if="open" class="modal-backdrop" @click.self="emitCancel">
    <div class="modal" role="dialog" aria-modal="true" :aria-label="title">
      <h3>{{ title }}</h3>
      <p v-if="message" class="muted" style="margin: 0">{{ message }}</p>
      <div v-if="mode === 'prompt'" class="form-field">
        <label v-if="inputLabel" class="field-label" :for="inputId">{{ inputLabel }}</label>
        <input
          :id="inputId"
          ref="inputRef"
          v-model="draft"
          class="field"
          :placeholder="inputPlaceholder"
          @keydown.enter.prevent="emitConfirm"
          @keydown.escape.prevent="emitCancel"
        />
      </div>
      <p v-if="error" class="form-error">{{ error }}</p>
      <div class="modal-actions">
        <button class="btn btn-ghost" type="button" :disabled="busy" @click="emitCancel">
          {{ cancelText }}
        </button>
        <button
          class="btn"
          :class="danger ? 'btn-danger' : 'btn-primary'"
          type="button"
          :disabled="busy || (mode === 'prompt' && required && !draft.trim())"
          @click="emitConfirm"
        >
          {{ confirmText }}
        </button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref, useId, watch } from "vue";

const props = withDefaults(defineProps<{
  open: boolean;
  title: string;
  message?: string;
  mode?: "confirm" | "prompt";
  inputLabel?: string;
  inputPlaceholder?: string;
  initialValue?: string;
  required?: boolean;
  confirmText?: string;
  cancelText?: string;
  danger?: boolean;
  busy?: boolean;
  error?: string;
}>(), {
  mode: "confirm",
  confirmText: "确认",
  cancelText: "取消",
  required: true,
  danger: false,
  busy: false,
  initialValue: "",
});

const emit = defineEmits<{
  confirm: [value: string];
  cancel: [];
}>();

const inputId = `confirm-input-${useId()}`;
const inputRef = ref<HTMLInputElement | null>(null);
const draft = ref(props.initialValue);

watch(() => props.open, async (isOpen) => {
  if (isOpen) {
    draft.value = props.initialValue ?? "";
    if (props.mode === "prompt") {
      await nextTick();
      inputRef.value?.focus();
      inputRef.value?.select();
    }
  }
});

function emitConfirm() {
  if (props.busy) return;
  if (props.mode === "prompt" && props.required && !draft.value.trim()) return;
  emit("confirm", draft.value.trim());
}

function emitCancel() {
  if (props.busy) return;
  emit("cancel");
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === "Escape" && props.open && !props.busy) {
    emitCancel();
  }
}

onMounted(() => {
  if (typeof document !== "undefined") document.addEventListener("keydown", onKeydown);
});
onUnmounted(() => {
  if (typeof document !== "undefined") document.removeEventListener("keydown", onKeydown);
});
</script>
