package com.hnscrcpy.adapter.android;

import com.hnscrcpy.adapter.VideoConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** server 启动命令 golden 测试（参数白名单按 scrcpy-server v3.3.4 锁定）。 */
class ScrcpyConnectionServerCommandTest {

    @Test
    void fullCommandWithoutAudio() {
        List<String> parts = ScrcpyConnection.serverCommand("/data/local/tmp/scrcpy-server.jar",
                "3.3.4", new VideoConfig(720, 20, 60, 2000, 1), "0a1b2c3d", false, false);
        assertThat(parts.get(0)).isEqualTo(
                "CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / com.genymobile.scrcpy.Server 3.3.4");
        assertThat(parts).contains("log_level=info", "max_size=720", "video_bit_rate=20000000",
                "max_fps=60", "audio=false", "scid=0a1b2c3d", "stay_awake=true");
        assertThat(parts).doesNotContain("tunnel_forward=true");
    }

    @Test
    void forwardModeAddsTunnelForward() {
        List<String> parts = ScrcpyConnection.serverCommand("/x", "3.3.4",
                new VideoConfig(0, 8, 30, 2000, 1), "abcdef01", false, true);
        assertThat(parts).contains("tunnel_forward=true");
        assertThat(parts).doesNotContain("max_size=0"); // maxSize=0 时省略
    }

    @Test
    void audioGatedBySdk() {
        assertThat(ScrcpyConnection.audioSupported(30)).isTrue();
        assertThat(ScrcpyConnection.audioSupported(33)).isTrue();
        assertThat(ScrcpyConnection.audioSupported(29)).isFalse(); // Android 10
        assertThat(ScrcpyConnection.audioSupported(0)).isFalse();  // 探测失败默认关闭
    }
}
