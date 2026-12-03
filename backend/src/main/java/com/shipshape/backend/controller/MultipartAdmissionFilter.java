package com.shipshape.backend.controller;

import com.shipshape.backend.service.ProjectUploadLease;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.Semaphore;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MultipartAdmissionFilter extends OncePerRequestFilter {
    private final Semaphore uploads;

    public MultipartAdmissionFilter(@Value("${shipshape.limits.multipart-concurrency:2}") int concurrency) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("Multipart concurrency must be positive");
        }
        uploads = new Semaphore(concurrency);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // MVC's multipart resolver runs before route matching, including on unknown routes.
        return !StringUtils.startsWithIgnoreCase(request.getContentType(), "multipart/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!uploads.tryAcquire()) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Project upload capacity exceeded\"}");
            return;
        }
        try (var lease = new ProjectUploadLease(uploads::release)) {
            request.setAttribute(ProjectUploadLease.ATTRIBUTE, lease);
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(ProjectUploadLease.ATTRIBUTE);
        }
    }
}
