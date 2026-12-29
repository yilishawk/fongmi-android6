package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

public class PlayerSetting {

    public static final int ENGINE_EXO = 0;
    public static final int ENGINE_MPV = 1;
    /**
     * ⭐ 2026-10-07（585）：VLC 引擎（曾占用值 {@code 2}）已<b>整体移除</b>。
     *
     * <p>移除时<b>没有</b>重排任何序号：{@code ENGINE_EXO}/{@code ENGINE_MPV} 仍是 0/1，
     * 只是把下面两处 {@code Math.clamp} 的上界从 {@code ENGINE_VLC} 改成了 {@code ENGINE_MPV}。
     * 已存的 {@code player_engine == 2} 会被 clamp 成 {@code 1} ⇒ <b>自动回到 MPV</b>，
     * 不崩、不需要清数据 —— 这正是 2026-10-04 接入时就设计好的良性回滚路径。</p>
     */
    public static final int RENDER_SURFACE = 0;
    public static final int RENDER_TEXTURE = 1;
    public static final int MIN_SCALE = 0;
    public static final int MAX_SCALE = 4;
    private static final int MIN_SIZE = 0;
    private static final int MAX_SIZE = 3;
    private static final int MIN_BUFFER = 1;
    private static final int MAX_BUFFER = 10;
    private static final int MIN_BACKGROUND = 0;
    private static final int MAX_BACKGROUND = 2;

    public static int getEngine() {
        return Math.clamp(Prefers.getInt("player_engine", ENGINE_EXO), ENGINE_EXO, ENGINE_MPV);
    }

    public static void putEngine(int engine) {
        Prefers.put("player_engine", Math.clamp(engine, ENGINE_EXO, ENGINE_MPV));
        if (isExo() && DecodeSetting.isTunnel()) putRender(RENDER_SURFACE);
    }

    public static boolean isExo() {
        return getEngine() == ENGINE_EXO;
    }

    public static boolean isMpv() {
        return getEngine() == ENGINE_MPV;
    }

    public static boolean isDebug() {
        return Prefers.getBoolean("player_debug");
    }

    public static void putDebug(boolean debug) {
        Prefers.put("player_debug", debug);
    }

    public static boolean isLibass() {
        return Prefers.getBoolean("player_libass", true);
    }

    public static void putLibass(boolean libass) {
        Prefers.put("player_libass", libass);
    }

    public static boolean isMpvGpuNext() {
        return Prefers.getBoolean("mpv_gpu_next");
    }

    public static void putMpvGpuNext(boolean gpuNext) {
        Prefers.put("mpv_gpu_next", gpuNext);
    }

    public static boolean isMpvVulkan() {
        return Prefers.getBoolean("mpv_vulkan");
    }

    public static void putMpvVulkan(boolean vulkan) {
        Prefers.put("mpv_vulkan", vulkan);
    }

    public static int getRender() {
        return Math.clamp(Prefers.getInt("render", RENDER_SURFACE), RENDER_SURFACE, RENDER_TEXTURE);
    }

    public static void putRender(int render) {
        Prefers.put("render", Math.clamp(render, RENDER_SURFACE, RENDER_TEXTURE));
        if (isExo() && DecodeSetting.isTunnel() && getRender() == RENDER_TEXTURE) DecodeSetting.putTunnel(false);
    }

    public static int getSize() {
        return Math.clamp(Prefers.getInt("size", 2), MIN_SIZE, MAX_SIZE);
    }

    public static void putSize(int size) {
        Prefers.put("size", Math.clamp(size, MIN_SIZE, MAX_SIZE));
    }

    public static int getScale() {
        return Math.clamp(Prefers.getInt("scale"), MIN_SCALE, MAX_SCALE);
    }

    public static void putScale(int scale) {
        Prefers.put("scale", Math.clamp(scale, MIN_SCALE, MAX_SCALE));
    }

    public static int getBackground() {
        return Math.clamp(Prefers.getInt("background", 2), MIN_BACKGROUND, MAX_BACKGROUND);
    }

    public static void putBackground(int background) {
        Prefers.put("background", Math.clamp(background, MIN_BACKGROUND, MAX_BACKGROUND));
    }

    public static boolean isBackgroundOff() {
        return getBackground() == 0;
    }

    public static boolean isBackgroundOn() {
        return getBackground() == 1 || getBackground() == 2;
    }

    public static boolean isBackgroundPiP() {
        return getBackground() == 2;
    }

    // 屏显（常驻 OSD）：默认全关 = 现行为，用户在屏显设置里开哪项常驻哪项。
    public static boolean isOsdTitle() { return Prefers.getBoolean("osd_title"); }
    public static void putOsdTitle(boolean v) { Prefers.put("osd_title", v); }
    public static boolean isOsdSize() { return Prefers.getBoolean("osd_size"); }
    public static void putOsdSize(boolean v) { Prefers.put("osd_size", v); }
    public static boolean isOsdClock() { return Prefers.getBoolean("osd_clock"); }
    public static void putOsdClock(boolean v) { Prefers.put("osd_clock", v); }
    public static boolean isOsdProgress() { return Prefers.getBoolean("osd_progress"); }
    public static void putOsdProgress(boolean v) { Prefers.put("osd_progress", v); }
    public static boolean isOsdSpeed() { return Prefers.getBoolean("osd_speed"); }
    public static void putOsdSpeed(boolean v) { Prefers.put("osd_speed", v); }

    /** 详情页线路测速开关，默认关；关时不测速、不显示速度。 */
    public static boolean isLineSpeedTest() {
        return Prefers.getBoolean("line_speed_test", false);
    }

    public static void putLineSpeedTest(boolean test) {
        Prefers.put("line_speed_test", test);
    }

    /** 详情页测速完成后自动按速度降序排线路组，默认关；仅测速开启时生效。 */
    public static boolean isAutoSortSpeed() {
        return Prefers.getBoolean("auto_sort_speed");
    }

    public static void putAutoSortSpeed(boolean auto) {
        Prefers.put("auto_sort_speed", auto);
    }

    public static int getBuffer() {
        return Math.clamp(Prefers.getInt("buffer"), MIN_BUFFER, MAX_BUFFER);
    }

    public static void putBuffer(int buffer) {
        Prefers.put("buffer", Math.clamp(buffer, MIN_BUFFER, MAX_BUFFER));
    }
}
