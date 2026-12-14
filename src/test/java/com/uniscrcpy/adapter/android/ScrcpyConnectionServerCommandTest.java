package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.VideoConfig;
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
                "max_fps=60", "audio=false", "scid=0a1b2c3d", "stay_awake=true",
                "clipboard_autosync=true");
        // GOP 周期参数禁用（2026-12-13 OPPO/MTK 真机）：i-frame-interval=2 使 MTK 编码器
        // 出全黑帧；录屏 IDR 等待改由 TYPE_RESET_VIDEO 重建编码器实现（见 startRecording）
        assertThat(parts).doesNotContain("video_codec_options=i-frame-interval=2");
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
    void uniqueRemotePathAvoidsStaleRootOwnedFile() {
        // 真机踩坑：覆盖其他工具留下的 root 属主 /data/local/tmp/scrcpy-server.jar 会
        // "remote couldn't create file: Permission denied" → 必须按 scid 唯一命名
        String scid = "0a1b2c3d";
        String remotePath = "/data/local/tmp/uniscrcpy-server-" + scid + ".jar";
        List<String> parts = ScrcpyConnection.serverCommand(remotePath, "3.3.4",
                new VideoConfig(720, 20, 60, 2000, 1), scid, false, false);
        assertThat(parts.get(0)).startsWith("CLASSPATH=/data/local/tmp/uniscrcpy-server-0a1b2c3d.jar ");
        assertThat(parts.get(0)).doesNotContain("scrcpy-server.jar");
    }

    @Test
    void audioEnabledRequestsAacCodec() {
        // scrcpy 3.x 默认 opus，客户端仅支持 AAC 解码 → 必须显式 audio_codec=aac
        List<String> parts = ScrcpyConnection.serverCommand("/x", "3.3.4",
                new VideoConfig(0, 8, 30, 2000, 1), "abcdef01", true, false);
        assertThat(parts).contains("audio=true", "audio_codec=aac");
        List<String> noAudio = ScrcpyConnection.serverCommand("/x", "3.3.4",
                new VideoConfig(0, 8, 30, 2000, 1), "abcdef01", false, false);
        assertThat(noAudio).contains("audio=false");
        assertThat(noAudio).doesNotContain("audio_codec=aac");
    }

    @Test
    void audioGatedBySdk() {
        assertThat(ScrcpyConnection.audioSupported(30)).isTrue();
        assertThat(ScrcpyConnection.audioSupported(33)).isTrue();
        assertThat(ScrcpyConnection.audioSupported(29)).isFalse(); // Android 10
        assertThat(ScrcpyConnection.audioSupported(0)).isFalse();  // 探测失败默认关闭
    }
}
