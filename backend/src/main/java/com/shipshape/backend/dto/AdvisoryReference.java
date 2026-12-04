package com.shipshape.backend.dto;

/** Sanitized public advisory identifiers and the precise direct declaration that was queried. */
public record AdvisoryReference(String id, String ecosystem, String packageName, String version, String scope, String sourceUrl) { }
