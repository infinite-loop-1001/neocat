package com.neocat.platform.api.internal;

import com.neocat.platform.api.internal.result.Thresholds;
import java.time.ZoneId;

public interface PlatformReadModel {

    Thresholds slowThresholds();

    boolean channelEnabled(String channel);

    default ZoneId timezone() {
        return ZoneId.of("Asia/Shanghai");
    }
}
