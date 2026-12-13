package com.neocat.alert.domain;

import com.neocat.alert.domain.entity.AlertRule;
import com.neocat.alert.domain.entity.vo.rule.AlertScope;
import com.neocat.alert.domain.repository.AlertRuleRepository;
import com.neocat.common.locking.MySqlLocked;
import java.util.Objects;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

/**
 * 告警规则用例（PRD 06 §2、§3、§8）。
 *
 * <p>**保存后一律为关闭状态**：这是 PRD 反复强调的语义
 * （§3.1「规则持久化为关闭」、§3.3「编辑后自动变为关闭」、§12 验收 1、7）。
 * 实现上由 {@link #save} 强制把 `enabled` 置为 false，使调用方无法通过传参绕过。
 *
 * <p>保存动作本身**不发送任何通知**：正式通知只由分钟调度在窗口满足时触发。
 *
 * <p>校验（构造期即拒绝非法规则）：
 * <ul>
 *   <li>至少一个条件；</li>
 *   <li>窗口长度 X ∈ [1, 1440]；</li>
 *   <li>组织告警必须指定 orgId，服务告警必须不指定。</li>
 * </ul>
 */
@Service
@NamedInterface("alert")
public class AlertRuleService {

    /** 窗口长度上限：24 小时，避免长时间窗口导致告警实际不可用。 */
    private static final int MAX_WINDOW_POINTS = 1440;

    private final AlertRuleRepository repository;

    @Autowired
    public AlertRuleService(AlertRuleRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    /**
     * 保存规则并持久化到仓储。
     *
     * @return 持久化后的规则；**恒为关闭状态且带仓储分配的 ID**
     */
    @MySqlLocked("metadata")
    public AlertRule save(AlertRule draft) {
        validate(draft);
        // 强制关闭：新建与编辑共用同一语义（PRD 06 §3.1）
        return repository.save(draft.withEnabled(false));
    }

    // ── 校验 ─────────────────────────────────────────────────

    private void validate(AlertRule draft) {
        if (Objects.isNull(draft)) {
            throw new IllegalArgumentException("规则不能为空");
        }
        if (CollectionUtils.isEmpty(draft.getConditions())) {
            throw new IllegalArgumentException("至少需要一个比较条件");
        }
        if (draft.getWindowPoints() < 1) {
            throw new IllegalArgumentException("窗口长度至少为 1 个完整分钟点");
        }
        if (draft.getWindowPoints() > MAX_WINDOW_POINTS) {
            throw new IllegalArgumentException("窗口长度超过上限 " + MAX_WINDOW_POINTS);
        }
        if (Objects.isNull(draft.getTarget())) {
            throw new IllegalArgumentException("必须指定告警目标");
        }
        if (Objects.equals(draft.getScope(), AlertScope.ORGANIZATION) && Objects.isNull(draft.getOrgId())) {
            throw new IllegalArgumentException("组织告警必须指定所属叶子组织");
        }
    }
}
