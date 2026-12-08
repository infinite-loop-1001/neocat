import type { TraceNodeModel, TraceSpan } from "../mock/model";

export interface SlowThresholds {
  url: number;
  sql: number;
  call: number;
  cache: number;
}

export const DEFAULT_SLOW_THRESHOLDS: SlowThresholds = {
  url: 1000,
  sql: 100,
  call: 500,
  cache: 50,
};

export type SpanSeverity = "critical" | "error" | "slow" | "normal";

export interface TraceSpanRow {
  span: TraceSpan;
  depth: number;
  hasChildren: boolean;
  isLastSibling: boolean;
  /** 祖先深度 0..depth-1 是否仍有后续兄弟节点，用于绘制连续竖向主干线。 */
  ancestorHasNext: boolean[];
  /** 相对于本地根的顺序偏移（ms），用于瀑布条展示父子包含关系。 */
  relOffsetMs: number;
}

export interface TraceSummary {
  totalDurationMs: number;
  serviceCount: number;
  maxServiceDepth: number;
  spanCount: number;
  anomalyCount: number;
  servicePath: string[];
  bottleneck: {
    service: string;
    name: string;
    durationMs: number;
    pct: number;
    critical: boolean;
  } | null;
}

/** 按类别匹配平台慢阈值；未匹配的类别回退到通用慢调用阈值。 */
export function slowThresholdFor(
  category: string | undefined,
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): number {
  const key = (category ?? "").toUpperCase();
  if (key === "URL") return thresholds.url;
  if (key === "SQL") return thresholds.sql;
  if (key === "CALL" || key === "REMOTE_CALL") return thresholds.call;
  if (key === "CACHE") return thresholds.cache;
  return thresholds.url;
}

/**
 * 四级严重度分级（DESIGN.md §6.10）：
 * - critical：耗时长 && 异常（最高优先级，全行着重标红）
 * - error：仅异常
 * - slow：仅耗时长
 * - normal：正常
 */
export function classifySpanSeverity(
  span: TraceSpan,
  depth: number,
  rootDurationMs: number,
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): SpanSeverity {
  const isError = span.status !== undefined && span.status !== "0";
  const dur = typeof span.durationMs === "number" ? span.durationMs : 0;
  const threshold = slowThresholdFor(span.category, thresholds);
  const exceedsThreshold = span.kind !== "EVENT" && threshold > 0 && dur >= threshold;
  const highShare =
    span.kind !== "EVENT" && depth > 0 && rootDurationMs > 0 && dur / rootDurationMs >= 0.45 && dur >= 50;
  const isSlow = exceedsThreshold || highShare;

  if (isSlow && isError) return "critical";
  if (isError) return "error";
  if (isSlow) return "slow";
  return "normal";
}

/** 按父节点展开本地调用树；兼容旧的平铺记录，对孤儿或历史环安全降级而不丢节点。 */
export function traceSpanRows(spans: TraceSpan[]): TraceSpanRow[] {
  const ids = new Set(spans.map((span) => span.nodeId));
  const children = new Map<string, TraceSpan[]>();
  const roots: TraceSpan[] = [];
  for (const span of spans) {
    if (!span.parentNodeId || !ids.has(span.parentNodeId)) {
      roots.push(span);
    } else {
      const siblings = children.get(span.parentNodeId) ?? [];
      siblings.push(span);
      children.set(span.parentNodeId, siblings);
    }
  }

  const rows: TraceSpanRow[] = [];
  const visited = new Set<TraceSpan>();

  interface Frame {
    span: TraceSpan;
    depth: number;
    isLastSibling: boolean;
    ancestorHasNext: boolean[];
    relOffsetMs: number;
  }

  const appendRoots = (rootList: TraceSpan[]) => {
    let cursorMs = 0;
    const stack: Frame[] = [];
    for (let i = rootList.length - 1; i >= 0; i--) {
      stack.push({
        span: rootList[i],
        depth: 0,
        isLastSibling: i === rootList.length - 1,
        ancestorHasNext: [],
        relOffsetMs: 0,
      });
    }
    while (stack.length) {
      const frame = stack.pop()!;
      if (visited.has(frame.span)) continue;
      visited.add(frame.span);

      const descendants = (children.get(frame.span.nodeId) ?? []).filter((c) => !visited.has(c));
      const offset = frame.depth === 0 ? cursorMs : frame.relOffsetMs;
      if (frame.depth === 0) {
        cursorMs += Math.max(0, frame.span.durationMs ?? 0);
      }

      rows.push({
        span: frame.span,
        depth: frame.depth,
        hasChildren: descendants.length > 0,
        isLastSibling: frame.isLastSibling,
        ancestorHasNext: frame.ancestorHasNext,
        relOffsetMs: offset,
      });

      if (descendants.length) {
        const parentDur = Math.max(0, frame.span.durationMs ?? 0);
        const childDurSum = descendants.reduce((sum, item) => sum + Math.max(0, item.durationMs ?? 0), 0);
        const scale = childDurSum > parentDur && parentDur > 0 ? parentDur / childDurSum : 1;
        const childOffsets: number[] = [];
        let childCursor = offset;
        for (const child of descendants) {
          childOffsets.push(childCursor);
          childCursor += Math.max(0, child.durationMs ?? 0) * scale;
        }
        // 深链（10,000 层）避免 O(n^2) 数组拷贝：超出展示深度上限 12 后复用同一引导数组。
        const nextAncestors =
          frame.depth === 0
            ? []
            : frame.ancestorHasNext.length < 12
              ? [...frame.ancestorHasNext, !frame.isLastSibling]
              : frame.ancestorHasNext;
        for (let i = descendants.length - 1; i >= 0; i--) {
          stack.push({
            span: descendants[i],
            depth: frame.depth + 1,
            isLastSibling: i === descendants.length - 1,
            ancestorHasNext: nextAncestors,
            relOffsetMs: childOffsets[i],
          });
        }
      }
    }
  };

  appendRoots(roots);
  const remaining = spans.filter((span) => !visited.has(span));
  if (remaining.length) appendRoots(remaining);
  return rows;
}

/** 汇总整棵分布式 Trace 树的总耗时、服务层级、异常计数与核心慢+异常瓶颈。 */
export function summarizeTrace(
  nodes: TraceNodeModel[],
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): TraceSummary {
  let totalDurationMs = 0;
  let serviceCount = 0;
  let maxServiceDepth = 0;
  let spanCount = 0;
  let anomalyCount = 0;
  const servicePath: string[] = [];

  for (const root of nodes) {
    const rootMax = root.spans.reduce((max, s) => Math.max(max, s.durationMs ?? 0), 0);
    totalDurationMs = Math.max(totalDurationMs, rootMax);
  }

  let bottleneck: TraceSummary["bottleneck"] = null;

  const visit = (node: TraceNodeModel, depth: number) => {
    serviceCount += 1;
    maxServiceDepth = Math.max(maxServiceDepth, depth + 1);
    if (node.service && !servicePath.includes(node.service)) {
      servicePath.push(node.service);
    }
    if (node.availability === "MISSING" || node.availability === "EXPIRED") {
      anomalyCount += 1;
    }

    const rows = traceSpanRows(node.spans ?? []);
    spanCount += rows.length;
    for (const row of rows) {
      const sev = classifySpanSeverity(row.span, row.depth, totalDurationMs, thresholds);
      if (sev === "critical" || sev === "error") {
        anomalyCount += 1;
      }
      if (sev === "critical") {
        const dur = row.span.durationMs ?? 0;
        const pct = totalDurationMs > 0 ? Math.min(100, (dur / totalDurationMs) * 100) : 0;
        if (!bottleneck || dur > bottleneck.durationMs) {
          bottleneck = {
            service: node.service,
            name: row.span.name,
            durationMs: dur,
            pct,
            critical: true,
          };
        }
      }
    }

    for (const child of node.children ?? []) {
      visit(child, depth + 1);
    }
  };

  nodes.forEach((n) => visit(n, 0));

  return {
    totalDurationMs,
    serviceCount,
    maxServiceDepth,
    spanCount,
    anomalyCount,
    servicePath,
    bottleneck,
  };
}
