import { bucketSecondsForSpan, initialTimeSelection, parseSpan, quickTimeBounds, stepForward } from "./time-range";

/** Axis-only timestamps for an empty response. Never creates observations or values. */
export function emptyChartAxis(range: string, now: number): number[] {
  const span = parseSpan(range);
  if (span) {
    return axisPoints(span.from, span.to, bucketSecondsForSpan(span.to - span.from));
  }
  const selection = initialTimeSelection(range, now);
  const fixed = /^(HOUR|DAY|WEEK|MONTH):/.test(selection.range);
  const bounds = fixed
    ? { from: selection.start, to: stepForward(selection.start, selection.step, 1) }
    : quickTimeBounds(selection.range, now);
  return axisPoints(bounds.from, bounds.to, selection.bucketSeconds);
}

function axisPoints(rawFrom: number, rawTo: number, bucketSeconds: number): number[] {
  const step = bucketSeconds * 1000;
  const from = step >= 86_400_000
    ? new Date(new Date(rawFrom).setHours(0, 0, 0, 0)).getTime()
    : Math.floor(rawFrom / step) * step;
  const count = Math.max(1, Math.ceil((rawTo - from) / step));
  return Array.from({ length: count }, (_, index) => from + index * step);
}
