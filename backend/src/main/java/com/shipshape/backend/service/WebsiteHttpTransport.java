package com.shipshape.backend.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.Duration;

interface WebsiteHttpTransport {
    Response get(URI uri, InetAddress validatedAddress, Duration timeout, WebsiteCheckDeadline deadline) throws IOException;

    record Response(int statusCode, HttpHeaders headers) {
    }
}
