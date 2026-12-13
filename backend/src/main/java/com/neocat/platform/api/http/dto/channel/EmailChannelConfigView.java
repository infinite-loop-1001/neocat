package com.neocat.platform.api.http.dto.channel;

import com.google.common.collect.Lists;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;
import org.apache.commons.collections4.CollectionUtils;

@Schema(name = "EmailChannelConfigView", description = "邮件通道脱敏配置视图，不返回明文密码")
@Getter
public class EmailChannelConfigView {

    @Schema(description = "是否启用")
    private final boolean enabled;

    @Schema(description = "是否已具备可用凭据")
    private final boolean configured;

    @Schema(description = "SMTP 服务器地址")
    private final String host;

    @Schema(description = "SMTP 端口")
    private final Integer port;

    @Schema(description = "SMTP 用户名")
    private final String username;

    @Schema(description = "是否已保存密码")
    private final boolean hasPassword;

    @Schema(description = "发件人邮箱")
    private final String from;

    @Schema(description = "平台默认收件邮箱列表")
    private final List<String> defaultTo;

    @Schema(description = "是否启用 STARTTLS")
    private final boolean starttls;

    @Schema(description = "是否启用 SSL")
    private final boolean ssl;

    public EmailChannelConfigView(boolean enabled, boolean configured, String host, Integer port,
                                  String username, boolean hasPassword, String from, List<String> defaultTo,
                                  boolean starttls, boolean ssl) {
        this.enabled = enabled;
        this.configured = configured;
        this.host = host;
        this.port = port;
        this.username = username;
        this.hasPassword = hasPassword;
        this.from = from;
        this.defaultTo = CollectionUtils.isEmpty(defaultTo) ? Lists.newArrayList() : Lists.newArrayList(defaultTo);
        this.starttls = starttls;
        this.ssl = ssl;
    }
}
