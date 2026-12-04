package com.shipshape.backend.service;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.BasicHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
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
import java.util.function.Supplier;

final class PinnedWebsiteHttpTransport implements WebsiteHttpTransport {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final List<String> CHECKED_HEADERS = List.of(
            "Location", "Strict-Transport-Security", "Content-Security-Policy", "X-Content-Type-Options");
    private static final ManagedHttpClientConnectionFactory CONNECTION_FACTORY = ManagedHttpClientConnectionFactory.builder()
            .http1Config(Http1Config.custom().setMaxLineLength(8192).setMaxHeaderCount(100).build()).build();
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
    private final Supplier<Socket> sockets;

    PinnedWebsiteHttpTransport() {
        this(SSLContexts.createSystemDefault());
    }

    PinnedWebsiteHttpTransport(SSLContext sslContext) {
        this(sslContext, () -> new Socket(Proxy.NO_PROXY));
    }

    PinnedWebsiteHttpTransport(SSLContext sslContext, Supplier<Socket> sockets) {
        tls = ClientTlsStrategyBuilder.create()
                .setSslContext(sslContext)
                .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH)
                .buildClassic();
        this.sockets = sockets;
    }

    @Override
    public Response get(URI uri, InetAddress validatedAddress, Duration timeout, WebsiteCheckDeadline deadline) throws IOException {
        return exchange(uri, validatedAddress, timeout, deadline, new HttpGet(uri), response -> {
            Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (String name : CHECKED_HEADERS) {
                for (var header : response.getHeaders(name)) {
                    headers.computeIfAbsent(name, key -> new ArrayList<>()).add(header.getValue());
                }
            }
            return new Response(response.getCode(), HttpHeaders.of(headers, (name, value) -> true));
        });
    }

    OsvAdvisoryClient.WireResult queryOsv(InetAddress validatedAddress, byte[] payload, Duration timeout,
                                          WebsiteCheckDeadline deadline) throws IOException {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("OSV timeout must be positive");
        }
        URI endpoint = OsvAdvisoryClient.ENDPOINT;
        var request = new HttpPost(endpoint);
        request.setEntity(new ByteArrayEntity(payload, ContentType.APPLICATION_JSON));
        request.setHeader("Accept", "application/json");
        return exchange(endpoint, validatedAddress, timeout, deadline, request, response -> {
            int status = response.getCode();
            if (status != 200) return new OsvAdvisoryClient.WireResult(status, new byte[0]);
            var entity = response.getEntity();
            if (entity == null || entity.getContentLength() > OsvAdvisoryClient.MAX_RESPONSE_BYTES) {
                throw new IOException("Advisory response outside supported bounds");
            }
            // Connection cleanup closes the socket before closing the response; never drain an oversized entity.
            byte[] result = entity.getContent().readNBytes(OsvAdvisoryClient.MAX_RESPONSE_BYTES + 1);
            deadline.remainingNanos();
            return new OsvAdvisoryClient.WireResult(status, result);
        });
    }

    private <T> T exchange(URI uri, InetAddress validatedAddress, Duration timeout, WebsiteCheckDeadline deadline,
                           HttpUriRequestBase request, ResponseReader<T> reader) throws IOException {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host.startsWith("[")) {
            host = host.substring(1, host.length() - 1);
        }
        int port = uri.getPort() == -1 ? ("https".equals(scheme) ? 443 : 80) : uri.getPort();
        // HttpHost keeps the numeric socket destination separate from the HTTP and TLS hostname.
        HttpHost target = new HttpHost(scheme, validatedAddress, host, port);
        var operator = new DefaultHttpClientConnectionOperator(
                ignoredProxy -> deadline.attach(sockets.get()), null, NO_DNS_FALLBACK,
                RegistryBuilder.<TlsSocketStrategy>create().register("https", tls).build());
        var manager = new BasicHttpClientConnectionManager(operator, CONNECTION_FACTORY);
        long timeoutMillis = Math.max(1, deadline.cappedBy(timeout).toMillis());
        Timeout limit = Timeout.ofMilliseconds(timeoutMillis);
        manager.setConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(Math.min(CONNECT_TIMEOUT.toMillis(), timeoutMillis)))
                .setSocketTimeout(limit).build());
        manager.setSocketConfig(SocketConfig.custom().setSoTimeout(limit).build());
        manager.setTlsConfig(TlsConfig.custom().setHandshakeTimeout(limit).build());

        // A fresh direct client for each hop cannot reuse another hop's socket or resolve a new target.
        var client = HttpClients.custom()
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
                .build();
        CloseableHttpResponse response = null;
        try {
            response = (CloseableHttpResponse) client.executeOpen(target, request, null);
            return reader.read(response);
        } finally {
            // Do not let response closure drain an entity from the network.
            deadline.closeSocket();
            if (response != null) {
                response.close(CloseMode.IMMEDIATE);
            }
            client.close(CloseMode.IMMEDIATE);
        }
    }

    @FunctionalInterface
    private interface ResponseReader<T> {
        T read(CloseableHttpResponse response) throws IOException;
    }
}
