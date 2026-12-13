package com.neocat.alert.api.http;

import com.neocat.alert.api.http.convert.AlertConvert;
import com.neocat.alert.api.http.dto.channel.ChannelResponse;
import com.neocat.alert.api.http.dto.common.Success;
import com.neocat.alert.api.http.dto.preview.PreviewResponse;
import com.neocat.alert.api.http.dto.rule.AlertDraft;
import com.neocat.alert.api.http.dto.rule.RuleResponse;
import com.neocat.alert.config.AlertConfig;
import com.neocat.alert.domain.AlertLifecycleService;
import com.neocat.alert.domain.AlertRuleService;
import com.neocat.alert.domain.PreviewService;
import com.neocat.alert.domain.entity.AlertRule;
import com.neocat.alert.domain.entity.vo.rule.AlertChannel;
import com.neocat.alert.domain.entity.vo.rule.AlertScope;
import com.neocat.alert.domain.entity.vo.rule.AlertTarget;
import com.neocat.alert.domain.gateway.RecipientGateway;
import com.neocat.alert.domain.recipient.RecipientService;
import com.neocat.alert.domain.repository.AlertRuleRepository;
import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.AuthorizationException;
import com.neocat.common.error.exception.BusinessRuleException;
import com.neocat.common.error.exception.ResourceNotFoundException;
import com.neocat.common.error.exception.ValidationException;
import com.neocat.common.http.context.RequestActor;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.dashboard.api.internal.CardReferences;
import com.neocat.platform.api.internal.PlatformReadModel;
import com.neocat.query.domain.stat.Stat;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 告警 HTTP 入口：保存自动关闭，预览不发送、不落历史、不改变窗口。 */
@Tag(name = "告警规则", description = "告警规则维护、预览与启停用；一期无触发历史与确认")
@RestController
@DependsOn("alertConfig")
@RequestMapping("/api/alerts")
public class AlertController {

    private final AlertRuleRepository repository;

    private final AlertRuleService ruleService;

    private final AlertLifecycleService lifecycle;

    private final PreviewService previewService;

    private final RecipientService recipients;

    private final RecipientGateway recipientGateway;

    private final AlertConvert convert;

    private final PlatformReadModel platformReadModel;

    private final CardReferences cardReferences;

    public AlertController(AlertRuleRepository repository, AlertRuleService ruleService,
                           AlertLifecycleService lifecycle, PreviewService previewService,
                           RecipientService recipients, RecipientGateway recipientGateway, AlertConvert convert) {
        this(repository, ruleService, lifecycle, previewService, recipients, recipientGateway, convert, null, null);
    }

    @Autowired
    public AlertController(AlertRuleRepository repository, AlertRuleService ruleService,
                           AlertLifecycleService lifecycle, PreviewService previewService,
                           RecipientService recipients, RecipientGateway recipientGateway, AlertConvert convert,
                           PlatformReadModel platformReadModel, CardReferences cardReferences) {
        this.repository = repository;
        this.ruleService = ruleService;
        this.lifecycle = lifecycle;
        this.previewService = previewService;
        this.recipients = recipients;
        this.recipientGateway = recipientGateway;
        this.convert = convert;
        this.platformReadModel = platformReadModel;
        this.cardReferences = cardReferences;
    }

    @Operation(operationId = "listAlertRules", summary = "查询告警规则列表",
            description = "带 orgId 时按组织过滤并要求为该叶子有效成员；省略 orgId 时返回全部服务告警与当前账号有权限的组织告警。"
                    + "列表不含任何触发历史。")
    @ApiResponse(responseCode = "200", description = "规则列表")
    @ApiResponse(responseCode = "403", description = "非该叶子成员：NOT_ORG_MEMBER")
    @GetMapping
    public ResponseEntity<List<RuleResponse>> list(HttpServletRequest request,
                                                   @Parameter(description =
                                                           "规则范围：SERVICE | ORGANIZATION；与 orgId 同时给出时以 orgId 为准")
                                                   @RequestParam(required = false) String scope,
                                                   @Parameter(description = "组织 ID，按组织范围过滤")
                                                   @RequestParam(required = false) Long orgId) {
        RequestActor account = RequestActor.current(request);
        List<AlertRule> rules;
        if (Objects.nonNull(orgId)) {
            requireOrgMember(account.getUserAccount(), orgId);
            rules = repository.byOrg(orgId);
        } else {
            Set<Long> myLeaves = recipientGateway.effectiveLeaves(account.getUserAccount());
            rules = repository.findAll().stream()
                    .filter(rule -> !rule.isOrganization()
                            || (Objects.nonNull(rule.getOrgId()) && myLeaves.contains(rule.getOrgId())))
                    .filter(rule -> Objects.isNull(scope) || rule.getScope().name().equalsIgnoreCase(scope))
                    .toList();
        }
        return ResponseEntity.ok(rules.stream().map(convert::response).toList());
    }

    @Operation(operationId = "listAlertChannels", summary = "查询告警可选通知通道",
            description = "返回已知通道与平台已启用状态；未启用通道不可在告警规则中选择。")
    @ApiResponse(responseCode = "200", description = "通道列表")
    @GetMapping("/channels")
    public ResponseEntity<List<ChannelResponse>> channels() {
        return ResponseEntity.ok(Arrays.stream(AlertChannel.values())
                .map(channel -> new ChannelResponse(channel.name(),
                        Objects.isNull(platformReadModel) || platformReadModel.channelEnabled(channel.name())))
                .toList());
    }

    @Operation(operationId = "previewAlertRule", summary = "预览告警规则草稿",
            description = "只做试算：不发送通知、不写历史、不改变滑动窗口。"
                    + "结果取值 TRIGGER / NO_TRIGGER / INSUFFICIENT_DATA；"
                    + "缺数点 known=false；threshold 必须非空且能精确存入 DECIMAL(20,6)。")
    @ApiResponse(responseCode = "200", description = "预览结果与逐点判定")
    @ApiResponse(responseCode = "400", description = "阈值缺失或不可存储：INVALID_PARAM")
    @PostMapping("/preview")
    public ResponseEntity<PreviewResponse> preview(@RequestBody AlertDraft draft) {
        AlertRule rule = convert.rule(draft, scope(draft));
        long latestMinute = TimeProvider.delayedMinuteStart(AlertConfig.EVALUATE_DELAY_SECONDS).toEpochMilli();
        return ResponseEntity.ok(convert.preview(previewService.preview(rule, latestMinute)));
    }

    @Operation(operationId = "saveAlertRule", summary = "保存告警规则",
            description = "保存后始终 enabled=false，需手动启用；组织告警必须带 orgId 且调用者为该叶子成员；"
                    + "通道必须是平台已配置的通道，收件人与目标必须满足组织范围约束。")
    @ApiResponse(responseCode = "201", description = "已保存（enabled=false）")
    @ApiResponse(responseCode = "400", description = "组织告警缺少 orgId：ALERT_ORG_REQUIRED")
    @ApiResponse(responseCode = "403", description = "收件人/通道非法：INVALID_RECIPIENT / CHANNEL_UNAVAILABLE / NOT_ORG_MEMBER")
    @ApiResponse(responseCode = "422", description = "目标未被该叶子大盘引用：TARGET_NOT_REFERENCED")
    @PostMapping
    public ResponseEntity<RuleResponse> save(HttpServletRequest request, @RequestBody AlertDraft draft) {
        RequestActor account = RequestActor.current(request);
        AlertScope scope = scope(draft);
        if (Objects.equals(scope, AlertScope.ORGANIZATION)) {
            if (Objects.isNull(draft.getOrgId())) {
                throw new ValidationException(ErrorCode.ALERT_ORG_REQUIRED);
            }
            requireOrgMember(account.getUserAccount(), draft.getOrgId());
        }

        AlertRule rule = convert.rule(draft, scope);
        validateChannels(rule);
        validateOrgTarget(rule);
        recipients.validateSelection(rule, draft.getRecipients());
        return ResponseEntity.status(201).body(convert.response(ruleService.save(rule)));
    }

    @Operation(operationId = "editAlertRule", summary = "编辑告警规则",
            description = "若原规则为启用状态，编辑会先自动关闭并清零滑动窗口，需再次手动启用；"
                    + "组织告警必须校验调用者对原组织与目标组织的成员资格。")
    @ApiResponse(responseCode = "200", description = "更新后的规则")
    @ApiResponse(responseCode = "403", description = "非该叶子成员或通道不可用：NOT_ORG_MEMBER / CHANNEL_UNAVAILABLE")
    @ApiResponse(responseCode = "404", description = "规则不存在：NOT_FOUND")
    @ApiResponse(responseCode = "422", description = "目标未被该叶子大盘引用：TARGET_NOT_REFERENCED")
    @PostMapping("/{id}")
    public ResponseEntity<RuleResponse> edit(
            HttpServletRequest request, @Parameter(description = "规则 ID", required = true) @PathVariable long id,
            @RequestBody AlertDraft draft) {
        RequestActor account = RequestActor.current(request);
        AlertRule existing = requireAccessibleRule(account.getUserAccount(), id);
        AlertScope scope = scope(draft);
        if (Objects.equals(scope, AlertScope.ORGANIZATION)) {
            if (Objects.isNull(draft.getOrgId())) {
                throw new ValidationException(ErrorCode.ALERT_ORG_REQUIRED);
            }
            requireOrgMember(account.getUserAccount(), draft.getOrgId());
        }
        AlertRule updated = convert.rule(draft, scope);
        validateChannels(updated);
        validateOrgTarget(updated);
        recipients.validateSelection(updated, draft.getRecipients());
        return ResponseEntity.ok(convert.response(lifecycle.edit(existing.getId(), updated)));
    }

    @Operation(operationId = "enableAlertRule", summary = "手动启用告警规则",
            description = "窗口从零开始重新累计，不沿用关闭前的判定点；已失效规则不可启用。")
    @ApiResponse(responseCode = "200", description = "启用后的规则")
    @ApiResponse(responseCode = "403", description = "非该叶子成员：NOT_ORG_MEMBER")
    @ApiResponse(responseCode = "404", description = "规则不存在：NOT_FOUND")
    @PostMapping("/{id}/enable")
    public ResponseEntity<RuleResponse> enable(HttpServletRequest request,
                                               @Parameter(description = "规则 ID", required = true) @PathVariable long id) {
        AlertRule existing = requireAccessibleRule(RequestActor.current(request).getUserAccount(), id);
        if (existing.isInvalid()) {
            throw new BusinessRuleException(ErrorCode.TARGET_NOT_REFERENCED);
        }
        return ResponseEntity.ok(convert.response(lifecycle.enable(existing.getId(), TimeProvider.millis())));
    }

    @Operation(operationId = "disableAlertRule", summary = "手动关闭告警规则",
            description = "关闭后不再参与判定；重新启用时窗口从零开始。")
    @ApiResponse(responseCode = "200", description = "关闭后的规则")
    @ApiResponse(responseCode = "403", description = "非该叶子成员：NOT_ORG_MEMBER")
    @ApiResponse(responseCode = "404", description = "规则不存在：NOT_FOUND")
    @PostMapping("/{id}/disable")
    public ResponseEntity<RuleResponse> disable(HttpServletRequest request,
                                                @Parameter(description = "规则 ID", required = true) @PathVariable long id) {
        AlertRule existing = requireAccessibleRule(RequestActor.current(request).getUserAccount(), id);
        return ResponseEntity.ok(convert.response(lifecycle.disable(existing.getId())));
    }

    @Operation(operationId = "deleteAlertRule", summary = "删除告警规则",
            description = "删除规则及其条件、收件人与滑动窗口点；一期不存在触发历史可删除。")
    @ApiResponse(responseCode = "200", description = "已删除：{ ok: true }")
    @ApiResponse(responseCode = "403", description = "非该叶子成员：NOT_ORG_MEMBER")
    @ApiResponse(responseCode = "404", description = "规则不存在：NOT_FOUND")
    @DeleteMapping("/{id}")
    public ResponseEntity<Success> delete(HttpServletRequest request,
                                          @Parameter(description = "规则 ID", required = true) @PathVariable long id) {
        AlertRule existing = requireAccessibleRule(RequestActor.current(request).getUserAccount(), id);
        lifecycle.delete(existing.getId());
        return ResponseEntity.ok(new Success(true));
    }

    private AlertScope scope(AlertDraft draft) {
        return Objects.isNull(draft.getScope()) ? AlertScope.SERVICE : AlertScope.valueOf(draft.getScope());
    }

    private AlertRule requireAccessibleRule(String userAccount, long ruleId) {
        AlertRule existing = repository.findById(ruleId);
        if (Objects.isNull(existing)) {
            throw new ResourceNotFoundException(ErrorCode.NOT_FOUND, ruleId);
        }
        if (existing.isOrganization() && Objects.nonNull(existing.getOrgId())) {
            requireOrgMember(userAccount, existing.getOrgId());
        }
        return existing;
    }

    private void requireOrgMember(String userAccount, long orgId) {
        if (!recipientGateway.isEffectiveMember(userAccount, orgId)) {
            throw new AuthorizationException(ErrorCode.NOT_ORG_MEMBER);
        }
    }

    private void validateChannels(AlertRule rule) {
        if (Objects.isNull(platformReadModel) || CollectionUtils.isEmpty(rule.getChannels())) {
            return;
        }
        for (AlertChannel channel : rule.getChannels()) {
            if (!platformReadModel.channelEnabled(channel.name())) {
                throw new AuthorizationException(ErrorCode.CHANNEL_UNAVAILABLE);
            }
        }
    }

    private void validateOrgTarget(AlertRule rule) {
        if (!rule.isOrganization() || Objects.isNull(rule.getOrgId()) || Objects.isNull(cardReferences)) {
            return;
        }
        AlertTarget target = rule.getTarget();
        if (Objects.isNull(target)) {
            throw new BusinessRuleException(ErrorCode.TARGET_NOT_REFERENCED);
        }
        if (target.isCardResult()) {
            if (!cardReferences.cardExistsInOrg(rule.getOrgId(), target.getCardId())) {
                throw new BusinessRuleException(ErrorCode.TARGET_NOT_REFERENCED);
            }
            return;
        }
        List<Stat> referenced = rule.referencedStats();
        if (CollectionUtils.isEmpty(referenced)) {
            throw new BusinessRuleException(ErrorCode.TARGET_NOT_REFERENCED);
        }
        for (Stat stat : referenced) {
            boolean ok = cardReferences.referenced(rule.getOrgId(), target.getService(), target.getReportKind(),
                    target.getType(), target.getName(), target.getMetricLabels(), stat.name());
            if (!ok) {
                throw new BusinessRuleException(ErrorCode.TARGET_NOT_REFERENCED);
            }
        }
    }
}
