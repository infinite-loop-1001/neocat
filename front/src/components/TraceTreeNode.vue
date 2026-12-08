<template>
  <li class="trace-node">
    <div class="trace-head" :class="statusClass">
      <span v-if="depth > 0" class="trace-hop-badge">RPC ↘</span>
      <span class="trace-level-badge">L{{ depth }}</span>
      <span class="mono strong">{{ node.service }}</span>
      <span v-if="node.instance" class="mono muted">{{ node.instance }}</span>
      <span v-if="node.availability === 'PRESENT'" class="status success">已收到</span>
      <span v-else-if="node.availability === 'MISSING'" class="status critical">缺失节点</span>
      <span v-else class="status warn">已过期</span>
      <span class="trace-head-id" :title="node.messageId">{{ node.messageId }}</span>
    </div>

    <p v-if="node.reason" class="trace-reason">{{ node.reason }}</p>

    <div v-if="node.spans.length" class="trace-span-wrap">
      <table class="trace-span-table">
        <colgroup>
          <col class="col-hierarchy" />
          <col class="col-category" />
          <col class="col-duration" />
          <col class="col-timeline" />
          <col class="col-status" />
        </colgroup>
        <tbody>
          <tr
            v-for="{ span, depth: spanDepth, hasChildren, isLastSibling, ancestorHasNext, severity, leftPct, widthPct, pctLabel } in decoratedRows"
            :key="span.nodeId"
            class="trace-span-row"
            :class="[`is-${severity}`, { 'is-root': spanDepth === 0 }]"
            :data-depth="spanDepth"
          >
            <td
              class="trace-span-cell"
              :style="{ paddingLeft: `${Math.min(spanDepth, 12) * 18 + 10}px` }"
              :title="span.name"
            >
              <span v-if="spanDepth > 0" class="trace-guides" aria-hidden="true">
                <span
                  v-for="(hasNext, idx) in ancestorHasNext"
                  :key="idx"
                  class="trace-guide-col"
                  :class="{ 'has-trunk': hasNext }"
                />
                <span
                  class="trace-guide-col is-branch"
                  :class="{ 'is-last': isLastSibling }"
                />
              </span>
              <span class="trace-tree-inner">
                <span
                  class="trace-node-glyph"
                  :class="{ 'is-parent': hasChildren }"
                  aria-hidden="true"
                >
                  {{ glyphOf(span, hasChildren) }}
                </span>
                <span class="trace-span-name">{{ span.name }}</span>
              </span>
            </td>

            <td>
              <span class="trace-cat-tag">{{ span.category }}</span>
            </td>

            <td class="trace-dur-cell">
              <template v-if="span.kind === 'EVENT'">
                <span class="muted">—</span>
              </template>
              <template v-else>
                <span class="trace-dur-ms">{{ span.durationMs }} ms</span>
                <span v-if="effectiveRootMs > 0" class="trace-dur-pct">{{ pctLabel }}</span>
              </template>
            </td>

            <td>
              <div class="trace-bar-track" :title="barTitle(span, pctLabel)">
                <span
                  v-if="span.kind === 'EVENT'"
                  class="trace-event-dot"
                  :style="{ left: `${leftPct}%` }"
                />
                <span
                  v-else
                  class="trace-bar-fill"
                  :style="{ left: `${leftPct}%`, width: `${widthPct}%` }"
                />
              </div>
            </td>

            <td>
              <div class="trace-status-cell">
                <span v-if="severity === 'critical'" class="status critical">慢 · 异常</span>
                <span v-else-if="severity === 'error'" class="status danger">失败</span>
                <span v-else-if="severity === 'slow'" class="status warn">慢</span>
                <span v-else class="status success">成功</span>
                <span
                  v-if="span.detail"
                  class="trace-detail-text"
                  :title="span.detail"
                >
                  {{ span.detail }}
                </span>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <ul v-if="node.children.length" class="trace-children">
      <TraceTreeNode
        v-for="child in node.children"
        :key="child.messageId"
        :node="child"
        :depth="depth + 1"
        :root-duration-ms="effectiveRootMs"
        :slow-thresholds="slowThresholds"
      />
    </ul>
  </li>
</template>

<script setup lang="ts">
import { computed } from "vue";
import type { TraceNodeModel, TraceSpan } from "../mock/model";
import {
  classifySpanSeverity,
  DEFAULT_SLOW_THRESHOLDS,
  traceSpanRows,
  type SlowThresholds,
  type SpanSeverity,
  type TraceSpanRow,
} from "../domain/trace-spans";

const props = defineProps<{
  node: TraceNodeModel;
  depth: number;
  rootDurationMs?: number;
  slowThresholds?: SlowThresholds;
}>();

const spanRows = computed(() => traceSpanRows(props.node.spans));

const effectiveRootMs = computed(() => {
  if (props.rootDurationMs && props.rootDurationMs > 0) return props.rootDurationMs;
  return props.node.spans.reduce((max, s) => Math.max(max, s.durationMs ?? 0), 0);
});

const thresholds = computed(() => props.slowThresholds ?? DEFAULT_SLOW_THRESHOLDS ?? { url: 1000, sql: 100, call: 500, cache: 50 });

interface DecoratedRow extends TraceSpanRow {
  severity: SpanSeverity;
  leftPct: number;
  widthPct: number;
  pctLabel: string;
}

const decoratedRows = computed<DecoratedRow[]>(() => {
  const total = effectiveRootMs.value;
  return spanRows.value.map((row) => {
    const dur = Math.max(0, row.span.durationMs ?? 0);
    const ratio = total > 0 ? Math.min(1, dur / total) : 0;
    const rawLeft = total > 0 ? Math.min(96, ((row.relOffsetMs ?? 0) / total) * 100) : 0;
    const widthPct = total > 0 ? Math.max(1.5, Math.min(100 - rawLeft, ratio * 100)) : 0;
    const pct = ratio * 100;
    const pctLabel = pct >= 99.95 ? "100%" : `${pct.toFixed(1)}%`;
    const severity = typeof classifySpanSeverity === "function"
      ? classifySpanSeverity(row.span, row.depth, total, thresholds.value)
      : row.span.status && row.span.status !== "0" ? "error" : "normal";
    return {
      ...row,
      severity,
      leftPct: rawLeft,
      widthPct,
      pctLabel,
    };
  });
});

function glyphOf(span: TraceSpan, hasChildren: boolean): string {
  if (hasChildren) return "−";
  if (span.kind === "EVENT") return "○";
  if (span.kind === "REMOTE_CALL" || span.category?.toUpperCase() === "CALL") return "↗";
  return "▪";
}

function barTitle(span: TraceSpan, pctLabel: string): string {
  if (span.kind === "EVENT") return `${span.name} · Event`;
  return `${span.name} · ${span.durationMs} ms (${pctLabel})`;
}

const statusClass = computed(() => {
  switch (props.node.availability) {
    case "MISSING":
      return "is-missing";
    case "EXPIRED":
      return "is-expired";
    default:
      return "is-present";
  }
});
</script>
