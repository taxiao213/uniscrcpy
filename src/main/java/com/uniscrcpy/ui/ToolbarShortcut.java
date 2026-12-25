package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.util.AppConfig;
import javafx.scene.Group;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 投屏窗口右侧工具条可自定义的中间按钮枚举及按平台序列化/能力裁剪工具。
 *
 * <p>顶部（关闭/菜单）与底部（返回/主页/最近任务）固定不变，仅中间区域可增删和拖拽排序；
 * 默认包含置顶（紧跟菜单下方）、截图、旋转、熄屏投屏、电源、音量±、粘贴、输入文本（按平台能力裁剪）。</p>
 */
public enum ToolbarShortcut {
    TOP("top", "st.top", true),
    SHOT("shot", "st.shot", true),
    ROTATE("rotate", "st.rotate", true),
    SCREEN_OFF("screenOff", "st.screenOff", true),
    POWER("power", "st.power", true),
    VOL_UP("volUp", "st.volUp", true),
    VOL_DOWN("volDown", "st.volDown", true),
    PASTE("paste", "st.paste", true),
    TEXT_INPUT("textInput", "st.textInput", true);

    private static final Map<String, ToolbarShortcut> BY_ID = new LinkedHashMap<>();

    static {
        for (ToolbarShortcut item : values()) {
            BY_ID.put(item.id, item);
        }
    }

    private final String id;
    private final String labelKey;
    private final boolean defaultIncluded;

    ToolbarShortcut(String id, String labelKey, boolean defaultIncluded) {
        this.id = id;
        this.labelKey = labelKey;
        this.defaultIncluded = defaultIncluded;
    }

    public String id() {
        return id;
    }

    public String labelKey() {
        return labelKey;
    }

    public boolean defaultIncluded() {
        return defaultIncluded;
    }

    public boolean supported(DeviceCaps caps) {
        return switch (this) {
            case SHOT -> caps.video();
            case ROTATE -> caps.keys() && caps.rotation();
            case SCREEN_OFF -> caps.keys() && caps.displayPower();
            case POWER, VOL_UP, VOL_DOWN -> caps.keys();
            case PASTE, TEXT_INPUT -> caps.text();
            case TOP -> true;
        };
    }

    public Group icon(double size) {
        return switch (this) {
            case SHOT -> ToolIcons.svg(ToolIcons.CAMERA, size, true);
            case ROTATE -> ToolIcons.svg(ToolIcons.ROTATE, size);
            case SCREEN_OFF -> ToolIcons.svg(ToolIcons.DARK_MODE, size);
            case POWER -> ToolIcons.svg(ToolIcons.POWER, size);
            case VOL_UP -> ToolIcons.svg(ToolIcons.VOL_UP, size);
            case VOL_DOWN -> ToolIcons.svg(ToolIcons.VOL_DOWN, size);
            case PASTE -> ToolIcons.svg(ToolIcons.PASTE, size);
            case TOP -> ToolIcons.svg(ToolIcons.PIN, size);
            case TEXT_INPUT -> ToolIcons.svg(ToolIcons.KEYBOARD, size);
        };
    }

    public static String configKey(Platform platform) {
        return (platform == null ? Platform.ANDROID : platform).name().toLowerCase(Locale.ROOT);
    }

    /**
     * 自定义弹窗展示按钮时使用的平台能力基准。
     * iOS USB 与 AirPlay 共用同一份配置，按 iOS USB（iosNativeControl）能力展示。
     */
    public static DeviceCaps customizationCaps(Platform platform) {
        if (platform == null) {
            return DeviceCaps.android();
        }
        return switch (platform) {
            case ANDROID -> DeviceCaps.android();
            case HARMONY -> DeviceCaps.harmony();
            case IOS -> DeviceCaps.iosNativeControl();
        };
    }

    public static List<ToolbarShortcut> defaultOrder(DeviceCaps caps) {
        List<ToolbarShortcut> out = new ArrayList<>();
        for (ToolbarShortcut item : values()) {
            if (item.defaultIncluded && item.supported(caps)) {
                out.add(item);
            }
        }
        return out;
    }

    public static List<ToolbarShortcut> availableFor(DeviceCaps caps) {
        List<ToolbarShortcut> out = new ArrayList<>();
        for (ToolbarShortcut item : values()) {
            if (item.supported(caps)) {
                out.add(item);
            }
        }
        return out;
    }

    public static List<ToolbarShortcut> parse(String csv, DeviceCaps caps) {
        if (csv == null) {
            return defaultOrder(caps);
        }
        Set<ToolbarShortcut> out = new LinkedHashSet<>();
        for (String token : csv.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            ToolbarShortcut item = BY_ID.get(trimmed);
            if (item != null && item.supported(caps)) {
                out.add(item);
            }
        }
        return new ArrayList<>(out);
    }

    public static String serialize(List<ToolbarShortcut> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        Set<String> ids = new LinkedHashSet<>();
        for (ToolbarShortcut item : items) {
            if (item != null) {
                ids.add(item.id);
            }
        }
        return String.join(",", ids);
    }

    /** 按渲染窗口自身能力读取并过滤当前平台的快捷按钮顺序。 */
    public static List<ToolbarShortcut> loadFor(AppConfig config, Platform platform, DeviceCaps renderCaps) {
        if (config == null) {
            return defaultOrder(renderCaps);
        }
        String raw = config.toolbarShortcuts(configKey(platform));
        return parse(raw, renderCaps);
    }

    /** 按平台编辑基准（iOS 按 USB）读取当前平台的快捷按钮顺序。 */
    public static List<ToolbarShortcut> loadForEditing(AppConfig config, Platform platform) {
        return loadFor(config, platform, customizationCaps(platform));
    }
}
