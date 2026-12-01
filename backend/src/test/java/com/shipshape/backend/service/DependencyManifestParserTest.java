package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;

import static com.shipshape.backend.service.DependencyManifestParser.Format.LOCK;
import static com.shipshape.backend.service.DependencyManifestParser.Format.MAVEN;
import static com.shipshape.backend.service.DependencyManifestParser.Format.NPM;
import static com.shipshape.backend.service.DependencyManifestParser.Problem.DUPLICATE_DEPENDENCY;
import static com.shipshape.backend.service.DependencyManifestParser.Problem.INVALID;
import static com.shipshape.backend.service.DependencyManifestParser.Problem.LIMIT;
import static com.shipshape.backend.service.DependencyManifestParser.Problem.UNSUPPORTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyManifestParserTest {
    private final DependencyManifestParser parser = new DependencyManifestParser();

    @Test
    void discoversOnlySupportedManifestBasenames() {
        assertEquals(MAVEN, DependencyManifestParser.format("pom.xml"));
        assertEquals(NPM, DependencyManifestParser.format("web/package.json"));
        assertEquals(LOCK, DependencyManifestParser.format("web/package-lock.json"));
        assertNull(DependencyManifestParser.format("web/Package.json"));
        assertNull(DependencyManifestParser.format("web/pom.xml.bak"));
        assertNull(DependencyManifestParser.format(null));
    }

    @Test
    void parsesMavenPropertiesManagementAndDirectDependencies() {
        String pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>demo</artifactId>
                  <version>1.2.3</version>
                  <properties>
                    <lib.version>2.0.0</lib.version>
                  </properties>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>com.example</groupId>
                        <artifactId>managed-lib</artifactId>
                        <version>3.0.0</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                  <dependencies>
                    <dependency>
                      <groupId>com.example</groupId>
                      <artifactId>direct-lib</artifactId>
                      <version>${lib.version}</version>
                      <scope>runtime</scope>
                      <optional>true</optional>
                    </dependency>
                  </dependencies>
                  <profiles>
                    <profile><id>documentation</id></profile>
                  </profiles>
                </project>
                """;
        var result = parser.parse(MAVEN, pom);
        assertTrue(result.usable());
        var maven = (DependencyManifestParser.Maven) result.data();
        assertEquals(1, maven.direct().size());
        assertEquals(1, maven.managed().size());
        assertEquals("${lib.version}", maven.direct().get(0).version());
        assertEquals("runtime", maven.direct().get(0).scope());
        assertEquals("true", maven.direct().get(0).optional());
        assertFalse(maven.parent());
        assertFalse(maven.conditional());
        assertEquals("1.2.3", maven.properties().get("project.version"));
        assertEquals("demo", maven.properties().get("pom.artifactId"));
    }

    @Test
    void marksParentBomAndProfileDependentInputsForConservativeHandling() {
        var parent = parser.parse(MAVEN, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent><groupId>com.example</groupId><artifactId>parent</artifactId><version>1.0.0</version></parent>
                  <artifactId>child</artifactId>
                </project>
                """);
        assertTrue(parent.usable());
        assertTrue(((DependencyManifestParser.Maven) parent.data()).parent());

        var bom = parser.parse(MAVEN, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencyManagement><dependencies><dependency>
                    <groupId>com.example</groupId><artifactId>bom</artifactId><version>1.0.0</version>
                    <type>pom</type><scope>import</scope>
                  </dependency></dependencies></dependencyManagement>
                </project>
                """);
        assertTrue(bom.usable());
        assertEquals("pom", ((DependencyManifestParser.Maven) bom.data()).managed().get(0).type());

        var conditional = parser.parse(MAVEN, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <profiles><profile><id>prod</id><properties><a>1</a></properties></profile></profiles>
                </project>
                """);
        assertTrue(conditional.usable());
        assertTrue(((DependencyManifestParser.Maven) conditional.data()).conditional());
    }

    @Test
    void rejectsMalformedMavenStructureAndUnsupportedModels() {
        assertEquals(INVALID, parser.parse(MAVEN, "").problem());
        assertEquals(INVALID, parser.parse(MAVEN, "<project>").problem());
        assertEquals(INVALID, parser.parse(MAVEN, "<not-project/>").problem());
        assertEquals(UNSUPPORTED, parser.parse(MAVEN,
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>5.0.0</modelVersion></project>")
                .problem());
        assertEquals(INVALID, parser.parse(MAVEN,
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                        + "<dependencies><dependency><artifactId>missing-group</artifactId></dependency></dependencies></project>")
                .problem());
        assertEquals(UNSUPPORTED, parser.parse(MAVEN,
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                        + "<dependencies><other/></dependencies></project>").problem());
        assertEquals(INVALID, parser.parse(MAVEN,
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                        + "<version>1</version><version>2</version></project>").problem());
    }

    @Test
    void blocksDoctypesExternalEntitiesAndDeepOrLargeXml() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE project [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <version>&secret;</version>
                </project>
                """;
        var blocked = parser.parse(MAVEN, xxe);
        assertFalse(blocked.usable());
        assertEquals(INVALID, blocked.problem());
        assertNull(blocked.data());

        String deep = "<project>" + "<nested>".repeat(40) + "</nested>".repeat(40) + "</project>";
        assertEquals(LIMIT, parser.parse(MAVEN, deep).problem());

        String many = "<project>" + "<x/>".repeat(DependencyManifestParser.MAX_XML_ELEMENTS) + "</project>";
        assertEquals(LIMIT, parser.parse(MAVEN, many).problem());

        String largeText = "<project><properties><value>" + "x".repeat(DependencyManifestParser.MAX_VALUE + 1)
                + "</value></properties></project>";
        assertEquals(LIMIT, parser.parse(MAVEN, largeText).problem());

        String tooLarge = "x".repeat(DependencyManifestParser.MAX_CHARS + 1);
        assertEquals(LIMIT, parser.parse(MAVEN, tooLarge).problem());
    }

    @Test
    void parsesNpmGroupsAndDetectsDuplicateGroupKeys() {
        var result = parser.parse(NPM, """
                {
                  "name": "demo",
                  "version": "1.0.0",
                  "dependencies": {"alpha": "^1.0.0"},
                  "devDependencies": {"beta": "~2.0.0"},
                  "optionalDependencies": {"gamma": "3.0.0"},
                  "peerDependencies": {"delta": "4.0.0"}
                }
                """);
        assertTrue(result.usable());
        var npm = (DependencyManifestParser.Npm) result.data();
        assertEquals("demo", npm.name());
        assertEquals(4, npm.entries());
        assertEquals("^1.0.0", npm.groups().get("dependencies").get("alpha").spec());
        assertFalse(npm.workspace());
        assertFalse(npm.unsupported());

        var duplicate = parser.parse(NPM, "{\"dependencies\":{\"alpha\":\"1.0.0\",\"alpha\":\"2.0.0\"}}");
        assertEquals(DUPLICATE_DEPENDENCY, duplicate.problem());
        assertEquals(INVALID, parser.parse(NPM, "{\"dependencies\":{\"alpha\":1}}").problem());
        assertEquals(INVALID, parser.parse(NPM, "[]").problem());
        assertEquals(INVALID, parser.parse(NPM, "{\"name\":1}").problem());
    }

    @Test
    void detectsWorkspacesAndUnsupportedNpmResolutionMetadata() {
        var workspace = parser.parse(NPM, "{\"workspaces\":[\"packages/*\"]}");
        assertTrue(workspace.usable());
        assertTrue(((DependencyManifestParser.Npm) workspace.data()).workspace());

        var overrides = parser.parse(NPM,
                "{\"dependencies\":{\"alpha\":\"1.0.0\"},\"overrides\":{\"alpha\":\"2.0.0\"}}");
        assertTrue(overrides.usable());
        assertTrue(((DependencyManifestParser.Npm) overrides.data()).unsupported());
    }

    @Test
    void parsesLockfileVersionsOneTwoAndThree() {
        var versionOne = parser.parse(LOCK, """
                {"name":"demo","version":"1.0.0","lockfileVersion":1,"requires":true,
                 "dependencies":{"alpha":{"version":"1.2.0"},"@scope/pkg":{"version":"3.0.0","dev":true}}}
                """);
        assertTrue(versionOne.usable());
        var lockOne = (DependencyManifestParser.Lock) versionOne.data();
        assertEquals(1, lockOne.format());
        assertNull(lockOne.root());
        assertEquals("1.2.0", lockOne.packages().get("alpha").version());
        assertEquals(2, lockOne.packages().size());

        for (int format : new int[]{2, 3}) {
            var result = parser.parse(LOCK, """
                    {"name":"demo","version":"1.0.0","lockfileVersion":%d,"requires":true,
                     "packages":{
                       "":{"name":"demo","version":"1.0.0","dependencies":{"alpha":"^1.0.0"}},
                       "node_modules/alpha":{"version":"1.2.0"},
                       "node_modules/alpha/node_modules/beta":{"version":"2.0.0"},
                       "node_modules/@scope/pkg":{"name":"@scope/pkg","version":"3.0.0","link":false}
                     },
                     "dependencies":{"alpha":{"version":"1.2.0"}}}
                    """.formatted(format));
            assertTrue(result.usable());
            var lock = (DependencyManifestParser.Lock) result.data();
            assertEquals(format, lock.format());
            assertEquals("^1.0.0", lock.root().groups().get("dependencies").get("alpha").spec());
            assertEquals(2, lock.packages().size());
            assertFalse(lock.packages().containsKey("alpha/node_modules/beta"));
            assertFalse(lock.workspace());
        }
    }

    @Test
    void rejectsUnsupportedOrStructurallyInvalidLockfiles() {
        assertEquals(INVALID, parser.parse(LOCK, "{\"lockfileVersion\":\"3\"}").problem());
        assertEquals(INVALID, parser.parse(LOCK, "{\"lockfileVersion\":0}").problem());
        assertEquals(UNSUPPORTED, parser.parse(LOCK, "{\"lockfileVersion\":4}").problem());
        assertEquals(UNSUPPORTED, parser.parse(LOCK, "{\"lockfileVersion\":3}").problem());
        assertEquals(UNSUPPORTED, parser.parse(LOCK,
                "{\"lockfileVersion\":3,\"packages\":{\"node_modules/a\":{\"version\":\"1.0.0\"}}}").problem());
        assertEquals(INVALID, parser.parse(LOCK, "{\"lockfileVersion\":1,\"dependencies\":[]}").problem());
        assertEquals(INVALID, parser.parse(LOCK,
                "{\"lockfileVersion\":3,\"packages\":{\"\":{},\"node_modules/a\":{\"version\":\"1.0.0\",\"link\":\"true\"}}}")
                .problem());
        assertEquals(INVALID, parser.parse(LOCK,
                "{\"lockfileVersion\":3,\"packages\":{\"\":{},\"node_modules/bad name\":{\"version\":\"1.0.0\"}}}")
                .problem());
    }

    @Test
    void detectsDuplicateLockKeysAndEnforcesLockEntryLimit() {
        var duplicate = parser.parse(LOCK, """
                {"lockfileVersion":1,"dependencies":{"alpha":{"version":"1.0.0"},"alpha":{"version":"2.0.0"}}}
                """);
        assertEquals(DUPLICATE_DEPENDENCY, duplicate.problem());

        StringBuilder packages = new StringBuilder("{\"lockfileVersion\":3,\"packages\":{\"\":{}");
        for (int index = 0; index <= DependencyManifestParser.MAX_LOCK_ENTRIES; index++) {
            packages.append(",\"node_modules/pkg").append(index).append("\":{\"version\":\"1.0.0\"}");
        }
        packages.append("}}");
        assertEquals(LIMIT, parser.parse(LOCK, packages.toString()).problem());
    }

    @Test
    void detectsDuplicateJsonKeysAndRejectsDeepOrOversizedJson() {
        assertEquals(INVALID, parser.parse(NPM, "{\"name\":\"a\",\"name\":\"b\"}").problem());
        assertEquals(LIMIT, parser.parse(NPM, "{\"a\":" + "{\"a\":".repeat(40) + "1" + "}".repeat(41)).problem());
        assertEquals(LIMIT, parser.parse(NPM, "{\"name\":\"" + "x".repeat(DependencyManifestParser.MAX_VALUE + 1) + "\"}")
                .problem());

        StringBuilder declarations = new StringBuilder("{\"dependencies\":{");
        for (int index = 0; index <= DependencyManifestParser.MAX_DECLARATIONS; index++) {
            if (index > 0) {
                declarations.append(',');
            }
            declarations.append("\"pkg").append(index).append("\":\"1.0.0\"");
        }
        declarations.append("}}");
        assertEquals(LIMIT, parser.parse(NPM, declarations.toString()).problem());
    }

    @Test
    void returnsNoPartialDataForRejectedInputs() {
        var result = parser.parse(MAVEN, "<project>");
        assertNull(result.data());
        assertFalse(result.usable());
        assertTrue(result.line() != null && result.line() > 0);
    }
}
