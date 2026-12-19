export interface WaitUntilOptions {
  timeoutMs?: number;
  intervalMs?: number;
  description?: string;
}

export async function waitUntil<T, S extends T>(
  fn: () => Promise<T>,
  predicate: (value: T) => value is S,
  options?: WaitUntilOptions,
): Promise<S>;
export async function waitUntil<T>(
  fn: () => Promise<T>,
  predicate: (value: T) => boolean,
  options?: WaitUntilOptions,
): Promise<T>;
export async function waitUntil<T>(
  fn: () => Promise<T>,
  predicate: (value: T) => boolean,
  options: WaitUntilOptions = {},
): Promise<T> {
  const timeoutMs = options.timeoutMs ?? 12_000;
  const intervalMs = options.intervalMs ?? 300;
  const description = options.description ?? "condition";

  const startedAt = Date.now();
  let lastValue: T | undefined;
  let hasValue = false;
  let lastError: unknown;

  while (Date.now() - startedAt < timeoutMs) {
    try {
      const value = await fn();
      lastValue = value;
      hasValue = true;
      lastError = undefined;
      if (predicate(value)) {
        return value;
      }
    } catch (err) {
      lastError = err;
    }

    const remaining = timeoutMs - (Date.now() - startedAt);
    if (remaining <= 0) {
      break;
    }
    await new Promise((resolve) => setTimeout(resolve, Math.min(intervalMs, remaining)));
  }

  const elapsed = Date.now() - startedAt;
  const detail = hasValue
    ? `lastValue=${safeStringify(lastValue)}`
    : `lastError=${lastError instanceof Error ? lastError.message : String(lastError)}`;
  throw new Error(`waitUntil timed out after ${elapsed}ms waiting for [${description}]; ${detail}`);
}

function safeStringify(value: unknown): string {
  try {
    const text = JSON.stringify(value);
    return text.length > 600 ? `${text.slice(0, 600)}...` : text;
  } catch {
    return String(value);
  }
}
