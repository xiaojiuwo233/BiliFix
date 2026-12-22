package com.xjw.bilifix.in.feature.player;

import android.os.Bundle;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.IjkOptionHub;
import com.xjw.bilifix.in.core.Setting;

/** Uses AudioTrack's measured output latency when preparing IJK players. */
public final class AudioVideoSyncHooks {
    private final HookApi module;
    private final IjkOptionHub optionHub;

    public AudioVideoSyncHooks(HookApi module, IjkOptionHub optionHub) {
        this.module = module;
        this.optionHub = optionHub;
    }

    public void install() {
        optionHub.addRewriter(IjkOptionHub.PLAYER_OPTIONS, options -> {
            if (!module.isOn(Setting.AUDIO_VIDEO_SYNC)) {
                return null;
            }
            Bundle adjusted = new Bundle(options);
            adjusted.putLong("enable-dynamic-audio-latency", 1L);
            return adjusted;
        });
    }
}
