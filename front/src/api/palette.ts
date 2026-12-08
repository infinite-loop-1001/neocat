/**
 * 序列配色（DESIGN.md §2.5）。
 *
 * 在完全无彩色的灰白骨架中，8 个高色相分离度的工程序列色专门留给数据曲线与实例图例；
 * 顺序固定——否则同一实例换个页面就变了颜色，用户无法凭颜色记忆。
 */
export const SERIES_COLORS = [
  "#2563eb",
  "#dc2626",
  "#0d9488",
  "#d97706",
  "#7c3aed",
  "#059669",
  "#db2777",
  "#475569",
];

export function seriesColor(index: number): string {
  return SERIES_COLORS[index % SERIES_COLORS.length];
}
