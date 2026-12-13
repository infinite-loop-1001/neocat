package com.neocat.dashboard.api.internal;

/** Query whether a card or raw statistic is referenced in a leaf organization's dashboards. */
public interface CardReferences {
    boolean referenced(long orgId, String service, String reportKind, String type,
                       String name, String metricLabels, String stat);

    /** 指定卡片是否属于该叶子组织下的任意大盘。 */
    default boolean cardExistsInOrg(long orgId, long cardId) {
        return false;
    }
}
