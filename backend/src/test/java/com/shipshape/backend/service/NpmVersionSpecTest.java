package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;

import static com.shipshape.backend.service.NpmVersionSpec.Match.MATCH;
import static com.shipshape.backend.service.NpmVersionSpec.Match.MISMATCH;
import static com.shipshape.backend.service.NpmVersionSpec.Match.UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpmVersionSpecTest {

    @Test
    void comparesExactCaretTildeComparatorWildcardAndHyphenRanges() {
        assertEquals(MATCH, NpmVersionSpec.compare("1.2.3", "1.2.3"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("1.2.3", "1.2.4"));
        assertEquals(MATCH, NpmVersionSpec.compare("=1.2.3", "1.2.3"));
        assertEquals(MATCH, NpmVersionSpec.compare("^1.2.3", "1.9.0"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("^1.2.3", "2.0.0"));
        assertEquals(MATCH, NpmVersionSpec.compare("~1.2.3", "1.2.9"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("~1.2.3", "1.3.0"));
        assertEquals(MATCH, NpmVersionSpec.compare(">=1.2.0 <2.0.0", "1.5.0"));
        assertEquals(MISMATCH, NpmVersionSpec.compare(">=1.2.0 <2.0.0", "2.0.0"));
        assertEquals(MATCH, NpmVersionSpec.compare("1.2.x", "1.2.8"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("1.2.x", "1.3.0"));
        assertEquals(MATCH, NpmVersionSpec.compare("1.2 - 1.4", "1.3.5"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("1.2 - 1.4", "1.5.0"));
        assertEquals(MATCH, NpmVersionSpec.compare("^1.0.0 || ^2.0.0", "2.5.0"));
    }

    @Test
    void comparesPartialVersionsTagsAliasesAndMalformedInputsConservatively() {
        assertEquals(MATCH, NpmVersionSpec.compare("*", "9.9.9"));
        assertEquals(MATCH, NpmVersionSpec.compare("1.4", "1.4.9"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("latest", "1.0.0"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("npm:other@^1.0.0", "1.0.0"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("file:../local", "1.0.0"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("^1.0.0", "not-a-version"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("^1.0.0", "1.0"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare(null, "1.0.0"));
        assertEquals(UNKNOWN, NpmVersionSpec.compare("^1.0.0 || || ^2.0.0", "1.2.0"));
    }

    @Test
    void appliesPrereleaseMatchingRules() {
        assertEquals(MATCH, NpmVersionSpec.compare("^1.2.3-beta.1", "1.2.3-beta.2"));
        assertEquals(MATCH, NpmVersionSpec.compare(">1.2.3-alpha.1", "1.2.3-beta.1"));
        assertEquals(MISMATCH, NpmVersionSpec.compare("^1.2.3-beta.1", "1.2.4-beta.1"));
        assertEquals(MATCH, NpmVersionSpec.compare("1.2.3-beta.1", "1.2.3-beta.1"));
    }

    @Test
    void classifiesReproduciblePinsAndKnownFloatingSpecifications() {
        assertTrue(NpmVersionSpec.reproduciblePin("1.2.3"));
        assertTrue(NpmVersionSpec.reproduciblePin("v1.2.3"));
        assertFalse(NpmVersionSpec.reproduciblePin("1.2"));
        assertFalse(NpmVersionSpec.reproduciblePin("^1.2.3"));

        assertFalse(NpmVersionSpec.knownFloating("1.2.3"));
        assertFalse(NpmVersionSpec.knownFloating("=1.2.3"));
        assertTrue(NpmVersionSpec.knownFloating("^1.2.3"));
        assertTrue(NpmVersionSpec.knownFloating("latest"));
        assertTrue(NpmVersionSpec.knownFloating("next"));
        assertFalse(NpmVersionSpec.knownFloating("file:../local"));
        assertFalse(NpmVersionSpec.knownFloating("x".repeat(257)));
    }
}
