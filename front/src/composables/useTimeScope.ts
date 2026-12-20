import { ref } from "vue";
import { currentHourScope, initialTimeSelection } from "../api/time-range";

/**
 * 跨路由共享的时间范围状态（会话内存态）。
 * 切换 Transaction / Event / Problem / Heartbeat / Dependency / Dashboard 时保持同一时间窗口。
 */
const initial = currentHourScope();
const sharedRange = ref(initial.range);
const sharedBucketSeconds = ref(initial.bucketSeconds);

export function useTimeScope() {
  function setScope(next: { range: string; bucketSeconds?: number }) {
    if (next.range) sharedRange.value = next.range;
    if (next.bucketSeconds !== undefined) sharedBucketSeconds.value = next.bucketSeconds;
  }

  function resolveInitial(rawQueryRange?: string): { range: string; bucketSeconds: number } {
    if (rawQueryRange) {
      const sel = initialTimeSelection(rawQueryRange, Date.now());
      sharedRange.value = sel.range;
      return { range: sel.range, bucketSeconds: sharedBucketSeconds.value };
    }
    return { range: sharedRange.value, bucketSeconds: sharedBucketSeconds.value };
  }

  function resetToCurrentHour() {
    const cur = currentHourScope();
    sharedRange.value = cur.range;
    sharedBucketSeconds.value = cur.bucketSeconds;
    return cur;
  }

  return {
    range: sharedRange,
    bucketSeconds: sharedBucketSeconds,
    setScope,
    resolveInitial,
    resetToCurrentHour,
  };
}
