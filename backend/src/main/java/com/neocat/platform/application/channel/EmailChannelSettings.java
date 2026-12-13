package com.neocat.platform.application.channel;

import com.google.common.collect.Lists;
import java.util.List;
import lombok.Getter;
import org.apache.commons.collections4.CollectionUtils;

/**
 * 邮件通道 SMTP 配置（存入 {@code nc_channel_config.config_json}）。
 */
@Getter
public class EmailChannelSettings {

    private final String host;

    private final Integer port;

    private final String username;

    private final String password;

    private final String from;

    private final List<String> defaultTo;

    private final boolean starttls;

    private final boolean ssl;

    public EmailChannelSettings(String host, Integer port, String username, String password,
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
