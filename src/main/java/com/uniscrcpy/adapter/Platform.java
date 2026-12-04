package com.uniscrcpy.adapter;

/**
 * 设备平台。每个平台一个 {@link DeviceAdapter} 实现，UI/会话层据此做能力裁剪与徽标展示。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public enum Platform {
    ANDROID("Android"),
    HARMONY("HarmonyOS"),
    IOS("iOS");

    private final String displayName;

    Platform(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
