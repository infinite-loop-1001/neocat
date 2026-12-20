<template>
  <figure class="chart">
    <figcaption v-if="caption" class="chart-caption">{{ caption }}</figcaption>
    <v-chart v-if="series.length" class="chart-canvas" :option="option" :update-options="{ notMerge: true }" autoresize />
    <p v-else class="empty">没有可展示的数据</p>
    <p class="chart-note">缺口以断线表示。</p>
  </figure>
</template>

<script setup lang="ts">
import { computed } from "vue";
import VChart from "vue-echarts";
import { use } from "echarts/core";
import { CanvasRenderer } from "echarts/renderers";
import { LineChart } from "echarts/charts";
import { GridComponent, LegendComponent, TooltipComponent, MarkLineComponent } from "echarts/components";
import { toChartValue, type Point } from "../api/types";

use([CanvasRenderer, LineChart, GridComponent, LegendComponent, TooltipComponent, MarkLineComponent]);

export interface ChartSeries {
  name: string;
  points: Point[];
  color?: string;
  lineType?: "solid" | "dashed";
  /** 多曲线提示的区分前缀（如「日环比」）；不传则该行只有数值。 */
  tooltipLabel?: string;
}

const props = defineProps<{
  series: ChartSeries[];
  caption?: string;
  /** Empty-response axis only; never creates data points. */
  axisTimes?: number[];
  thresholdLines?: { direction: string; value: number }[];
}>();

function formatTime(ms: number): string {
  return new Date(ms).toLocaleString("zh-CN", { hour12: false });
}

/** 顶部时间使用当前横轴的桶起点，格式不依赖 locale 的分隔符。 */
function formatTooltipTime(ms: number): string {
  const date = new Date(ms);
  const pad = (value: number) => String(value).padStart(2, "0");
  return `${String(date.getFullYear()).padStart(4, "0")}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
}

const HEX_COLOR = /^#[0-9a-fA-F]{3,8}$/;

function tooltipSwatch(color?: string): string {
  if (!color || !HEX_COLOR.test(color)) return "";
  return `<span style="display:inline-block;width:8px;height:8px;background:${color};margin-right:6px;vertical-align:middle"></span>`;
}

const option = computed(() => ({
  grid: { left: 56, right: 24, top: props.thresholdLines?.length || props.series.length > 1 ? 40 : 24, bottom: 44 },
  tooltip: {
    trigger: "axis",
    backgroundColor: "#eff2f6",
    borderColor: "#1d222b",
    borderWidth: 1,
    padding: [8, 10],
    extraCssText: "box-shadow: none; border-radius: 2px;",
    textStyle: {
      color: "#161a22",
      fontFamily: "IBM Plex Mono, SF Mono, Menlo, monospace",
      fontSize: 12,
    },
    axisPointer: {
      type: "line",
      lineStyle: { color: "#858e9e", type: "solid", width: 1 },
    },
    formatter: (params: { seriesName: string; dataIndex: number }[]) => {
      if (!params.length) return "";
      // params 可能只含历史线（当前线被图例隐藏），不能拿历史桶日期作标题。
      const index = params[0].dataIndex;
      const axisTime = props.series[0]?.points[index]?.bucketStart ?? props.axisTimes?.[index];
      const rows = params.map((p) => {
        const source = props.series.find((s) => s.name === p.seriesName);
        const point = source?.points[p.dataIndex];
        const swatch = tooltipSwatch(source?.color);
        const label = source?.tooltipLabel ? `${source.tooltipLabel} ` : "";
        const valueText = point && point.value !== null ? String(point.value) : "缺口";
        // 统计项名与质量说明不进提示：图例已给上下文，缺口语义由断线表达。
        return `${swatch}${label}${valueText}`;
      });
      if (axisTime !== undefined) rows.unshift(formatTooltipTime(axisTime));
      return rows.join("<br/>");
    },
  },
  legend: props.series.length > 1
    ? {
        type: "scroll",
        left: 56,
        right: 24,
        itemGap: 14,
        textStyle: { fontSize: 11, color: "#3b4250", fontFamily: "IBM Plex Mono, monospace" },
      }
    : undefined,
  xAxis: {
    type: "category",
    data: (props.series[0]?.points.length
      ? props.series[0].points.map((p) => p.bucketStart) : props.axisTimes ?? []).map(formatTime),
    axisLine: { lineStyle: { color: "#b8c0cc" } },
    axisTick: { lineStyle: { color: "#b8c0cc" } },
    axisLabel: { fontSize: 11, color: "#5c6575", fontFamily: "IBM Plex Mono, monospace", hideOverlap: true },
  },
  yAxis: {
    type: "value",
    scale: true,
    axisLine: { show: true, lineStyle: { color: "#b8c0cc" } },
    axisTick: { show: true, lineStyle: { color: "#b8c0cc" } },
    splitLine: { lineStyle: { color: "#d5dce6", type: "solid" } },
    axisLabel: { fontSize: 11, color: "#5c6575", fontFamily: "IBM Plex Mono, monospace" },
    ...(props.axisTimes && !props.series.some((s) => s.points.some((p) => toChartValue(p) !== null))
      ? { min: 0, max: 1, interval: 0.25, axisLine: { show: true, lineStyle: { color: "#b8c0cc" } } } : {}),
  },
  series: props.series.map((s) => ({
    name: s.name,
    type: "line",
    // 缺口保持 null，使折线断开而不是落到 0（PRD 03 §5）
    data: s.points.map(toChartValue),
    connectNulls: false,
    symbol: "circle",
    symbolSize: 4,
    showSymbol: true,
    itemStyle: { color: s.color },
    lineStyle: { width: 2, color: s.color, type: "solid" },
    markLine: props.thresholdLines?.length
      ? {
          silent: true,
          symbol: "none",
          lineStyle: { color: "#b91c1c", type: "dashed", width: 1.5 },
          label: { color: "#b91c1c", fontFamily: "IBM Plex Mono, monospace", fontSize: 11 },
          data: props.thresholdLines.map((line) => ({ yAxis: line.value, name: line.direction })),
        }
      : undefined,
  })),
}));
</script>
