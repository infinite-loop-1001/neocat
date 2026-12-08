package com.neocat.spring;

import com.neocat.client.NeoCat;

/**
 * 注册应用退出时的 NeoCat 尽力 flush 钩子。
 */
public final class NeoCatShutdownHook {

    private final Thread hook;

    public NeoCatShutdownHook() {
        this.hook = new Thread(NeoCat::shutdown, "neocat-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
    }

    public void close() {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // JVM 已经进入 shutdown，钩子会按正常路径执行。
        }
        NeoCat.shutdown();
    }
}
