package com.addispatcher.tv.core;

/**
 * 素材切换过渡动画预设（终端内置，后台可按策略/设备下发）。
 *
 * 预设：
 * - none        硬切（默认，与旧行为一致）
 * - fade        淡入淡出（旧画面淡出、新画面淡入的交叉淡化）
 * - slide_left  新画面从右侧滑入，旧画面滑出左侧（向左推）
 * - slide_right 新画面从左侧滑入，旧画面滑出右侧（向右推）
 * - slide_up    新画面从底部滑入，旧画面滑出顶部（向上推）
 * - slide_down  新画面从顶部滑入，旧画面滑出底部（向下推）
 * - zoom        缩放淡入（新画面 0.7 → 1.0 放大渐显，旧画面淡出）
 *
 * 解析优先级：素材级（plan item 的 transition 字段）> 设备级（MQTT transition 指令，
 * 持久化到 SharedPreferences）> 全局默认（bootstrap 的 default_transition）> none。
 *
 * 纯逻辑类，不引用 android.*，便于单元测试。
 */
public final class Transition {
    private Transition() {}

    public static final String NONE = "none";
    public static final String FADE = "fade";
    public static final String SLIDE_LEFT = "slide_left";
    public static final String SLIDE_RIGHT = "slide_right";
    public static final String SLIDE_UP = "slide_up";
    public static final String SLIDE_DOWN = "slide_down";
    public static final String ZOOM = "zoom";

    public static final int DEFAULT_DURATION_MS = 350;
    public static final int MIN_DURATION_MS = 150;
    public static final int MAX_DURATION_MS = 1000;

    /** 是否为受支持的动画名。null / 空串 / 未知值都返回 false。 */
    public static boolean isValid(String mode) {
        return mode != null && (NONE.equals(mode) || FADE.equals(mode)
                || SLIDE_LEFT.equals(mode) || SLIDE_RIGHT.equals(mode)
                || SLIDE_UP.equals(mode) || SLIDE_DOWN.equals(mode)
                || ZOOM.equals(mode));
    }

    /** 合法值原样返回；非法值返回 fallback。 */
    public static String normalize(String mode, String fallback) {
        return isValid(mode) ? mode : fallback;
    }

    /** 时长收敛到 [150, 1000] 毫秒，防止极端值造成黑屏过久或动画不可感知。 */
    public static int normalizeDuration(int ms) {
        if (ms < MIN_DURATION_MS) return MIN_DURATION_MS;
        if (ms > MAX_DURATION_MS) return MAX_DURATION_MS;
        return ms;
    }

    /**
     * 解析生效动画，优先级与显示比例 scale_config 一致：
     * 素材级 > 设备级 > 时段(slot)级 > 全局默认。
     * 空串 / null / 非法值视为「未配置」向下传递，全部未配置回落 none。
     * 注意素材级可显式配 "none" 强制硬切（覆盖下面所有层级）。
     */
    public static String resolve(String itemMode, String deviceMode, String slotMode, String globalMode) {
        if (isValid(itemMode)) return itemMode;
        if (isValid(deviceMode)) return deviceMode;
        if (isValid(slotMode)) return slotMode;
        if (isValid(globalMode)) return globalMode;
        return NONE;
    }
}
