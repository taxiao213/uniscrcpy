package com.uniscrcpy.adapter.ios;

import java.util.Map;

/**
 * Apple 硬件标识符（lockdown ProductType，如 "iPhone18,5"）→ 营销名称（"iPhone 17e"）。
 * 设备经 USB 只上报标识符，营销名不在任何通信字段里，只能离线映射。
 *
 * <p>表移植自 iphone-control fork {@code ictl-device/src/models.rs}（数据源 DeviceKit
 * commit fab82bd9，Apache-2.0，许可声明见 fork THIRD_PARTY.md 与本项目
 * THIRD-PARTY-NOTICES）——保持与 daemon 侧同源，避免两张表漂移。未知标识符（新机型）
 * 原样返回：显示工程标识符优于显示错误名字；daemon 升级表后此处同步即可。</p>
 *
 * <p>用途=显示层统一（设备卡片名/窗口标题/搜索），serial(UDID) 与 daemon 侧日志
 * 仍保留原始 ProductType 供诊断。</p>
 */
public final class IosModelNames {

    private static final Map<String, String> NAMES = Map.ofEntries(
            // ---- iPhone ----
            Map.entry("iPhone3,1", "iPhone 4"), Map.entry("iPhone3,2", "iPhone 4"),
            Map.entry("iPhone3,3", "iPhone 4"), Map.entry("iPhone4,1", "iPhone 4s"),
            Map.entry("iPhone5,1", "iPhone 5"), Map.entry("iPhone5,2", "iPhone 5"),
            Map.entry("iPhone5,3", "iPhone 5c"), Map.entry("iPhone5,4", "iPhone 5c"),
            Map.entry("iPhone6,1", "iPhone 5s"), Map.entry("iPhone6,2", "iPhone 5s"),
            Map.entry("iPhone7,2", "iPhone 6"), Map.entry("iPhone7,1", "iPhone 6 Plus"),
            Map.entry("iPhone8,1", "iPhone 6s"), Map.entry("iPhone8,2", "iPhone 6s Plus"),
            Map.entry("iPhone8,4", "iPhone SE"),
            Map.entry("iPhone9,1", "iPhone 7"), Map.entry("iPhone9,3", "iPhone 7"),
            Map.entry("iPhone9,2", "iPhone 7 Plus"), Map.entry("iPhone9,4", "iPhone 7 Plus"),
            Map.entry("iPhone10,1", "iPhone 8"), Map.entry("iPhone10,4", "iPhone 8"),
            Map.entry("iPhone10,2", "iPhone 8 Plus"), Map.entry("iPhone10,5", "iPhone 8 Plus"),
            Map.entry("iPhone10,3", "iPhone X"), Map.entry("iPhone10,6", "iPhone X"),
            Map.entry("iPhone11,2", "iPhone Xs"), Map.entry("iPhone11,4", "iPhone Xs Max"),
            Map.entry("iPhone11,6", "iPhone Xs Max"), Map.entry("iPhone11,8", "iPhone XR"),
            Map.entry("iPhone12,1", "iPhone 11"), Map.entry("iPhone12,3", "iPhone 11 Pro"),
            Map.entry("iPhone12,5", "iPhone 11 Pro Max"),
            Map.entry("iPhone12,8", "iPhone SE (2nd generation)"),
            Map.entry("iPhone13,1", "iPhone 12 mini"), Map.entry("iPhone13,2", "iPhone 12"),
            Map.entry("iPhone13,3", "iPhone 12 Pro"), Map.entry("iPhone13,4", "iPhone 12 Pro Max"),
            Map.entry("iPhone14,4", "iPhone 13 mini"), Map.entry("iPhone14,5", "iPhone 13"),
            Map.entry("iPhone14,2", "iPhone 13 Pro"), Map.entry("iPhone14,3", "iPhone 13 Pro Max"),
            Map.entry("iPhone14,6", "iPhone SE (3rd generation)"),
            Map.entry("iPhone14,7", "iPhone 14"), Map.entry("iPhone14,8", "iPhone 14 Plus"),
            Map.entry("iPhone15,2", "iPhone 14 Pro"), Map.entry("iPhone15,3", "iPhone 14 Pro Max"),
            Map.entry("iPhone15,4", "iPhone 15"), Map.entry("iPhone15,5", "iPhone 15 Plus"),
            Map.entry("iPhone16,1", "iPhone 15 Pro"), Map.entry("iPhone16,2", "iPhone 15 Pro Max"),
            Map.entry("iPhone17,1", "iPhone 16 Pro"), Map.entry("iPhone17,2", "iPhone 16 Pro Max"),
            Map.entry("iPhone17,3", "iPhone 16"), Map.entry("iPhone17,4", "iPhone 16 Plus"),
            Map.entry("iPhone17,5", "iPhone 16e"),
            Map.entry("iPhone18,1", "iPhone 17 Pro"), Map.entry("iPhone18,2", "iPhone 17 Pro Max"),
            Map.entry("iPhone18,3", "iPhone 17"), Map.entry("iPhone18,4", "iPhone Air"),
            Map.entry("iPhone18,5", "iPhone 17e"),
            Map.entry("iPhone19,2", "iPhone 18 Pro"), Map.entry("iPhone19,3", "iPhone 18 Pro Max"),
            Map.entry("iPhone19,7", "iPhone 18 Pro Max"), Map.entry("iPhone19,4", "iPhone Duo"),
            // ---- iPad ----
            Map.entry("iPad2,1", "iPad 2"), Map.entry("iPad2,2", "iPad 2"),
            Map.entry("iPad2,3", "iPad 2"), Map.entry("iPad2,4", "iPad 2"),
            Map.entry("iPad3,1", "iPad (3rd generation)"), Map.entry("iPad3,2", "iPad (3rd generation)"),
            Map.entry("iPad3,3", "iPad (3rd generation)"), Map.entry("iPad3,4", "iPad (4th generation)"),
            Map.entry("iPad3,5", "iPad (4th generation)"), Map.entry("iPad3,6", "iPad (4th generation)"),
            Map.entry("iPad4,1", "iPad Air"), Map.entry("iPad4,2", "iPad Air"),
            Map.entry("iPad4,3", "iPad Air"), Map.entry("iPad5,3", "iPad Air 2"),
            Map.entry("iPad5,4", "iPad Air 2"),
            Map.entry("iPad6,11", "iPad (5th generation)"), Map.entry("iPad6,12", "iPad (5th generation)"),
            Map.entry("iPad7,5", "iPad (6th generation)"), Map.entry("iPad7,6", "iPad (6th generation)"),
            Map.entry("iPad11,3", "iPad Air (3rd generation)"), Map.entry("iPad11,4", "iPad Air (3rd generation)"),
            Map.entry("iPad7,11", "iPad (7th generation)"), Map.entry("iPad7,12", "iPad (7th generation)"),
            Map.entry("iPad11,6", "iPad (8th generation)"), Map.entry("iPad11,7", "iPad (8th generation)"),
            Map.entry("iPad12,1", "iPad (9th generation)"), Map.entry("iPad12,2", "iPad (9th generation)"),
            Map.entry("iPad13,18", "iPad (10th generation)"), Map.entry("iPad13,19", "iPad (10th generation)"),
            Map.entry("iPad15,7", "iPad (A16)"), Map.entry("iPad15,8", "iPad (A16)"),
            Map.entry("iPad13,1", "iPad Air (4th generation)"), Map.entry("iPad13,2", "iPad Air (4th generation)"),
            Map.entry("iPad13,16", "iPad Air (5th generation)"), Map.entry("iPad13,17", "iPad Air (5th generation)"),
            Map.entry("iPad14,8", "iPad Air (11-inch) (M2)"), Map.entry("iPad14,9", "iPad Air (11-inch) (M2)"),
            Map.entry("iPad14,10", "iPad Air (13-inch) (M2)"), Map.entry("iPad14,11", "iPad Air (13-inch) (M2)"),
            Map.entry("iPad15,3", "iPad Air (11-inch) (M3)"), Map.entry("iPad15,4", "iPad Air (11-inch) (M3)"),
            Map.entry("iPad15,5", "iPad Air (13-inch) (M3)"), Map.entry("iPad15,6", "iPad Air (13-inch) (M3)"),
            Map.entry("iPad16,8", "iPad Air (11-inch) (M4)"), Map.entry("iPad16,9", "iPad Air (11-inch) (M4)"),
            Map.entry("iPad16,10", "iPad Air (13-inch) (M4)"), Map.entry("iPad16,11", "iPad Air (13-inch) (M4)"),
            Map.entry("iPad2,5", "iPad mini"), Map.entry("iPad2,6", "iPad mini"),
            Map.entry("iPad2,7", "iPad mini"), Map.entry("iPad4,4", "iPad mini 2"),
            Map.entry("iPad4,5", "iPad mini 2"), Map.entry("iPad4,6", "iPad mini 2"),
            Map.entry("iPad4,7", "iPad mini 3"), Map.entry("iPad4,8", "iPad mini 3"),
            Map.entry("iPad4,9", "iPad mini 3"), Map.entry("iPad5,1", "iPad mini 4"),
            Map.entry("iPad5,2", "iPad mini 4"), Map.entry("iPad11,1", "iPad mini (5th generation)"),
            Map.entry("iPad11,2", "iPad mini (5th generation)"), Map.entry("iPad14,1", "iPad mini (6th generation)"),
            Map.entry("iPad14,2", "iPad mini (6th generation)"), Map.entry("iPad16,1", "iPad mini (A17 Pro)"),
            Map.entry("iPad16,2", "iPad mini (A17 Pro)"),
            Map.entry("iPad6,3", "iPad Pro (9.7-inch)"), Map.entry("iPad6,4", "iPad Pro (9.7-inch)"),
            Map.entry("iPad6,7", "iPad Pro (12.9-inch)"), Map.entry("iPad6,8", "iPad Pro (12.9-inch)"),
            Map.entry("iPad7,1", "iPad Pro (12.9-inch) (2nd generation)"),
            Map.entry("iPad7,2", "iPad Pro (12.9-inch) (2nd generation)"),
            Map.entry("iPad7,3", "iPad Pro (10.5-inch)"), Map.entry("iPad7,4", "iPad Pro (10.5-inch)"),
            Map.entry("iPad8,1", "iPad Pro (11-inch)"), Map.entry("iPad8,2", "iPad Pro (11-inch)"),
            Map.entry("iPad8,3", "iPad Pro (11-inch)"), Map.entry("iPad8,4", "iPad Pro (11-inch)"),
            Map.entry("iPad8,5", "iPad Pro (12.9-inch) (3rd generation)"),
            Map.entry("iPad8,6", "iPad Pro (12.9-inch) (3rd generation)"),
            Map.entry("iPad8,7", "iPad Pro (12.9-inch) (3rd generation)"),
            Map.entry("iPad8,8", "iPad Pro (12.9-inch) (3rd generation)"),
            Map.entry("iPad8,9", "iPad Pro (11-inch) (2nd generation)"),
            Map.entry("iPad8,10", "iPad Pro (11-inch) (2nd generation)"),
            Map.entry("iPad8,11", "iPad Pro (12.9-inch) (4th generation)"),
            Map.entry("iPad8,12", "iPad Pro (12.9-inch) (4th generation)"),
            Map.entry("iPad13,4", "iPad Pro (11-inch) (3rd generation)"),
            Map.entry("iPad13,5", "iPad Pro (11-inch) (3rd generation)"),
            Map.entry("iPad13,6", "iPad Pro (11-inch) (3rd generation)"),
            Map.entry("iPad13,7", "iPad Pro (11-inch) (3rd generation)"),
            Map.entry("iPad13,8", "iPad Pro (12.9-inch) (5th generation)"),
            Map.entry("iPad13,9", "iPad Pro (12.9-inch) (5th generation)"),
            Map.entry("iPad13,10", "iPad Pro (12.9-inch) (5th generation)"),
            Map.entry("iPad13,11", "iPad Pro (12.9-inch) (5th generation)"),
            Map.entry("iPad14,3", "iPad Pro (11-inch) (4th generation)"),
            Map.entry("iPad14,4", "iPad Pro (11-inch) (4th generation)"),
            Map.entry("iPad14,5", "iPad Pro (12.9-inch) (6th generation)"),
            Map.entry("iPad14,6", "iPad Pro (12.9-inch) (6th generation)"),
            Map.entry("iPad16,3", "iPad Pro (11-inch) (M4)"), Map.entry("iPad16,4", "iPad Pro (11-inch) (M4)"),
            Map.entry("iPad16,5", "iPad Pro (13-inch) (M4)"), Map.entry("iPad16,6", "iPad Pro (13-inch) (M4)"),
            Map.entry("iPad17,1", "iPad Pro (11-inch) (M5)"), Map.entry("iPad17,2", "iPad Pro (11-inch) (M5)"),
            Map.entry("iPad17,3", "iPad Pro (13-inch) (M5)"), Map.entry("iPad17,4", "iPad Pro (13-inch) (M5)"));

    private IosModelNames() {
    }

    /** 标识符 → 营销名；未知（新机型/非标识符/空）原样返回（显示工程标识符优于显示错名）。 */
    public static String displayName(String productType) {
        if (productType == null || productType.isBlank()) {
            return productType;
        }
        String name = NAMES.get(productType.trim());
        return name != null ? name : productType;
    }

    /** 已收录条目数（测试与同步核对用）。 */
    public static int knownCount() {
        return NAMES.size();
    }
}
