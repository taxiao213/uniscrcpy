package com.uniscrcpy.adapter.ios;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IosAirPlayGopTest {

    private static final byte[] PARAMS = {0, 0, 0, 1, 0x27, 0x64, 0, 0, 0, 1, 0x28, 0x11};
    private static final byte[] IDR = {0, 0, 0, 1, 0x25, (byte) 0x88, 0x01};
    private static final byte[] P1 = {0, 0, 0, 1, 0x21, (byte) 0x9a, 0x01};
    private static final byte[] P2 = {0, 0, 0, 1, 0x21, (byte) 0x9a, 0x02};
    private static final byte[] P3 = {0, 0, 0, 1, 0x21, (byte) 0x9a, 0x03};

    @Test
    void snapshotPreservesContiguousGopChainFromLatestIdr() {
        IosAirPlayManager.SessionState st = new IosAirPlayManager.SessionState();
        st.recordFrame(PARAMS);
        st.recordFrame(IDR);
        st.recordFrame(P1);
        st.recordFrame(P2);

        List<byte[]> snap = st.beginConsumeAndSnapshot();
        assertThat(snap).containsExactly(PARAMS, IDR, P1, P2);
        assertThat(st.streamReady).isTrue();

        // After switching to live consume, new frames enter st.frames without any gap
        st.recordFrame(P3);
        assertThat(st.frames.poll()).isEqualTo(P3);
        assertThat(st.frames).isEmpty();
    }

    @Test
    void newIdrResetsGopWithCachedParams() {
        IosAirPlayManager.SessionState st = new IosAirPlayManager.SessionState();
        st.recordFrame(PARAMS);
        st.recordFrame(IDR);
        st.recordFrame(P1);

        byte[] idr2 = {0, 0, 0, 1, 0x25, (byte) 0x88, 0x02};
        st.recordFrame(idr2);
        st.recordFrame(P2);

        assertThat(st.beginConsumeAndSnapshot()).containsExactly(PARAMS, idr2, P2);
    }

    @Test
    void dropsOldPFramesWithoutIdrBeforeSnapshot() {
        IosAirPlayManager.SessionState st = new IosAirPlayManager.SessionState();
        st.recordFrame(P1);
        st.recordFrame(P2);

        assertThat(st.beginConsumeAndSnapshot()).isEmpty();
        assertThat(st.streamReady).isFalse();
    }

    @Test
    void oversizedGopInvalidatesInsteadOfKeepingBrokenHalfChain() {
        IosAirPlayManager.SessionState st = new IosAirPlayManager.SessionState();
        st.recordFrame(PARAMS);
        st.recordFrame(IDR);
        for (int i = 0; i < 305; i++) {
            st.recordFrame(P1);
        }
        assertThat(st.beginConsumeAndSnapshot()).isEmpty();
        assertThat(st.lastParamSets).isEqualTo(PARAMS);
    }

    @Test
    void decodedFramePassesStraightIntoDecoderPumpWithoutJpeg() {
        com.uniscrcpy.core.decode.DecoderPump pump = new com.uniscrcpy.core.decode.DecoderPump("airplay-test");
        java.nio.IntBuffer buf = java.nio.IntBuffer.wrap(new int[]{0xFF010203, 0xFF040506, 0xFF070809, 0xFF0A0B0C});
        com.uniscrcpy.core.decode.VideoFrame f = new com.uniscrcpy.core.decode.VideoFrame(2, 2, buf, 1234L, -1);

        pump.onDecodedFrame(f);

        com.uniscrcpy.core.decode.VideoFrame latest = pump.latestFrame();
        assertThat(latest).isNotNull();
        assertThat(latest.width()).isEqualTo(2);
        assertThat(latest.height()).isEqualTo(2);
        assertThat(latest.ptsMicros()).isEqualTo(1234L);
        assertThat(pump.decodedCount()).isEqualTo(1);
    }
}
