package com.shipshape.backend.util;

import com.shipshape.backend.exception.BadRequestException;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

public final class UrlValidator {
    private UrlValidator() {
    }

    /** Checks URL syntax and hostname policy. The caller must also validate each resolved address. */
    public static URI parseHttpUri(String url) {
        if (url == null || url.trim().isEmpty()) {
            throw new BadRequestException("URL is required");
        }

        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new BadRequestException("Malformed URL");
        }

        if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new BadRequestException("Unsupported scheme");
        }

        if (uri.getUserInfo() != null) {
            throw new BadRequestException("Credentials not allowed in URL");
        }

        String host = uri.getHost();
        if (host == null || host.isEmpty() || host.indexOf('%') != -1) {
            throw new BadRequestException("Invalid host");
        }
        if (isLocalOrReservedHost(host.toLowerCase(Locale.ROOT))) {
            throw new BadRequestException("Host not allowed");
        }
        if (uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new BadRequestException("Invalid port");
        }

        return uri;
    }

    public static void validateAddress(InetAddress addr) {
        if (isNonPublicAddress(addr)) {
            throw new BadRequestException("Host not allowed");
        }
    }

    private static boolean isLocalOrReservedHost(String hostLower) {
        String name = hostLower.endsWith(".") ? hostLower.substring(0, hostLower.length() - 1) : hostLower;
        return name.equals("localhost") || name.endsWith(".localhost") || name.endsWith(".localdomain")
                || name.endsWith(".local") || name.endsWith(".internal") || name.startsWith("internal")
                || name.contains("metadata") || name.contains("instance-data");
    }

    private static boolean isNonPublicAddress(InetAddress address) {
        if (address instanceof Inet4Address) {
            byte[] bytes = address.getAddress();
            int a = bytes[0] & 0xff;
            int b = bytes[1] & 0xff;
            int c = bytes[2] & 0xff;
            return a == 0 || a == 10 || a == 127 || a >= 224
                    || a == 100 && b >= 64 && b <= 127  // shared carrier space, including metadata addresses
                    || a == 168 && b == 63 && c == 129 && (bytes[3] & 0xff) == 16  // Azure platform address
                    || a == 169 && b == 254
                    || a == 172 && b >= 16 && b <= 31
                    || a == 192 && (b == 0 || b == 168 || b == 88 && c == 99)
                    || a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
                    || a == 203 && b == 0 && c == 113;
        }
        if (address instanceof Inet6Address ipv6) {
            byte[] bytes = address.getAddress();
            int a = bytes[0] & 0xff;
            int b = bytes[1] & 0xff;
            int c = bytes[2] & 0xff;
            int d = bytes[3] & 0xff;
            // Allow global unicast only, excluding special-use, transition, and documentation ranges.
            return ipv6.getScopeId() != 0 || (a & 0xe0) != 0x20
                    || a == 0x20 && b == 0x01 && (c <= 1 || c == 0x0d && d == 0xb8)
                    || a == 0x20 && b == 0x02
                    || a == 0x3f && b == 0xff && (c & 0xf0) == 0;
        }
        return true;
    }
}
