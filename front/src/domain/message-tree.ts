import type { MessageNode, TraceNodeModel } from "../mock/model";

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

export type NodeSeverity = "critical" | "error" | "slow" | "normal";

export interface TreeTableNode {
  nodeId: string;
  parentNodeId?: string | null;
  messageId?: string;
  service?: string;
  instance?: string;
  kind: string;
  category: string;
  name: string;
  status: string;
  timestamp?: number;
  durationMs: number;
  detail: string;
  downstreamService?: string | null;
  availability: "PRESENT" | "MISSING" | "EXPIRED";
  reason?: string | null;
  treeRoot: boolean;
}

export interface TreeTableRow {
  rowKey: string;
  node: TreeTableNode;
  depth: number;
  hasChildren: boolean;
  collapsed: boolean;
  isLastSibling: boolean;
  /** 祖先深度 0..depth-1 是否仍有后续兄弟节点，用于绘制连续竖向主干线。 */
  ancestorHasNext: boolean[];
  /** 相对于当前视图根起点的偏移（ms），用于瀑布条展示父子包含关系。 */
  relOffsetMs: number;
  /** 跨服务跳入新 MessageTree 根节点。 */
  isServiceHop: boolean;
  /** 缺失或过期占位子树。 */
  isPlaceholder: boolean;
}

export interface MessageTreeSummary {
  totalDurationMs: number;
  nodeCount: number;
  anomalyCount: number;
  bottleneck: {
    service: string;
    name: string;
    durationMs: number;
    pct: number;
    critical: boolean;
  } | null;
}

export interface TraceSummary {
  totalDurationMs: number;
  serviceCount: number;
  messageTreeCount: number;
  maxDepth: number;
  nodeCount: number;
  anomalyCount: number;
  missingTrees: number;
  expiredTrees: number;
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
  if (key === "CALL") return thresholds.call;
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
export function classifyNodeSeverity(
  node: Pick<TreeTableNode, "kind" | "category" | "status" | "durationMs" | "availability">,
  depth: number,
  rootDurationMs: number,
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): NodeSeverity {
  if (node.availability === "MISSING") return "error";
  if (node.availability === "EXPIRED") return "slow";

  const isError = node.status !== undefined && node.status !== "0";
  const dur = typeof node.durationMs === "number" ? node.durationMs : 0;
  const threshold = slowThresholdFor(node.category, thresholds);
  const exceedsThreshold = node.kind !== "EVENT" && threshold > 0 && dur >= threshold;
  const highShare =
    node.kind !== "EVENT" && depth > 0 && rootDurationMs > 0 && dur / rootDurationMs >= 0.45 && dur >= 50;
  const isSlow = exceedsThreshold || highShare;

  if (isSlow && isError) return "critical";
  if (isError) return "error";
  if (isSlow) return "slow";
  return "normal";
}

/** 迭代展开单棵 MessageTree 的本地消息节点；兼容乱序、孤儿、环与超深树。 */
export function messageTreeRows(
  nodes: MessageNode[],
  options: { service?: string; instance?: string; messageId?: string; collapsedKeys?: ReadonlySet<string> } = {},
): TreeTableRow[] {
  const ids = new Set(nodes.map((node) => node.nodeId));
  const children = new Map<string, MessageNode[]>();
  const roots: MessageNode[] = [];
  for (const node of nodes) {
    if (!node.parentNodeId || !ids.has(node.parentNodeId)) {
      roots.push(node);
    } else {
      const siblings = children.get(node.parentNodeId) ?? [];
      siblings.push(node);
      children.set(node.parentNodeId, siblings);
    }
  }

  const collapsedKeys = options.collapsedKeys ?? new Set<string>();
  const rows: TreeTableRow[] = [];
  const visited = new Set<MessageNode>();

  interface Frame {
    node: MessageNode;
    depth: number;
    isLastSibling: boolean;
    ancestorHasNext: boolean[];
    relOffsetMs: number;
  }

  const appendRoots = (rootList: MessageNode[]) => {
    let cursorMs = 0;
    const stack: Frame[] = [];
    for (let i = rootList.length - 1; i >= 0; i--) {
      stack.push({
        node: rootList[i],
        depth: 0,
        isLastSibling: i === rootList.length - 1,
        ancestorHasNext: [],
        relOffsetMs: 0,
      });
    }
    while (stack.length) {
      const frame = stack.pop()!;
      if (visited.has(frame.node)) continue;
      visited.add(frame.node);

      const descendants = (children.get(frame.node.nodeId) ?? []).filter((c) => !visited.has(c));
      const offset = frame.depth === 0 ? cursorMs : frame.relOffsetMs;
      if (frame.depth === 0) {
        cursorMs += Math.max(0, frame.node.durationMs ?? 0);
      }

      const rowKey = `${options.messageId ?? "local"}:${frame.node.nodeId}`;
      const collapsed = descendants.length > 0 && collapsedKeys.has(rowKey);

      rows.push({
        rowKey,
        node: {
          ...frame.node,
          service: options.service,
          instance: options.instance,
          messageId: options.messageId,
          availability: "PRESENT",
          reason: null,
          treeRoot: frame.depth === 0,
        },
        depth: frame.depth,
        hasChildren: descendants.length > 0,
        collapsed,
        isLastSibling: frame.isLastSibling,
        ancestorHasNext: frame.ancestorHasNext,
        relOffsetMs: offset,
        isServiceHop: false,
        isPlaceholder: false,
      });

      if (descendants.length && !collapsed) {
        const parentDur = Math.max(0, frame.node.durationMs ?? 0);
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
            node: descendants[i],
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
  const remaining = nodes.filter((node) => !visited.has(node));
  if (remaining.length) appendRoots(remaining);
  return rows;
}

/** 迭代展开 Tree Merge 后的跨服务调用链；下游 MessageTree 直接嵌在对应上游 CALL Transaction 下方。 */
export function traceTreeRows(
  roots: TraceNodeModel[],
  collapsedKeys: ReadonlySet<string> = new Set<string>(),
): TreeTableRow[] {
  const rows: TreeTableRow[] = [];
  if (!roots.length) return rows;

  const validStarts = roots.map((r) => r.timestamp).filter((t) => typeof t === "number" && t > 0);
  const traceStartMs = validStarts.length ? Math.min(...validStarts) : 0;
  const totalDurationMs = roots.reduce((max, r) => Math.max(max, r.durationMs ?? 0), 0);

  interface Frame {
    node: TraceNodeModel;
    depth: number;
    isLastSibling: boolean;
    ancestorHasNext: boolean[];
    fallbackOffsetMs: number;
    parentDurationMs: number;
  }

  const stack: Frame[] = [];
  for (let i = roots.length - 1; i >= 0; i--) {
    stack.push({
      node: roots[i],
      depth: 0,
      isLastSibling: i === roots.length - 1,
      ancestorHasNext: [],
      fallbackOffsetMs: 0,
      parentDurationMs: totalDurationMs,
    });
  }

  const visited = new Set<TraceNodeModel>();

  while (stack.length) {
    const frame = stack.pop()!;
    if (visited.has(frame.node)) continue;
    visited.add(frame.node);

    const children = (frame.node.children ?? []).filter((c) => !visited.has(c));
    const rowKey = `${frame.node.messageId}:${frame.node.nodeId}`;
    const collapsed = children.length > 0 && collapsedKeys.has(rowKey);

    let offsetMs = frame.fallbackOffsetMs;
    if (traceStartMs > 0 && frame.node.timestamp >= traceStartMs) {
      const delta = frame.node.timestamp - traceStartMs;
      if (totalDurationMs <= 0 || delta <= totalDurationMs * 1.05) {
        offsetMs = Math.min(totalDurationMs, delta);
      }
    }

    const isPlaceholder = frame.node.availability === "MISSING" || frame.node.availability === "EXPIRED";

    rows.push({
      rowKey,
      node: {
        nodeId: frame.node.nodeId,
        parentNodeId: frame.node.parentNodeId,
        messageId: frame.node.messageId,
        service: frame.node.service,
        instance: frame.node.instance,
        kind: frame.node.kind,
        category: frame.node.category,
        name: frame.node.name,
        status: frame.node.status,
        timestamp: frame.node.timestamp,
        durationMs: frame.node.durationMs,
        detail: frame.node.detail,
        downstreamService: frame.node.downstreamService,
        availability: frame.node.availability,
        reason: frame.node.reason,
        treeRoot: frame.node.treeRoot,
      },
      depth: frame.depth,
      hasChildren: children.length > 0,
      collapsed,
      isLastSibling: frame.isLastSibling,
      ancestorHasNext: frame.ancestorHasNext,
      relOffsetMs: offsetMs,
      isServiceHop: frame.node.treeRoot && frame.depth > 0,
      isPlaceholder,
    });

    if (children.length && !collapsed) {
      const parentDur = Math.max(0, frame.node.durationMs ?? 0);
      const childDurSum = children.reduce((sum, item) => sum + Math.max(0, item.durationMs ?? 0), 0);
      const scale = childDurSum > parentDur && parentDur > 0 ? parentDur / childDurSum : 1;
      const childOffsets: number[] = [];
      let childCursor = offsetMs;
      for (const child of children) {
        childOffsets.push(childCursor);
        // 跨服务跳入子树与上游 CALL 节点几乎同时开始，不累加额外顺序偏移。
        if (!child.treeRoot) {
          childCursor += Math.max(0, child.durationMs ?? 0) * scale;
        }
      }
      const nextAncestors =
        frame.depth === 0
          ? []
          : frame.ancestorHasNext.length < 12
            ? [...frame.ancestorHasNext, !frame.isLastSibling]
            : frame.ancestorHasNext;
      for (let i = children.length - 1; i >= 0; i--) {
        stack.push({
          node: children[i],
          depth: frame.depth + 1,
          isLastSibling: i === children.length - 1,
          ancestorHasNext: nextAncestors,
          fallbackOffsetMs: childOffsets[i],
          parentDurationMs: parentDur,
        });
      }
    }
  }

  return rows;
}

/** 当 Trace 节点总数超过阈值时，默认折叠所有跨服务子树根节点以保护浏览器渲染。 */
export function defaultCollapsedKeys(roots: TraceNodeModel[], maxAutoExpandNodes = 200): Set<string> {
  const allRows = traceTreeRows(roots);
  const collapsed = new Set<string>();
  if (allRows.length <= maxAutoExpandNodes) {
    return collapsed;
  }
  for (const row of allRows) {
    if (row.isServiceHop && row.hasChildren) {
      collapsed.add(row.rowKey);
    }
  }
  return collapsed;
}

/** 汇总单棵本地 MessageTree 的总耗时、节点数、异常数与关键慢+异常瓶颈。 */
export function summarizeMessageTree(
  nodes: MessageNode[],
  service: string,
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): MessageTreeSummary {
  const rows = messageTreeRows(nodes, { service });
  const totalDurationMs = nodes.reduce((max, n) => Math.max(max, n.durationMs ?? 0), 0);
  let anomalyCount = 0;
  let bottleneck: MessageTreeSummary["bottleneck"] = null;

  for (const row of rows) {
    const sev = classifyNodeSeverity(row.node, row.depth, totalDurationMs, thresholds);
    if (sev === "critical" || sev === "error") {
      anomalyCount += 1;
    }
    if (sev === "critical") {
      const dur = row.node.durationMs ?? 0;
      const pct = totalDurationMs > 0 ? Math.min(100, (dur / totalDurationMs) * 100) : 0;
      if (!bottleneck || dur > bottleneck.durationMs) {
        bottleneck = {
          service,
          name: row.node.name,
          durationMs: dur,
          pct,
          critical: true,
        };
      }
    }
  }

  return {
    totalDurationMs,
    nodeCount: rows.length,
    anomalyCount,
    bottleneck,
  };
}

/** 汇总合并后的整棵跨服务 Trace 的总耗时、涉及服务数、消息树数、节点总数与瓶颈。 */
export function summarizeTrace(
  roots: TraceNodeModel[],
  thresholds: SlowThresholds = DEFAULT_SLOW_THRESHOLDS,
): TraceSummary {
  const rows = traceTreeRows(roots);
  const totalDurationMs = roots.reduce((max, n) => Math.max(max, n.durationMs ?? 0), 0);
  const servicePath: string[] = [];
  const messageTreeIds = new Set<string>();
  let maxDepth = 0;
  let anomalyCount = 0;
  let missingTrees = 0;
  let expiredTrees = 0;
  let bottleneck: TraceSummary["bottleneck"] = null;

  for (const row of rows) {
    maxDepth = Math.max(maxDepth, row.depth + 1);
    if (row.node.service && !servicePath.includes(row.node.service)) {
      servicePath.push(row.node.service);
    }
    if (row.node.treeRoot) {
      messageTreeIds.add(row.node.messageId ?? row.rowKey);
      if (row.node.availability === "MISSING") missingTrees += 1;
      if (row.node.availability === "EXPIRED") expiredTrees += 1;
    }

    const sev = classifyNodeSeverity(row.node, row.depth, totalDurationMs, thresholds);
    if (sev === "critical" || sev === "error" || row.node.availability === "EXPIRED") {
      anomalyCount += 1;
    }
    if (sev === "critical") {
      const dur = row.node.durationMs ?? 0;
      const pct = totalDurationMs > 0 ? Math.min(100, (dur / totalDurationMs) * 100) : 0;
      if (!bottleneck || dur > bottleneck.durationMs) {
        bottleneck = {
          service: row.node.service ?? "",
          name: row.node.name,
          durationMs: dur,
          pct,
          critical: true,
        };
      }
    }
  }

  return {
    totalDurationMs,
    serviceCount: servicePath.length,
    messageTreeCount: messageTreeIds.size,
    maxDepth,
    nodeCount: rows.length,
    anomalyCount,
    missingTrees,
    expiredTrees,
    servicePath,
    bottleneck,
  };
}
