const HOUR_MS = 3_600_000;
const MINUTE_MS = 60_000;

export function currentHourStartMs(nowMs = Date.now()): number {
  return Math.floor(nowMs / HOUR_MS) * HOUR_MS;
}

/**
 * 确保当前时刻已进入本自然小时至少 `minElapsedMs`，避免整点刚过 0 秒时
 * 无法在当前小时内构造安全的过去样本时间戳。
 */
export async function ensureSafeCurrentHourWindow(minElapsedMs = 3_000): Promise<{
  hourStartMs: number;
  nowMs: number;
}> {
  let nowMs = Date.now();
  let hourStartMs = currentHourStartMs(nowMs);
  const elapsed = nowMs - hourStartMs;
  if (elapsed < minElapsedMs) {
    await new Promise((resolve) => setTimeout(resolve, minElapsedMs - elapsed + 100));
    nowMs = Date.now();
    hourStartMs = currentHourStartMs(nowMs);
  }
  return { hourStartMs, nowMs };
}

/**
 * 在当前自然小时内生成 `count` 个严格递增、且位于安全过去区间的时间戳，
 * 保证全部落在当前小时桶内，既不跨到上一小时也不进入未来。
 */
export function safeCurrentHourTimestamps(count: number, preferredStepMs = 100): number[] {
  if (count <= 0) {
    return [];
  }
  const nowMs = Date.now();
  const hourStartMs = currentHourStartMs(nowMs);
  const minTs = hourStartMs + 500;
  const maxTs = Math.max(minTs + count, nowMs - 1_000);
  const availableSpan = Math.max(1, maxTs - minTs);
  const stepMs =
    count === 1
      ? 0
      : Math.max(1, Math.min(preferredStepMs, Math.floor(availableSpan / (count - 1))));

  const firstTs = Math.max(minTs, maxTs - stepMs * (count - 1));
  return Array.from({ length: count }, (_, idx) => firstTs + idx * stepMs);
}

/**
 * 返回当前自然小时内的单个安全过去时间戳。
 */
export function safeCurrentHourTimestamp(offsetBackMs = 1_500): number {
  const nowMs = Date.now();
  const hourStartMs = currentHourStartMs(nowMs);
  return Math.max(hourStartMs + 500, nowMs - offsetBackMs);
}

/**
 * 返回当前分钟桶的安全边界信息（起点、终点、以及桶内两个递增时间戳）。
 */
export function safeMinuteBucketTimestamps(nowMs = Date.now()): {
  bucketStartMs: number;
  bucketEndMs: number;
  earlierTs: number;
  laterTs: number;
} {
  const hourStartMs = currentHourStartMs(nowMs);
  const safeNow = Math.max(hourStartMs + 1_500, nowMs - 1_000);
  const bucketStartMs = Math.floor(safeNow / MINUTE_MS) * MINUTE_MS;
  const bucketEndMs = bucketStartMs + MINUTE_MS;
  const maxInBucket = Math.min(bucketEndMs - 500, safeNow);
  const laterTs = Math.max(bucketStartMs + 200, maxInBucket);
  const earlierTs = Math.max(bucketStartMs + 100, laterTs - 100);
  return { bucketStartMs, bucketEndMs, earlierTs, laterTs };
}
