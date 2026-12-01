package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.shipshape.backend.service.SpringConfigParser.key;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringConfigParserTest {
    private final SpringConfigParser parser = new SpringConfigParser();

    @Test
    void discoversOnlyConventionalApplicationConfigAndKeepsProfileNames() {
        assertTrue(SpringConfigParser.supports("application.properties"));
        assertTrue(SpringConfigParser.supports("app/src/main/resources/application-prod.yml"));
        assertTrue(SpringConfigParser.supports("services/api/application-production.yaml"));
        assertEquals("prod", SpringConfigParser.filenameProfile("app/application-prod.yml"));
        assertEquals("production", SpringConfigParser.filenameProfile("app/application-production.properties"));
        assertNull(SpringConfigParser.filenameProfile("app/application.yaml"));
        assertFalse(SpringConfigParser.supports("application.properties.example"));
        assertFalse(SpringConfigParser.supports("application-.yaml"));
        assertFalse(SpringConfigParser.supports("api/src/test/resources/application-prod.yml"));
    }

    @Test
    void parsesPropertiesContinuationsEscapesAndPhysicalProvenance() {
        String content = "\uFEFF# comment\r\nspring.jpa.hibernate.ddl\\u002Dauto : vali\\\r\n  date\r\n"
                + "debug false\r\nkey\\:part = literal\\ value\r\n";
        var result = parser.parse("shop/application-prod.properties", content);
        assertTrue(result.usable());
        var items = result.documents().get(0).items();
        var schema = items.get(key("spring.jpa.hibernate.ddl-auto"));
        assertEquals("validate", schema.text());
        assertEquals("shop/application-prod.properties", schema.path());
        assertEquals(2, schema.line());
        assertEquals("false", items.get("debug").text());
        assertEquals("literal value", items.get("key:part").text());
    }

    @Test
    void recognizesPropertiesDocumentsButNotCommentedOutSeparators() {
        String content = "debug=true\n# still a comment\n#---\ntrace=true\n\n!---\n"
                + "spring.config.activate.on-profile=prod\ndebug=false\n";
        var result = parser.parse("application.properties", content);
        assertTrue(result.usable());
        assertEquals(2, result.documents().size());
        assertEquals("true", result.documents().get(0).items().get("trace").text());
        assertEquals("false", result.documents().get(1).items().get("debug").text());
        assertEquals(8, result.documents().get(1).items().get("debug").line());
    }

    @Test
    void flattensYamlScalarsAndListsWhileSeparatingDocuments() {
        var result = parser.parse("config/application-production.yaml", """
                management:
                  endpoints.web.exposure.include:
                    - health
                    - info
                ---
                server.servlet.session.cookie:
                  httpOnly: false
                """);
        assertTrue(result.usable());
        assertEquals(2, result.documents().size());
        var endpoints = result.documents().get(0).items().get(key("management.endpoints.web.exposure.include"));
        assertFalse(endpoints.scalar());
        assertEquals(List.of("health", "info"), endpoints.values());
        var cookie = result.documents().get(1).items().get(key("server.servlet.session.cookie.http-only"));
        assertEquals("false", cookie.text());
        assertEquals(7, cookie.line());
    }

    @Test
    void removesUnresolvedValuesAndDoesNotChooseBetweenDuplicateNormalizedKeys() {
        var result = parser.parse("application-prod.properties", """
                server.servlet.session.cookie.secure=${COOKIE_TLS:SyntheticFallback}
                spring.jpa.hibernate.ddl-auto=validate
                spring.jpa.hibernate.ddlAuto=create
                """);
        var items = result.documents().get(0).items();
        assertFalse(items.get(key("server.servlet.session.cookie.secure")).known());
        assertTrue(items.get(key("server.servlet.session.cookie.secure")).values().isEmpty());
        assertFalse(items.get(key("spring.jpa.hibernate.ddl-auto")).known());
    }

    @Test
    void rejectsDuplicateYamlKeysAliasesCustomTagsAndMalformedInputWithoutPartialData() {
        for (String content : List.of("debug: true\ndebug: false\n", "debug: &value false\ntrace: *value\n",
                "debug: !test-marker false\n", "debug: [unterminated\n", "[debug, false]\n")) {
            var result = parser.parse("application-prod.yml", content);
            assertFalse(result.usable());
            assertTrue(result.documents().isEmpty());
        }
        var badEscape = parser.parse("application-prod.properties", "trace=false\ndebug=\\u00ZZ\n");
        assertEquals(SpringConfigParser.Problem.SYNTAX, badEscape.problem());
        assertEquals(2, badEscape.line());
        assertTrue(badEscape.documents().isEmpty());
    }

    @Test
    void enforcesTextDocumentAndSettingLimits() {
        assertLimit("application-prod.properties", "x".repeat(SpringConfigParser.MAX_CHARS + 1));
        assertLimit("application-prod.properties", "\n".repeat(SpringConfigParser.MAX_LINES + 1));
        assertLimit("application-prod.yaml", "debug: " + "x".repeat(SpringConfigParser.MAX_LINE_LENGTH));
        assertLimit("application-prod.yaml", "---\ndebug: false\n".repeat(SpringConfigParser.MAX_DOCUMENTS + 1));
        assertLimit("application-prod.properties", "debug=false\n".repeat(SpringConfigParser.MAX_SETTINGS + 1));
    }

    private void assertLimit(String file, String text) {
        var result = parser.parse(file, text);
        assertEquals(SpringConfigParser.Problem.LIMIT, result.problem());
        assertTrue(result.documents().isEmpty());
    }
}
