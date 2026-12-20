import { ref } from "vue";

export type ToastTone = "info" | "success" | "warn" | "danger";

export interface ToastItem {
  id: number;
  message: string;
  tone: ToastTone;
}

const items = ref<ToastItem[]>([]);
let nextId = 1;

export function pushToast(message: string, tone: ToastTone = "info", durationMs = 2800) {
  const id = nextId++;
  items.value = [...items.value, { id, message, tone }];
  if (durationMs > 0 && typeof window !== "undefined") {
    window.setTimeout(() => dismissToast(id), durationMs);
  }
  return id;
}

export function dismissToast(id: number) {
  items.value = items.value.filter((item) => item.id !== id);
}

export function useToast() {
  return {
    items,
    push: pushToast,
    dismiss: dismissToast,
    success: (message: string) => pushToast(message, "success"),
    danger: (message: string) => pushToast(message, "danger", 4000),
    warn: (message: string) => pushToast(message, "warn", 3500),
  };
}
