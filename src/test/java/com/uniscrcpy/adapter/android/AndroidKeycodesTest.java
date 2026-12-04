package com.uniscrcpy.adapter.android;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AndroidKeycodesTest {

    @Test
    void lowerAndDigits() {
        assertThat(AndroidKeycodes.keyCodeFor('a')).isEqualTo(29);
        assertThat(AndroidKeycodes.keyCodeFor('z')).isEqualTo(54);
        assertThat(AndroidKeycodes.keyCodeFor('0')).isEqualTo(7);
        assertThat(AndroidKeycodes.keyCodeFor('9')).isEqualTo(16);
        assertThat(AndroidKeycodes.keyCodeFor(' ')).isEqualTo(AndroidKeycodes.AKEYCODE_SPACE);
        assertThat(AndroidKeycodes.keyCodeFor('\n')).isEqualTo(AndroidKeycodes.AKEYCODE_ENTER);
    }

    @Test
    void unmappedCharFallsBackToText() {
        assertThat(AndroidKeycodes.keyCodeFor('中')).isNull();
        assertThat(AndroidKeycodes.keyCodeFor((char) 0x1F600)).isNull();
    }

    @Test
    void shiftOnlyForUppercase() {
        assertThat(AndroidKeycodes.needsShift('A')).isTrue();
        assertThat(AndroidKeycodes.needsShift('a')).isFalse();
        assertThat(AndroidKeycodes.needsShift('5')).isFalse();
    }
}
