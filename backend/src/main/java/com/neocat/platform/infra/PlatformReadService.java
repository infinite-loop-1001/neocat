package com.neocat.platform.infra;

import com.neocat.platform.api.internal.PlatformReadModel;
import com.neocat.platform.api.internal.result.Thresholds;
import com.neocat.platform.domain.channel.ChannelConfigRepository;
import com.neocat.platform.domain.channel.ChannelType;
import com.neocat.platform.domain.profile.PlatformProfile;
import com.neocat.platform.domain.profile.PlatformProfileRepository;
import com.neocat.platform.domain.profile.SlowThresholds;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class PlatformReadService implements PlatformReadModel {
    private final PlatformProfileRepository profiles;

    private final ChannelConfigRepository channels;

    public PlatformReadService(PlatformProfileRepository profiles, ChannelConfigRepository channels) {
        this.profiles = profiles;
        this.channels = channels;
    }

    @Override
    public Thresholds slowThresholds() {
        // Analysis beans are created before the first administrator can initialize the platform.
        // The pre-initialization thresholds are part of the platform domain, not an Apollo fallback.
        var thresholds = Optional.ofNullable(profiles.load()).map(PlatformProfile::getSlowThresholds)
                .orElseGet(SlowThresholds::defaults);
        return new Thresholds(thresholds.getUrlMs(), thresholds.getSqlMs(), thresholds.getCallMs(), thresholds.getCacheMs());
    }

    @Override
    public boolean channelEnabled(String channel) {
        if (Objects.isNull(channel) || channel.isBlank()) {
            return false;
        }
        ChannelType type;
        try {
            type = ChannelType.valueOf(channel);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return channels.findAll().stream().anyMatch(c -> Objects.equals(c.getType(), type) && c.isEnabled()
                && Objects.nonNull(c.getConfig()) && !c.getConfig().isBlank());
    }

    @Override
    public ZoneId timezone() {
        PlatformProfile profile = profiles.load();
        if (Objects.isNull(profile) || Objects.isNull(profile.getTimezone())) {
            return PlatformProfile.notInitialized().getTimezone();
        }
        return profile.getTimezone();
    }
}
