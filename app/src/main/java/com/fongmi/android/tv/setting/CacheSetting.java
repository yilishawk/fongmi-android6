package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * 自动清理缓存的阈值档位：关 / 512MB / 1GB / 2GB，默认 1GB。
 * 阈值指 cacheDir 总量上限；关时年龄清理也不跑（见 utils/CacheCleaner）。
 */
public class CacheSetting {

    public static final int OFF = 0;
    public static final int DEFAULT_INDEX = 2;

    private static final int[] LIMIT_MB = {0, 512, 1024, 2048};
    private static final String[] LABELS = {"", "512MB", "1GB", "2GB"};

    public static int getIndex() {
        int index = Prefers.getInt("auto_cache_clean", DEFAULT_INDEX);
        return index < 0 || index >= LIMIT_MB.length ? DEFAULT_INDEX : index;
    }

    public static void putIndex(int index) {
        if (index < 0 || index >= LIMIT_MB.length) index = DEFAULT_INDEX;
        Prefers.put("auto_cache_clean", index);
    }

    public static int nextIndex() {
        return (getIndex() + 1) % LIMIT_MB.length;
    }

    public static boolean isEnabled() {
        return getIndex() != OFF;
    }

    public static long getLimitBytes() {
        return LIMIT_MB[getIndex()] * 1024L * 1024L;
    }

    /** 关时返回空串，界面上用 setting_off 显示。 */
    public static String getLabel() {
        return LABELS[getIndex()];
    }
}
