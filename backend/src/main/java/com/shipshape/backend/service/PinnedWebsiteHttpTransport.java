package com.shipshape.backend.service;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.BasicHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.Timeout;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

final class PinnedWebsiteHttpTransport implements WebsiteHttpTransport {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final DnsResolver NO_DNS_FALLBACK = new DnsResolver() {
        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            throw new UnknownHostException("Unpinned destination");
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            throw new UnknownHostException("Unpinned destination");
        }
    };

    private final TlsSocketStrategy tls;

    PinnedWebsiteHttpTransport() {
        this(SSLContexts.createSystemDefault());
    }

    PinnedWebsiteHttpTransport(SSLContext sslContext) {
        tls = ClientTlsStrategyBuilder.create()
                .setSslContext(sslContext)
                .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH)
                .buildClassic();
    }

    @Override
    public Response get(URI uri, InetAddress validatedAddress, Duration timeout) throws IOException {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host.startsWith("[")) {
            host = host.substring(1, host.length() - 1);
        }
        int port = uri.getPort() == -1 ? ("https".equals(scheme) ? 443 : 80) : uri.getPort();
        // HttpHost keeps the numeric socket destination separate from the HTTP and TLS hostname.
        HttpHost target = new HttpHost(scheme, validatedAddress, host, port);
        var operator = new DefaultHttpClientConnectionOperator(
                ignoredProxy -> new Socket(Proxy.NO_PROXY), null, NO_DNS_FALLBACK,
                RegistryBuilder.<TlsSocketStrategy>create().register("https", tls).build());
        var manager = new BasicHttpClientConnectionManager(operator, null);
        Timeout limit = Timeout.ofMilliseconds(timeout.toMillis());
        manager.setConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(Math.min(CONNECT_TIMEOUT.toMillis(), timeout.toMillis())))
                .setSocketTimeout(limit).build());
        manager.setSocketConfig(SocketConfig.custom().setSoTimeout(limit).build());
        manager.setTlsConfig(TlsConfig.custom().setHandshakeTimeout(limit).build());

        // A fresh direct client for each hop cannot reuse another hop's socket or resolve a new target.
        try (var client = HttpClients.custom()
                .setConnectionManager(manager)
                .setRoutePlanner(new DefaultRoutePlanner(null))
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableContentCompression()
                .setUserAgent("ShipShape-PreDeployment-Checker")
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setAuthenticationEnabled(false).setProtocolUpgradeEnabled(false)
                        .setResponseTimeout(limit).build())
                .build()) {
            return client.execute(target, new HttpGet(uri), response -> {
                Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (var header : response.getHeaders()) {
                    headers.computeIfAbsent(header.getName(), key -> new ArrayList<>()).add(header.getValue());
                }
                return new Response(response.getCode(), HttpHeaders.of(headers, (name, value) -> true));
            });
        }
    }
}
