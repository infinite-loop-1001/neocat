package com.neocat.platform.api.http.dto.channel;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "ChannelTestResponse", description = "管理员测试通知通道连通性的结果")
@Getter
@AllArgsConstructor
public class ChannelTestResponse {

    @Schema(description = "是否发送成功")
    private final boolean ok;

    @Schema(description = "结果说明（不含敏感凭据）")
    private final String message;
}
