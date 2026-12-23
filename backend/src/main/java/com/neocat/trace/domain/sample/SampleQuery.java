package com.neocat.trace.domain.sample;

import java.util.Locale;
import java.util.Objects;
import com.neocat.trace.domain.tree.TraceNode;
import com.neocat.trace.domain.tree.TraceTree;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * 取样查询条件（PRD 03 §11）。
 *
 * <p>取样查询受当前服务、时间范围、实例、Type/Name/Problem 筛选约束。
 *
 * @param service      服务名
 * @param category     分类（URL / SQL / …）；Problem 查询时传分类名
 * @param name         Name（Transaction Name / Event Name / Problem 聚合键）
 * @param instance     实例筛选；null 表示不限
 * @param from         时间范围起点（含）
 * @param to           时间范围终点（不含）
 * @param problemCategory Problem 分类；非 Problem 查询为 null
 * @param limit        返回条数上限；默认 30
 * @param minDurationExclusive 慢类耗时下限（不含）；异常查询与普通取样为 null
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class SampleQuery {
    private final String service;

    private final String category;

    private final String name;

    private final String instance;

    private final long from;

    private final long to;

    private final String problemCategory;

    private final int limit;

    private final Long minDurationExclusive;

    public SampleQuery(String service, String category, String name, String instance, long from, long to, String problemCategory, int limit) {
        this(service, category, name, instance, from, to, problemCategory, limit, null);
    }

    public SampleQuery(String service, String category, String name, String instance, long from, long to,
                       String problemCategory, int limit, Long minDurationExclusive) {
        this.service = service;
        this.category = category;
        this.name = name;
        this.instance = instance;
        this.from = from;
        this.to = to;
        this.problemCategory = problemCategory;
        this.limit = limit;
        this.minDurationExclusive = minDurationExclusive;
    }

    /** 一期默认取样条数（PRD 00 §12：每行最近 30 条）。 */
    public static final int DEFAULT_LIMIT = 30;

    public static SampleQuery of(String service, String category, String name, long from, long to) {
        return new SampleQuery(service, category, name, null, from, to, null, DEFAULT_LIMIT);
    }
    public boolean matches(TraceTree tree, TraceNode node) {
        if (Objects.nonNull(service) && !Objects.equals(service, tree.getServiceName())) {
            return false;
        }
        if (Objects.nonNull(instance) && !Objects.equals(instance, tree.getInstanceId())) {
            return false;
        }
        if (node.getTimestamp() < from || node.getTimestamp() >= to) {
            return false;
        }
        if (Objects.nonNull(problemCategory)) {
            return matchesProblem(node);
        }
        if (Objects.nonNull(category) && !category.equalsIgnoreCase(node.getCategory())) {
            return false;
        }
        return Objects.isNull(name) || Objects.equals(name, node.getName());
    }

    /**
     * Problem 取样是这条记录的 Logview，按分析器的归类规则命中节点，而不是按节点 category 字面量。
     *
     * <p>异常：非成功的 Transaction / Event，聚合键优先用异常名，缺失时用节点 Name。
     * 慢类：对应 Transaction 类型、同名，且耗时超过当时的平台阈值。
     */
    private boolean matchesProblem(TraceNode node) {
        String categoryName = problemCategory.toUpperCase(Locale.ROOT);
        if (Objects.equals(categoryName, "EXCEPTION")) {
            if (!isCall(node) || succeeded(node)) {
                return false;
            }
            return Objects.isNull(name) || Objects.equals(name, problemKey(node));
        }
        String transactionCategory = slowTransactionCategory(categoryName);
        if (Objects.isNull(transactionCategory)) {
            return false;
        }
        if (!Objects.equals("TRANSACTION", node.getKind()) || !transactionCategory.equalsIgnoreCase(node.getCategory())) {
            return false;
        }
        if (Objects.nonNull(name) && !Objects.equals(name, node.getName())) {
            return false;
        }
        return Objects.isNull(minDurationExclusive) || node.getDurationMs() > minDurationExclusive;
    }

    private static boolean isCall(TraceNode node) {
        return Objects.equals("TRANSACTION", node.getKind()) || Objects.equals("EVENT", node.getKind());
    }

    private static boolean succeeded(TraceNode node) {
        return Objects.equals("0", node.getStatus());
    }

    private static String problemKey(TraceNode node) {
        String exceptionName = node.getExceptionName();
        if (Objects.nonNull(exceptionName) && !exceptionName.isBlank()) {
            return exceptionName;
        }
        return Objects.isNull(node.getName()) ? "" : node.getName();
    }

    private static String slowTransactionCategory(String problemCategory) {
        return switch (problemCategory) {
            case "SLOW_URL" -> "URL";
            case "SLOW_SQL" -> "SQL";
            case "SLOW_CALL" -> "CALL";
            case "SLOW_CACHE" -> "CACHE";
            default -> null;
        };
    }
}