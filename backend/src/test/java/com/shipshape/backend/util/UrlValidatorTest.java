package com.shipshape.backend.util;

import com.shipshape.backend.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UrlValidatorTest {
    @ParameterizedTest
    @ValueSource(strings = {"93.184.215.14", "2606:4700:4700::1111"})
    void acceptsPublicIPv4AndIPv6(String address) throws Exception {
        assertDoesNotThrow(() -> UrlValidator.validateAddress(InetAddress.getByName(address)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0", "127.0.0.1", "10.0.0.1", "172.31.0.1", "192.168.0.1", "224.0.0.1",
            "169.254.169.254", "100.100.100.200", "168.63.129.16", "198.18.0.1",
            "::", "::1", "fd00:ec2::254", "fe80::1", "ff02::1", "::ffff:127.0.0.1",
            "64:ff9b::c000:201", "2001:db8::1", "2002::1", "3fff::1"
    })
    void rejectsInternalMetadataAndSpecialUseAddresses(String literal) throws Exception {
        // Numeric parsing only: this test does not connect to any destination.
        InetAddress address = InetAddress.getByName(literal);
        assertEquals("Host not allowed",
                assertThrows(BadRequestException.class, () -> UrlValidator.validateAddress(address)).getMessage());
    }

    @Test
    void rejectsScopedIpv6Uri() {
        assertThrows(BadRequestException.class, () -> UrlValidator.parseHttpUri("http://[fe80::1%25fixture]/"));
    }
}
