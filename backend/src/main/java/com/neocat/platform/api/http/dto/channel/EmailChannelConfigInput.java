package com.neocat.platform.api.http.dto.channel;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.google.common.collect.Lists;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;
import org.apache.commons.collections4.CollectionUtils;

@Schema(name = "EmailChannelConfigInput", description = "邮件通道 SMTP 配置输入；password 留空表示保留原值")
@Getter
public class EmailChannelConfigInput {

    @Schema(description = "SMTP 服务器地址，如 smtp.exmail.qq.com")
    private final String host;

    @Schema(description = "SMTP 端口，如 465 或 587")
    private final Integer port;

    @Schema(description = "SMTP 登录用户名（可选）")
    private final String username;

    @Schema(description = "SMTP 密码/授权码；编辑时留空沿用已保存值")
    private final String password;

    @Schema(description = "发件人邮箱地址")
    private final String from;

    @Schema(description = "平台级默认收件邮箱列表")
    private final List<String> defaultTo;

    @Schema(description = "是否启用 STARTTLS")
    private final boolean starttls;

    @Schema(description = "是否启用 SSL")
    private final boolean ssl;

    @JsonCreator
    public EmailChannelConfigInput(String host, Integer port, String username, String password,
                                   String from, List<String> defaultTo, boolean starttls, boolean ssl) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.from = from;
        this.defaultTo = CollectionUtils.isEmpty(defaultTo) ? Lists.newArrayList() : Lists.newArrayList(defaultTo);
        this.starttls = starttls;
        this.ssl = ssl;
    }
}
