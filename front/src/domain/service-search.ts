export interface NamedService {
  name: string;
}

/**
 * 计算服务名与检索词的模糊匹配分值，不匹配返回 null。
 * 优先级：精确匹配 > 前缀匹配 > 连续子串 > 有序字符模糊匹配（支持词边界与连续命中加权）。
 */
export function fuzzyScore(name: string, query: string): number | null {
  const normalizedQuery = query.trim().toLowerCase();
  if (!normalizedQuery) return 0;

  const target = name.toLowerCase();
  if (target === normalizedQuery) return 1000;
  if (target.startsWith(normalizedQuery)) return 800 - target.length;

  const substringIndex = target.indexOf(normalizedQuery);
  if (substringIndex >= 0) {
    return 600 - substringIndex * 4 - target.length;
  }

  let queryIndex = 0;
  let lastMatch = -1;
  let consecutiveBonus = 0;
  let boundaryBonus = 0;
  let gapPenalty = 0;

  for (let i = 0; i < target.length && queryIndex < normalizedQuery.length; i += 1) {
    if (target[i] !== normalizedQuery[queryIndex]) continue;

    if (lastMatch === i - 1) {
      consecutiveBonus += 12;
    } else if (lastMatch >= 0) {
      gapPenalty += (i - lastMatch - 1) * 2;
    }

    if (i === 0 || isWordBoundary(target[i - 1])) {
      boundaryBonus += 10;
    }

    lastMatch = i;
    queryIndex += 1;
  }

  if (queryIndex < normalizedQuery.length) return null;
  return 200 + consecutiveBonus + boundaryBonus - gapPenalty - target.length;
}

function isWordBoundary(ch: string): boolean {
  return ch === "-" || ch === "_" || ch === "." || ch === "/" || ch === " ";
}

/** 按模糊匹配得分倒序过滤服务列表；空关键词时保留原始顺序。 */
export function filterServicesFuzzy<T extends NamedService>(
  services: readonly T[],
  query: string,
): T[] {
  const normalizedQuery = query.trim();
  if (!normalizedQuery) return [...services];

  const scored: Array<{ item: T; score: number; index: number }> = [];
  for (let index = 0; index < services.length; index += 1) {
    const item = services[index];
    const score = fuzzyScore(item.name, normalizedQuery);
    if (score !== null) {
      scored.push({ item, score, index });
    }
  }

  scored.sort((a, b) => b.score - a.score || a.index - b.index);
  return scored.map((entry) => entry.item);
}
