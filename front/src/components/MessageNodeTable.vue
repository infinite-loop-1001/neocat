<template>
  <div class="trace-node-wrap">
    <table class="trace-node-table">
      <colgroup>
        <col class="col-hierarchy" />
        <col class="col-category" />
        <col class="col-duration" />
        <col class="col-timeline" />
        <col class="col-status" />
      </colgroup>
      <tbody>
        <tr
          v-for="row in decoratedRows"
          :key="row.rowKey"
          class="trace-node-row"
          :class="[
            `is-${row.severity}`,
            {
              'is-root': row.depth === 0,
              'is-service-hop': crossService && row.isServiceHop,
              'is-placeholder': row.isPlaceholder,
              'is-focused': Boolean(
                (selectedRowKey && row.rowKey === selectedRowKey)
                || (focusMessageId && row.node.treeRoot && row.node.messageId === focusMessageId)
              ),
              'clickable-row': selectable,
            },
          ]"
          :data-depth="row.depth"
          @click="selectable ? $emit('select', row) : undefined"
        >
          <td
            class="trace-node-cell"
            :style="{ paddingLeft: `${Math.min(row.depth, 12) * 18 + 10}px` }"
            :title="rowTitle(row)"
          >
            <span v-if="row.depth > 0" class="trace-guides" aria-hidden="true">
              <span
                v-for="(hasNext, idx) in row.ancestorHasNext"
                :key="idx"
                class="trace-guide-col"
                :class="{ 'has-trunk': hasNext }"
              />
              <span
                class="trace-guide-col is-branch"
                :class="{ 'is-last': row.isLastSibling }"
              />
            </span>

            <span class="trace-tree-inner">
              <button
                v-if="row.hasChildren"
                class="trace-node-glyph is-parent is-toggle"
                type="button"
                :aria-label="row.collapsed ? '展开子节点' : '折叠子节点'"
                @click.stop="$emit('toggle', row.rowKey)"
              >
                {{ row.collapsed ? "+" : "−" }}
              </button>
              <span v-else class="trace-node-glyph" aria-hidden="true">
                {{ glyphOf(row) }}
              </span>

              <span v-if="crossService && row.isServiceHop" class="trace-hop-badge">RPC ↘</span>

              <span
                v-if="crossService && row.node.treeRoot && row.node.service"
                class="trace-service-badge"
                :class="row.isPlaceholder ? `is-${row.node.availability.toLowerCase()}` : ''"
              >
                {{ row.node.service }}
              </span>

              <span class="trace-node-name">
                {{ row.isPlaceholder ? `${row.node.service || row.node.name}` : row.node.name }}
              </span>

              <button
                v-if="crossService && row.node.treeRoot && !row.isPlaceholder && row.node.messageId"
                class="trace-tree-link"
                type="button"
                title="只看该服务的独立 MessageTree"
                @click.stop="$emit('openMessageTree', row.node.messageId)"
              >
                单服务树
              </button>
            </span>
          </td>

          <td>
            <span class="trace-cat-tag">{{ row.isPlaceholder ? row.node.availability : row.node.category }}</span>
          </td>

          <td class="trace-dur-cell">
            <template v-if="row.node.kind === 'EVENT' || row.isPlaceholder">
              <span class="muted">—</span>
            </template>
            <template v-else>
              <span class="trace-dur-ms">{{ row.node.durationMs }} ms</span>
              <span v-if="effectiveRootMs > 0" class="trace-dur-pct">{{ row.pctLabel }}</span>
            </template>
          </td>

          <td>
            <span
              v-if="row.node.kind === 'EVENT' && (!row.node.durationMs || row.node.durationMs <= 0)"
              class="trace-zero-dash"
            >—</span>
            <div v-else class="trace-bar-track" :title="barTitle(row)">
              <span
                v-if="row.isPlaceholder"
                class="trace-placeholder-mark"
                :style="{ left: `${row.leftPct}%` }"
              />
              <span
                v-else
                class="trace-bar-fill"
                :style="{ left: `${row.leftPct}%`, width: `${row.widthPct}%` }"
              />
            </div>
          </td>

          <td>
            <div class="trace-status-cell">
              <span v-if="row.node.availability === 'MISSING'" class="status critical">缺失节点</span>
              <span v-else-if="row.node.availability === 'EXPIRED'" class="status warn">已过期</span>
              <span v-else-if="row.severity === 'critical'" class="status critical">慢 · 异常</span>
              <span v-else-if="row.severity === 'error'" class="status danger">失败</span>
              <span v-else-if="row.severity === 'slow'" class="status warn">慢</span>
              <span v-else class="status success">成功</span>
              <span
                v-if="row.node.reason || row.node.detail"
                class="trace-detail-text"
                :title="row.node.reason || row.node.detail"
              >
                {{ row.node.reason || row.node.detail }}
              </span>
            </div>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<script setup lang="ts">
import { computed } from "vue";
import {
  classifyNodeSeverity,
  DEFAULT_SLOW_THRESHOLDS,
  type NodeSeverity,
  type SlowThresholds,
  type TreeTableRow,
} from "../domain/message-tree";

const props = withDefaults(
  defineProps<{
    rows: TreeTableRow[];
    rootDurationMs?: number;
    slowThresholds?: SlowThresholds;
    crossService?: boolean;
    focusMessageId?: string | null;
    selectable?: boolean;
    selectedRowKey?: string | null;
  }>(),
  {
    rootDurationMs: 0,
    crossService: false,
    focusMessageId: null,
    selectable: false,
    selectedRowKey: null,
  },
);

defineEmits<{
  toggle: [rowKey: string];
  openMessageTree: [messageId: string];
  select: [row: TreeTableRow];
}>();

const effectiveRootMs = computed(() => {
  if (props.rootDurationMs && props.rootDurationMs > 0) return props.rootDurationMs;
  return props.rows.reduce((max, row) => Math.max(max, row.node.durationMs ?? 0), 0);
});

const thresholds = computed(() => props.slowThresholds ?? DEFAULT_SLOW_THRESHOLDS);

interface DecoratedRow extends TreeTableRow {
  severity: NodeSeverity;
  leftPct: number;
  widthPct: number;
  pctLabel: string;
}

const decoratedRows = computed<DecoratedRow[]>(() => {
  const total = effectiveRootMs.value;
  return props.rows.map((row) => {
    const dur = Math.max(0, row.node.durationMs ?? 0);
    const ratio = total > 0 ? Math.min(1, dur / total) : 0;
    const rawLeft = total > 0 ? Math.min(96, ((row.relOffsetMs ?? 0) / total) * 100) : 0;
    const widthPct = total > 0 ? Math.max(1.5, Math.min(100 - rawLeft, ratio * 100)) : 0;
    const pct = ratio * 100;
    const pctLabel = pct >= 99.95 ? "100%" : `${pct.toFixed(1)}%`;
    const severity = classifyNodeSeverity(row.node, row.depth, total, thresholds.value);
    return {
      ...row,
      severity,
      leftPct: rawLeft,
      widthPct,
      pctLabel,
    };
  });
});

function glyphOf(row: TreeTableRow): string {
  if (row.isPlaceholder) return "!";
  if (row.node.kind === "EVENT") return "○";
  if (row.node.downstreamService || row.node.category?.toUpperCase() === "CALL") return "↗";
  return "▪";
}

function rowTitle(row: TreeTableRow): string {
  const parts = [row.node.service, row.node.instance, row.node.name].filter(Boolean);
  return parts.join(" · ");
}

function barTitle(row: DecoratedRow): string {
  if (row.isPlaceholder) return row.node.reason || `${row.node.service} · ${row.node.availability}`;
  if (row.node.kind === "EVENT") return `${row.node.name} · Event`;
  return `${row.node.name} · ${row.node.durationMs} ms (${row.pctLabel})`;
}
</script>
