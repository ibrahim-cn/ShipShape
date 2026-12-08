package com.shipshape.backend.service;

import com.shipshape.backend.dto.WebsiteCheckResponse;
import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.service.WebsiteHttpTransport.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;

import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebsiteCheckServiceMoreTest {

    @Mock
    private WebsiteHttpTransport transport;

    @Mock
    private WebsiteCheckService.DnsResolver dnsResolver;

    private WebsiteCheckService instance;

    private WebsiteCheckService service() {
        instance = new WebsiteCheckService(transport, dnsResolver);
        return instance;
    }

    @AfterEach
    void stopWorkers() {
        if (instance != null) instance.close();
    }

    @Test
    void dnsResolutionFailure() throws Exception {
        WebsiteCheckService svc = service();
        when(dnsResolver.resolve("bad.example.com")).thenThrow(new UnknownHostException("private resolver details"));
        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> svc.check("https://bad.example.com")).getMessage());
        verifyNoInteractions(transport);
    }

    @Test
    void connectionTimeout() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        when(transport.get(any(), any(), any(), any())).thenThrow(new SocketTimeoutException("private timeout details"));
        assertEquals("Request timed out", assertThrows(BadRequestException.class,
                () -> svc.check("https://example.com")).getMessage());
    }

    @Test
    void redirectToForbiddenDestination() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        when(dnsResolver.resolve("127.0.0.1")).thenReturn(new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        when(transport.get(any(), any(), any(), any())).thenReturn(response(302, headers("Location", "http://127.0.0.1/")));
        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> svc.check("https://example.com")).getMessage());
        verify(transport).get(eq(URI.create("https://example.com")), eq(publicAddress()), any(), any());
        verifyNoMoreInteractions(transport);
    }

    @Test
    void httpErrorResponseReachable() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        when(transport.get(any(), any(), any(), any())).thenReturn(response(404, emptyHeaders()));
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertNotNull(resp);
        assertEquals(404, resp.getHttpStatusCode());
        assertTrue(resp.isReachable());
        assertTrue(resp.getFindings().stream().anyMatch(f -> "HTTP Status".equals(f.getName()) && "FAIL".equals(f.getStatus())));
        assertEquals("FAIL", resp.getOverallStatus());
    }

    @Test
    void headersMissingAndPresentClassification() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        when(transport.get(any(), any(), any(), any())).thenReturn(response(200, emptyHeaders()));
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertNotNull(resp.getSecurityHeaders());
        assertEquals(3, resp.getSecurityHeaders().size());
        for (String name : List.of("Strict-Transport-Security", "Content-Security-Policy", "X-Content-Type-Options")) {
            assertTrue(resp.getFindings().stream().anyMatch(f -> name.equals(f.getName()) && "WARNING".equals(f.getStatus())), name);
        }
        assertEquals("WARNING", resp.getOverallStatus());
    }

    @Test
    void queryOnlyRedirectPreservesTheCurrentPath() throws Exception {
        var svc = service();
        publicDns();
        var initial = URI.create("https://example.com/item/my%20view?format=old");
        var next = URI.create("https://example.com/item/my%20view?format=new");
        when(transport.get(any(), any(), any(), any())).thenReturn(response(404, emptyHeaders()));
        when(transport.get(eq(initial), any(), any(), any())).thenReturn(response(302, headers("Location", "?format=new")));
        when(transport.get(eq(next), any(), any(), any())).thenReturn(response(200, emptyHeaders()));
        assertEquals(200, svc.check(initial.toString()).getHttpStatusCode());
        verify(transport).get(eq(next), eq(publicAddress()), any(), any());
    }

    @Test
    void redirectLoopStopsBeforeReusingTheSameTarget() throws Exception {
        var svc = service();
        publicDns();
        when(transport.get(any(), any(), any(), any())).thenReturn(response(302, headers("Location", "/same")));
        assertEquals("Redirect loop detected", assertThrows(BadRequestException.class,
                () -> svc.check("https://example.com/same")).getMessage());
        verify(transport, times(1)).get(any(), any(), any(), any());
    }

    @Test
    void sixthRedirectExceedsTheHopLimit() throws Exception {
        var svc = service();
        publicDns();
        for (int i = 0; i <= 5; i++) {
            var uri = URI.create("https://example.com/step-" + i);
            when(transport.get(eq(uri), any(), any(), any())).thenReturn(response(302, headers("Location", "/step-" + (i + 1))));
        }
        assertEquals("Too many redirects", assertThrows(BadRequestException.class,
                () -> svc.check("https://example.com/step-0")).getMessage());
        verify(transport, times(6)).get(any(), any(), any(), any());
    }

    @Test
    void missingDnsAnswersStopBeforeTransport() throws Exception {
        var svc = service();
        when(dnsResolver.resolve("example.com")).thenReturn(null, new InetAddress[0]);
        for (int i = 0; i < 2; i++) {
            assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                    () -> svc.check("https://example.com")).getMessage());
        }
        verifyNoInteractions(transport);
    }

    private HttpHeaders headers(String name, String value) {
        return HttpHeaders.of(Map.of(name, List.of(value)), (key, headerValue) -> true);
    }

    private HttpHeaders emptyHeaders() {
        return HttpHeaders.of(Map.of(), (name, value) -> true);
    }

    private Response response(int statusCode, HttpHeaders headers) {
        return new Response(statusCode, headers);
    }

    private InetAddress publicAddress() throws UnknownHostException {
        return InetAddress.getByName("93.184.215.14");
    }

    private void publicDns() throws Exception {
        when(dnsResolver.resolve("example.com")).thenReturn(new InetAddress[]{publicAddress()});
    }

    @Test
    void httpErrorResponseIsReachableAndReportsHttpStatusFailure() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response error = response(404, headers("Content-Security-Policy", "default-src 'self'"));
        when(transport.get(any(), any(), any(), any())).thenReturn(error);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertTrue(resp.isReachable());
        assertEquals(404, resp.getHttpStatusCode());
        assertTrue(resp.getFindings().stream().anyMatch(f -> "HTTP Status".equals(f.getName()) && "FAIL".equals(f.getStatus())));
    }

    @Test
    void httpToHttpsRedirectReportsSecureFinalConnection() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response redirect = response(302, headers("Location", "https://example.com/final"));
        Response ok = response(200, headers("Strict-Transport-Security", "max-age=31536000"));
        when(transport.get(any(), any(), any(), any())).thenReturn(redirect, ok);
        WebsiteCheckResponse resp = svc.check("http://example.com");
        assertTrue(resp.isHttpsEnabled());
        assertEquals("http", resp.getSubmittedUrlScheme());
        assertEquals("https", resp.getFinalUrlScheme());
    }

    @Test
    void httpsToHttpRedirectReportsInsecureFinalConnection() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response redirect = response(302, headers("Location", "http://example.com/final"));
        Response ok = response(200, headers("Content-Security-Policy", "default-src 'self'"));
        when(transport.get(any(), any(), any(), any())).thenReturn(redirect, ok);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertFalse(resp.isHttpsEnabled());
        assertEquals("https", resp.getSubmittedUrlScheme());
        assertEquals("http", resp.getFinalUrlScheme());
    }

    @Test
    void hstsMaxAgeZeroIsReportedAsMisconfigured() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response ok = response(200, headers("Strict-Transport-Security", "max-age=0"));
        when(transport.get(any(), any(), any(), any())).thenReturn(ok);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertTrue(resp.getFindings().stream().anyMatch(f -> "Strict-Transport-Security".equals(f.getName()) && "WARNING".equals(f.getStatus())));
    }

    @Test
    void invalidXContentTypeOptionsIsReportedAsMisconfigured() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response ok = response(200, headers("X-Content-Type-Options", "invalid"));
        when(transport.get(any(), any(), any(), any())).thenReturn(ok);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertTrue(resp.getFindings().stream().anyMatch(f -> "X-Content-Type-Options".equals(f.getName()) && "WARNING".equals(f.getStatus())));
    }

    @Test
    void emptyCspIsReportedAsMisconfigured() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response ok = response(200, headers("Content-Security-Policy", "   "));
        when(transport.get(any(), any(), any(), any())).thenReturn(ok);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertTrue(resp.getFindings().stream().anyMatch(f -> "Content-Security-Policy".equals(f.getName()) && "WARNING".equals(f.getStatus())));
    }

    @Test
    void responseTimeMsMeasuresWholeRedirectChain() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        AtomicInteger calls = new AtomicInteger();
        when(transport.get(any(), any(), any(), any())).thenAnswer(invocation -> {
            Thread.sleep(60);
            if (calls.getAndIncrement() == 0) {
                return response(302, headers("Location", "https://example.com/final"));
            }
            return response(200, headers("Content-Security-Policy", "default-src 'self'"));
        });
        WebsiteCheckResponse resp = svc.check("http://example.com");
        assertNotNull(resp.getResponseTimeMs());
        assertTrue(resp.getResponseTimeMs() >= 100, "responseTimeMs=" + resp.getResponseTimeMs());
    }

    @Test
    void responseTimeFindingUsesMeasuredDuration() throws Exception {
        WebsiteCheckService svc = service();
        publicDns();
        Response ok = response(200, headers("Strict-Transport-Security", "max-age=31536000"));
        when(transport.get(any(), any(), any(), any())).thenReturn(ok);
        WebsiteCheckResponse resp = svc.check("https://example.com");
        assertTrue(resp.getFindings().stream().anyMatch(f -> "Response Time".equals(f.getName()) && "PASS".equals(f.getStatus())));
    }

    @Test
    void totalDeadlineIsEnforcedAcrossRedirects() throws Exception {
        WebsiteCheckService svc = instance = new WebsiteCheckService(transport, dnsResolver, Duration.ofSeconds(8), Duration.ofMillis(30));
        publicDns();
        when(transport.get(any(), any(), any(), any())).thenAnswer(invocation -> {
            Thread.sleep(60);
            return response(302, headers("Location", "https://example.com/next"));
        });
        BadRequestException ex = assertThrows(BadRequestException.class, () -> svc.check("https://example.com"));
        assertTrue(ex.getMessage().contains("deadline"), ex.getMessage());
    }

    @Test
    void connectsUsingTheValidatedAddressWithoutResolvingAgainWithinTheHop() throws Exception {
        InetAddress approved = publicAddress();
        when(dnsResolver.resolve("example.com")).thenReturn(
                new InetAddress[]{approved, InetAddress.getByName("2606:4700:4700::1111")},
                new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        URI uri = URI.create("https://example.com");
        when(transport.get(eq(uri), eq(approved), any(), any())).thenReturn(response(200, emptyHeaders()));

        assertEquals(200, service().check(uri.toString()).getHttpStatusCode());
        verify(dnsResolver, times(1)).resolve("example.com");
        verify(transport).get(eq(uri), eq(approved), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsMixedAnswersRegardlessOfAddressOrder(boolean publicFirst) throws Exception {
        InetAddress approved = publicAddress();
        InetAddress blocked = InetAddress.getByName("fd00::1");
        when(dnsResolver.resolve("example.com")).thenReturn(publicFirst
                ? new InetAddress[]{approved, blocked} : new InetAddress[]{blocked, approved});

        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> service().check("https://example.com")).getMessage());
        verifyNoInteractions(transport);
    }

    @Test
    void rejectsChangedDnsAnswerOnSameHostnameRedirect() throws Exception {
        InetAddress approved = publicAddress();
        when(dnsResolver.resolve("example.com")).thenReturn(new InetAddress[]{approved},
                new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        URI uri = URI.create("https://example.com");
        when(transport.get(eq(uri), eq(approved), any(), any())).thenReturn(response(302, headers("Location", "/next")));

        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> service().check(uri.toString())).getMessage());
        verify(dnsResolver, times(2)).resolve("example.com");
        verify(transport).get(eq(uri), eq(approved), any(), any());
        verifyNoMoreInteractions(transport);
    }

    @Test
    void rejectsRedirectToHostnameWithPrivateDnsAnswer() throws Exception {
        publicDns();
        when(dnsResolver.resolve("target.invalid")).thenReturn(new InetAddress[]{InetAddress.getByName("10.0.0.1")});
        when(transport.get(any(), any(), any(), any()))
                .thenReturn(response(302, headers("Location", "https://target.invalid/next")));

        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> service().check("https://example.com")).getMessage());
        verify(transport).get(eq(URI.create("https://example.com")), eq(publicAddress()), any(), any());
        verifyNoMoreInteractions(transport);
    }

    @Test
    void pinsAllowedRedirectToItsOwnValidatedIpv6Address() throws Exception {
        publicDns();
        InetAddress ipv6 = InetAddress.getByName("2606:4700:4700::1111");
        when(dnsResolver.resolve("target.invalid")).thenReturn(new InetAddress[]{ipv6});
        URI next = URI.create("https://target.invalid/result");
        when(transport.get(eq(URI.create("https://example.com")), eq(publicAddress()), any(), any()))
                .thenReturn(response(302, headers("Location", next.toString())));
        when(transport.get(eq(next), eq(ipv6), any(), any())).thenReturn(response(200, emptyHeaders()));

        assertEquals(200, service().check("https://example.com").getHttpStatusCode());
        verify(dnsResolver).resolve("target.invalid");
        verify(transport).get(eq(next), eq(ipv6), any(), any());
    }

    @Test
    void rejectsMetadataHostnameBeforeDnsOrTransport() {
        assertEquals("Host not allowed", assertThrows(BadRequestException.class,
                () -> service().check("http://metadata.google.internal./")).getMessage());
        verifyNoInteractions(dnsResolver, transport);
    }
}
