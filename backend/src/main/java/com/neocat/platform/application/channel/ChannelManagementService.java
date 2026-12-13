package com.neocat.platform.application.channel;

import com.google.common.collect.Lists;
import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.ValidationException;
import com.neocat.common.locking.MySqlLocked;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.domain.channel.ChannelConfig;
import com.neocat.platform.domain.channel.ChannelConfigRepository;
import com.neocat.platform.domain.channel.ChannelType;
import com.neocat.platform.domain.profile.PlatformService;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 通知通道配置管理与管理员测试发送用例。
 *
 * <p>在同一把元数据锁与事务内合并已有敏感凭据、校验启用前必填项并保存，
 * 避免并发更新覆盖或明文密钥外泄。
 */
@Service
public class ChannelManagementService {

    private static final DateTimeFormatter TEST_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final long DEFAULT_TEST_TIMEOUT_MS = 5000L;

    private final ChannelConfigRepository repository;

    private final PlatformService platformService;

    private final ChannelConfigCodec codec;

    private final ChannelTestGateway testGateway;

    public ChannelManagementService(ChannelConfigRepository repository, PlatformService platformService,
                                    ChannelConfigCodec codec, ChannelTestGateway testGateway) {
        this.repository = repository;
        this.platformService = platformService;
        this.codec = codec;
        this.testGateway = testGateway;
    }

    public List<ChannelConfig> listConfigs() {
        return repository.findAll();
    }

    public ChannelConfigCodec codec() {
        return codec;
    }

    @Transactional
    @MySqlLocked("metadata")
    public List<ChannelConfig> saveAll(boolean emailEnabled, @Nullable EmailChannelSettings emailInput,
                                       boolean dingtalkEnabled, @Nullable DingtalkChannelSettings dingtalkInput,
                                       boolean feishuEnabled, @Nullable FeishuChannelSettings feishuInput,
                                       boolean telegramEnabled, @Nullable TelegramChannelSettings telegramInput) {
        Map<ChannelType, ChannelConfig> existingByType = repository.findAll().stream()
                .collect(Collectors.toMap(
                        ChannelConfig::getType,
                        Function.identity(),
                        (left, right) -> right));

        String emailJson = codec.mergeEmail(configOf(existingByType, ChannelType.EMAIL), emailInput);
        String dingtalkJson = codec.mergeDingtalk(configOf(existingByType, ChannelType.DINGTALK), dingtalkInput);
        String feishuJson = codec.mergeFeishu(configOf(existingByType, ChannelType.FEISHU), feishuInput);
        String telegramJson = codec.mergeTelegram(configOf(existingByType, ChannelType.TELEGRAM), telegramInput);

        if (emailEnabled) {
            codec.validateReadyForUse(ChannelType.EMAIL, emailJson);
        }
        if (dingtalkEnabled) {
            codec.validateReadyForUse(ChannelType.DINGTALK, dingtalkJson);
        }
        if (feishuEnabled) {
            codec.validateReadyForUse(ChannelType.FEISHU, feishuJson);
        }
        if (telegramEnabled) {
            codec.validateReadyForUse(ChannelType.TELEGRAM, telegramJson);
        }

        List<ChannelConfig> updated = Lists.newArrayList(
                new ChannelConfig(ChannelType.EMAIL, emailEnabled, emailJson),
                new ChannelConfig(ChannelType.DINGTALK, dingtalkEnabled, dingtalkJson),
                new ChannelConfig(ChannelType.FEISHU, feishuEnabled, feishuJson),
                new ChannelConfig(ChannelType.TELEGRAM, telegramEnabled, telegramJson));
        for (ChannelConfig config : updated) {
            repository.save(config);
        }
        return repository.findAll();
    }

    public ChannelDeliveryResult testChannel(String channelName, String operatorAccount) {
        ChannelType type = parseType(channelName);
        ZoneId zone = platformService.timezone();
        String timeText = TEST_TIME_FORMAT.format(TimeProvider.now().atZone(zone));
        String subject = "[NeoCat] 通知通道连通性测试";
        String content = "通道：" + type.name()
                + "\n操作人：" + (StringUtils.isBlank(operatorAccount) ? "admin" : operatorAccount)
                + "\n时间：" + timeText + " (" + zone.getId() + ")"
                + "\n说明：如果您收到此消息，说明 NeoCat 外部通知通道配置正确。";
        List<String> recipients = StringUtils.isBlank(operatorAccount)
                ? Lists.newArrayList()
                : Lists.newArrayList(operatorAccount);
        return testGateway.testChannel(type, subject, content, recipients, DEFAULT_TEST_TIMEOUT_MS);
    }

    private ChannelType parseType(String channelName) {
        if (StringUtils.isBlank(channelName)) {
            throw new ValidationException(ErrorCode.INVALID_PARAM, "通道名称不能为空");
        }
        try {
            return ChannelType.valueOf(channelName.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ValidationException(ErrorCode.INVALID_PARAM, "不支持的通知通道：" + channelName);
        }
    }

    @Nullable
    private String configOf(Map<ChannelType, ChannelConfig> existingByType, ChannelType type) {
        ChannelConfig config = existingByType.get(type);
        return Objects.isNull(config) ? null : config.getConfig();
    }
}
