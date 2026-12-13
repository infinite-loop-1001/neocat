package com.neocat.platform.api.http;

import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.AuthorizationException;
import com.neocat.common.error.exception.BusinessRuleException;
import com.neocat.common.http.context.RequestActor;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.platform.api.http.convert.PlatformConvert;
import com.neocat.platform.api.http.dto.channel.ChannelConfigsResponse;
import com.neocat.platform.api.http.dto.channel.ChannelTestResponse;
import com.neocat.platform.api.http.dto.init.InitRequest;
import com.neocat.platform.api.http.dto.init.InitStatus;
import com.neocat.platform.api.http.dto.profile.ChannelsRequest;
import com.neocat.platform.api.http.dto.profile.ProfileResponse;
import com.neocat.platform.api.http.dto.profile.SlowThresholdsRequest;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.ChannelManagementService;
import com.neocat.platform.domain.profile.PlatformService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 平台 HTTP 入口：时区初始化后不可修改，JSON 契约保持不变。 */
@Tag(name = "平台配置", description = "初始化、平台档案、慢阈值与通知通道")
@RestController
@RequestMapping("/api/platform")
public class PlatformController {

    private final PlatformService platform;

    private final ChannelManagementService channelManagement;

    public PlatformController(PlatformService platform) {
        this(platform, null);
    }

    @Autowired
    public PlatformController(PlatformService platform, ChannelManagementService channelManagement) {
        this.platform = platform;
        this.channelManagement = channelManagement;
    }

    @Operation(operationId = "platformInitStatus", summary = "查询平台是否已初始化",
            description = "未初始化时前端进入初始化向导；本端点允许匿名访问。")
    @ApiResponse(responseCode = "200", description = "{ initialized: bool }")
    @SecurityRequirements
    @GetMapping("/init-status")
    public ResponseEntity<InitStatus> initStatus() {
        return ResponseEntity.ok(new InitStatus(platform.initialized()));
    }

    @Operation(operationId = "initializePlatform", summary = "初始化平台",
            description = "未初始化时允许匿名调用；时区一旦初始化即不可修改，重复初始化返回 409。")
    @ApiResponse(responseCode = "200", description = "初始化后的平台档案")
    @ApiResponse(responseCode = "409", description = "已初始化：ALREADY_INITIALIZED")
    @SecurityRequirements
    @PostMapping("/initialize")
    public ResponseEntity<ProfileResponse> initialize(@RequestBody InitRequest body) {
        platform.initialize(PlatformConvert.init(body), TimeProvider.now());
        return profile();
    }

    @Operation(operationId = "getPlatformProfile", summary = "查询平台档案",
            description = "返回平台时区、慢阈值与通道开关；所有时间字段按该时区解释。")
    @ApiResponse(responseCode = "200", description = "平台档案")
    @GetMapping
    public ResponseEntity<ProfileResponse> profile() {
        return ResponseEntity.ok(PlatformConvert.profile(platform.profile(), platform.channels()));
    }

    @Operation(operationId = "updateSlowThresholds", summary = "更新慢阈值",
            description = "仅管理员可修改；只影响后续分析，不回算历史；阈值非法时返回 400。")
    @ApiResponse(responseCode = "200", description = "更新后的平台档案")
    @ApiResponse(responseCode = "400", description = "阈值非法：INVALID_PARAM")
    @ApiResponse(responseCode = "403", description = "非管理员：FORBIDDEN")
    @PutMapping("/slow-thresholds")
    public ResponseEntity<ProfileResponse> updateSlowThresholds(HttpServletRequest request,
                                                                @RequestBody SlowThresholdsRequest body) {
        requireAdmin(request);
        platform.updateSlowThresholds(PlatformConvert.thresholds(body));
        return profile();
    }

    @Operation(operationId = "getChannelConfigs", summary = "查询通知通道脱敏配置",
            description = "仅管理员可查询；敏感字段（密码、Webhook、Secret、Bot Token）不返回明文。")
    @ApiResponse(responseCode = "200", description = "脱敏后的通道配置视图")
    @ApiResponse(responseCode = "403", description = "非管理员：FORBIDDEN")
    @GetMapping("/channels/configs")
    public ResponseEntity<ChannelConfigsResponse> channelConfigs(HttpServletRequest request) {
        requireAdmin(request);
        ChannelConfigCodec codec = Objects.nonNull(channelManagement)
                ? channelManagement.codec()
                : new ChannelConfigCodec();
        return ResponseEntity.ok(PlatformConvert.channelConfigs(platform.channels(), codec));
    }

    @Operation(operationId = "updateChannels", summary = "更新通知通道开关与凭据",
            description = "仅管理员可修改；敏感字段留空时保留已保存值，启用前校验必填凭据。")
    @ApiResponse(responseCode = "200", description = "更新后的平台档案")
    @ApiResponse(responseCode = "400", description = "通道凭据不完整或非法：INVALID_PARAM")
    @ApiResponse(responseCode = "403", description = "非管理员：FORBIDDEN")
    @PutMapping("/channels")
    public ResponseEntity<ProfileResponse> updateChannels(HttpServletRequest request,
                                                          @RequestBody ChannelsRequest body) {
        requireAdmin(request);
        if (Objects.nonNull(channelManagement)) {
            channelManagement.saveAll(
                    body.isEmail(), PlatformConvert.emailSettings(body.getEmailConfig()),
                    body.isDingtalk(), PlatformConvert.dingtalkSettings(body.getDingtalkConfig()),
                    body.isFeishu(), PlatformConvert.feishuSettings(body.getFeishuConfig()),
                    body.isTelegram(), PlatformConvert.telegramSettings(body.getTelegramConfig()));
        } else {
            platform.updateChannels(PlatformConvert.channels(body));
        }
        return profile();
    }

    @Operation(operationId = "testNotificationChannel", summary = "测试通知通道连通性",
            description = "仅管理员可调用；使用当前已保存凭据向指定通道发送测试消息，不写入告警历史。")
    @ApiResponse(responseCode = "200", description = "测试投递结果")
    @ApiResponse(responseCode = "400", description = "通道名称非法：INVALID_PARAM")
    @ApiResponse(responseCode = "403", description = "非管理员：FORBIDDEN")
    @PostMapping("/channels/{channel}/test")
    public ResponseEntity<ChannelTestResponse> testChannel(
            HttpServletRequest request,
            @Parameter(description = "通道类型：EMAIL | DINGTALK | FEISHU | TELEGRAM", required = true)
            @PathVariable String channel) {
        RequestActor actor = requireAdmin(request);
        if (Objects.isNull(channelManagement)) {
            return ResponseEntity.ok(new ChannelTestResponse(false, "通知通道管理服务未装配"));
        }
        ChannelDeliveryResult result = channelManagement.testChannel(channel, actor.getUserAccount());
        String message = result.isDelivered() ? "测试消息发送成功" : result.getErrorSummary();
        return ResponseEntity.ok(new ChannelTestResponse(result.isDelivered(), message));
    }

    @Operation(operationId = "changeTimezone", summary = "修改平台时区（一期不支持）",
            description = "时区初始化后不可修改；本端点恒定返回 422 TIMEZONE_IMMUTABLE。")
    @ApiResponse(responseCode = "422", description = "时区不可修改：TIMEZONE_IMMUTABLE")
    @PutMapping("/timezone")
    public ResponseEntity<ProfileResponse> changeTimezone() {
        throw new BusinessRuleException(ErrorCode.TIMEZONE_IMMUTABLE);
    }

    private RequestActor requireAdmin(HttpServletRequest request) {
        RequestActor actor = RequestActor.current(request);
        if (!actor.isAdmin()) {
            throw new AuthorizationException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
        return actor;
    }
}
