package com.shipshape.backend.service;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedWebsiteHttpTransportTest {
    private static final String HOSTNAME = "pinned-website.invalid";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @TempDir
    static Path temp;

    private static HttpsServer server;
    private static InetAddress fixtureAddress;
    private static PinnedWebsiteHttpTransport locallyTrustedTransport;
    private static final AtomicReference<String> observedSni = new AtomicReference<>();
    private static final AtomicReference<String> observedHost = new AtomicReference<>();

    @BeforeAll
    static void startHttpsFixture() throws Exception {
        fixtureAddress = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        Path storePath = temp.resolve("fixture.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        if (!Files.exists(keytool)) {
            keytool = keytool.resolveSibling("keytool.exe");
        }
        String password = "fixture-only";
        var keygen = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
                "-keysize", "2048", "-dname", "CN=" + HOSTNAME, "-ext", "SAN=dns:" + HOSTNAME,
                "-validity", "1", "-storetype", "PKCS12", "-keystore", storePath.toString(),
                "-storepass", password, "-keypass", password, "-noprompt")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        boolean finished = keygen.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            keygen.destroyForcibly();
        }
        assertTrue(finished && keygen.exitValue() == 0, "Could not create the temporary HTTPS fixture key");

        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(storePath)) {
            keys.load(input, password.toCharArray());
        }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, password.toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);

        KeyStore fixtureTrust = KeyStore.getInstance("PKCS12");
        fixtureTrust.load(null, null);
        fixtureTrust.setCertificateEntry("fixture", keys.getCertificate("fixture"));
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(fixtureTrust);
        SSLContext clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, trustManagers.getTrustManagers(), null);
        locallyTrustedTransport = new PinnedWebsiteHttpTransport(clientContext);

        // Only the transport is exercised against loopback; the production URL policy rejects it.
        server = HttpsServer.create(new InetSocketAddress(fixtureAddress, 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/", exchange -> {
            try (exchange) {
                var session = (ExtendedSSLSession) ((HttpsExchange) exchange).getSSLSession();
                String sni = session.getRequestedServerNames().stream()
                        .filter(SNIHostName.class::isInstance).map(SNIHostName.class::cast)
                        .map(SNIHostName::getAsciiName).findFirst().orElse("");
                if ("/identity".equals(exchange.getRequestURI().getPath())) {
                    observedSni.set(sni);
                    observedHost.set(exchange.getRequestHeaders().getFirst("Host"));
                }
                if ("/redirect".equals(exchange.getRequestURI().getPath())) {
                    exchange.getResponseHeaders().set("Location", "/next");
                    exchange.sendResponseHeaders(302, -1);
                } else {
                    exchange.sendResponseHeaders(200, -1);
                }
            }
        });
        server.start();
    }

    @AfterAll
    static void stopHttpsFixture() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void connectsToThePinnedAddressButRetainsSniAndHttpHostname() throws Exception {
        var response = locallyTrustedTransport.get(uri(HOSTNAME, "/identity"), fixtureAddress, TIMEOUT,
                new WebsiteCheckDeadline(TIMEOUT));
        assertEquals(200, response.statusCode());
        assertEquals(HOSTNAME, observedSni.get());
        assertEquals(HOSTNAME + ":" + server.getAddress().getPort(), observedHost.get());
    }

    @Test
    void rejectsTrustedCertificateForTheWrongHostname() {
        assertThrows(SSLException.class,
                () -> locallyTrustedTransport.get(uri("wrong.invalid", "/"), fixtureAddress, TIMEOUT,
                        new WebsiteCheckDeadline(TIMEOUT)));
    }

    @Test
    void rejectsUntrustedCertificateEvenWhenHostnameMatches() {
        assertThrows(SSLException.class,
                () -> new PinnedWebsiteHttpTransport().get(uri(HOSTNAME, "/"), fixtureAddress, TIMEOUT,
                        new WebsiteCheckDeadline(TIMEOUT)));
    }

    @Test
    void transportReturnsRedirectWithoutFollowingIt() throws Exception {
        var response = locallyTrustedTransport.get(uri(HOSTNAME, "/redirect"), fixtureAddress, TIMEOUT,
                new WebsiteCheckDeadline(TIMEOUT));
        assertEquals(302, response.statusCode());
        assertEquals("/next", response.headers().firstValue("Location").orElseThrow());
    }

    private static URI uri(String host, String path) {
        return URI.create("https://" + host + ":" + server.getAddress().getPort() + path);
    }
}
