package com.uniscrcpy.adapter.ios.mdns;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DnsResponderTest {

    @Test
    void matchingNamesReturnsAllAirPlayAndRaopQueries() {
        List<String> names = List.of("_googlecast._tcp.local", "_raop._tcp.local", "_airplay._tcp.local");
        assertThat(DnsResponder.matchingNames(names))
                .isEqualTo("_raop._tcp.local,_airplay._tcp.local");
    }

    @Test
    void matchingNamesReturnsEmptyWhenUnrelated() {
        assertThat(DnsResponder.matchingNames(List.of("_ipp._tcp.local", "_http._tcp.local"))).isEmpty();
    }

    @Test
    void encodeResponseClearsCacheFlushOnPtrRecordsOnly() {
        DnsPacket.Record ptr = new DnsPacket.Record("_airplay._tcp.local.", DnsPacket.TYPE_PTR, 4500,
                DnsPacket.rdataPtr("uniscrcpy._airplay._tcp.local."));
        DnsPacket.Record a = new DnsPacket.Record("uniscrcpy.local.", DnsPacket.TYPE_A, 4500,
                DnsPacket.rdataA(new byte[]{(byte) 192, (byte) 168, 31, (byte) 139}));
        byte[] pkt = DnsPacket.encodeResponse(List.of(ptr, a));
        // RFC 1035/6762 header must be exactly 12 bytes: ID(2) Flags(2) QD(2) AN(2) NS(2) AR(2)
        assertThat(pkt[0] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[1] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[2] & 0xFF).isEqualTo(0x84);
        assertThat(pkt[3] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[4] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[5] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[6] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[7] & 0xFF).isEqualTo(0x02); // ANCOUNT = 2
        assertThat(pkt[8] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[9] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[10] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[11] & 0xFF).isEqualTo(0x00);
        // First record starts at offset 12 -> skip PTR name + 2B type -> class bytes
        int ptrClassOff = 12 + DnsPacket.encodeName(ptr.name()).length + 2;
        assertThat(pkt[ptrClassOff] & 0xFF).isEqualTo(0x00);
        assertThat(pkt[ptrClassOff + 1] & 0xFF).isEqualTo(0x01);
        // Skip PTR record to A record class bytes
        int ptrRdataLen = ((pkt[ptrClassOff + 6] & 0xFF) << 8) | (pkt[ptrClassOff + 7] & 0xFF);
        int aOff = ptrClassOff + 8 + ptrRdataLen;
        int aClassOff = aOff + DnsPacket.encodeName(a.name()).length + 2;
        assertThat(pkt[aClassOff] & 0xFF).isEqualTo(0x80);
        assertThat(pkt[aClassOff + 1] & 0xFF).isEqualTo(0x01);
    }
}
