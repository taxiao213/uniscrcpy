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
}
