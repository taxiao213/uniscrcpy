package com.uniscrcpy.adapter.android;

import java.util.HashMap;
import java.util.Map;

/**
 * Android AKEYCODE 值与 ASCII 字符快通道映射（frameworks/base KeyEvent 常量）。
 * typeKeyChar 无映射字符时回退 INJECT_TEXT 整段注入。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AndroidKeycodes {

    private AndroidKeycodes() {
    }

    // AKEYCODE_*
    public static final int AKEYCODE_HOME = 3;
    public static final int AKEYCODE_BACK = 4;
    public static final int AKEYCODE_DPAD_UP = 19;
    public static final int AKEYCODE_DPAD_DOWN = 20;
    public static final int AKEYCODE_DPAD_LEFT = 21;
    public static final int AKEYCODE_DPAD_RIGHT = 22;
    public static final int AKEYCODE_VOLUME_UP = 24;
    public static final int AKEYCODE_VOLUME_DOWN = 25;
    public static final int AKEYCODE_POWER = 26;
    public static final int AKEYCODE_ESCAPE = 111;
    public static final int AKEYCODE_TAB = 61;
    public static final int AKEYCODE_SPACE = 62;
    public static final int AKEYCODE_ENTER = 66;
    public static final int AKEYCODE_DEL = 67; // 退格
    public static final int AKEYCODE_GRAVE = 68;
    public static final int AKEYCODE_MINUS = 69;
    public static final int AKEYCODE_EQUALS = 70;
    public static final int AKEYCODE_LEFT_BRACKET = 71;
    public static final int AKEYCODE_RIGHT_BRACKET = 72;
    public static final int AKEYCODE_BACKSLASH = 73;
    public static final int AKEYCODE_SEMICOLON = 74;
    public static final int AKEYCODE_APOSTROPHE = 75;
    public static final int AKEYCODE_SLASH = 76;
    public static final int AKEYCODE_AT = 77;
    public static final int AKEYCODE_PLUS = 81;
    public static final int AKEYCODE_APP_SWITCH = 187; // 最近任务
    public static final int AKEYCODE_COPY = 277;
    public static final int AKEYCODE_CUT = 278;
    public static final int AKEYCODE_PASTE = 279;

    // KeyEvent meta
    public static final int META_SHIFT_ON = 1;

    // MotionEvent action
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;

    // 触摸事件字段取值（scrcpy 客户端同款）
    public static final long POINTER_ID_GENERIC = -1;
    public static final int BUTTON_PRIMARY = 1;
    /** pressure 的 u16 fixed-point 满值（1.0）。 */
    public static final int PRESSURE_FULL = 0xFFFF;

    /** 'a'-'z' → AKEYCODE_A(29)..；'0'-'9' → AKEYCODE_0(7)..；其余常用符号按官方键值。 */
    private static final Map<Character, Integer> CHAR_TO_KEYCODE = buildAsciiMap();

    private static Map<Character, Integer> buildAsciiMap() {
        Map<Character, Integer> m = new HashMap<>();
        for (char c = 'a'; c <= 'z'; c++) {
            m.put(c, 29 + (c - 'a'));            // AKEYCODE_A = 29
        }
        for (char c = '0'; c <= '9'; c++) {
            m.put(c, 7 + (c - '0'));             // AKEYCODE_0 = 7
        }
        m.put(' ', AKEYCODE_SPACE);
        m.put('\n', AKEYCODE_ENTER);
        m.put('\t', AKEYCODE_TAB);
        m.put('.', 56);   // AKEYCODE_PERIOD
        m.put(',', 55);   // AKEYCODE_COMMA
        m.put('-', AKEYCODE_MINUS);
        m.put('=', AKEYCODE_EQUALS);
        m.put('/', AKEYCODE_SLASH);
        m.put(';', AKEYCODE_SEMICOLON);
        m.put('\'', AKEYCODE_APOSTROPHE);
        m.put('[', AKEYCODE_LEFT_BRACKET);
        m.put(']', AKEYCODE_RIGHT_BRACKET);
        m.put('\\', AKEYCODE_BACKSLASH);
        m.put('`', AKEYCODE_GRAVE);
        m.put('@', AKEYCODE_AT);
        m.put('+', AKEYCODE_PLUS);
        return m;
    }

    /**
     * @return 键码；无映射返回 null（调用方回退 INJECT_TEXT）。
     */
    public static Integer keyCodeFor(char c) {
        return CHAR_TO_KEYCODE.get(c);
    }

    /** 是否需要 Shift（大写字母；其余上档符号走 INJECT_TEXT 更可靠）。 */
    public static boolean needsShift(char c) {
        return c >= 'A' && c <= 'Z';
    }
}
