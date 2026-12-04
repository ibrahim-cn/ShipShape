package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.shipshape.backend.service.DependencyManifestParser.*;

@Service
public class DependencyAnalysisService {
    private static final int MAX_PROJECT_ENTRIES = 6_000;
    private static final int MAX_FINDINGS = 240;
    private static final Pattern MAVEN_LITERAL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.+~-]{0,255}");
    private static final Pattern MAVEN_WILDCARD = Pattern.compile("[A-Za-z0-9.*+_-]{1,256}");
    private static final Pattern MAVEN_INTERVAL = Pattern.compile("([\\[(])\\s*([A-Za-z0-9_.+~-]*)\\s*,\\s*([A-Za-z0-9_.+~-]*)\\s*([\\])])");
    private static final List<String> LIMITATIONS = List.of(
            "Static analysis covers supported direct declarations and supplied lock metadata, not an installed dependency graph.",
            "Parent POMs, external BOMs, registries, artifacts, and runtime build settings are not resolved.",
            "Dependency names, version values, registry URLs, and parser details are withheld from findings."
    );

    private final DependencyManifestParser parser = new DependencyManifestParser();

    public List<Finding> analyze(ProjectContext context) {
        List<Manifest> files = new ArrayList<>();
        Map<String, Scope> scopes = new LinkedHashMap<>();
        Set<String> workspaces = new HashSet<>();
        Output output = new Output();
        int used = 0;
        for (var file : context.files()) {
            Format format = format(file.path());
            if (format == null) {
                if (file.type() == ProjectFileType.PACKAGE_MANIFEST) {
                    output.add(support("DEPENDENCIES.NOT_CHECKED", "This package manager is outside the supported manifest formats.", file.path(), null));
                }
                continue;
            }
            Result result = file.textContent() ? parser.parse(format, file.content()) : new Result(null, Problem.UNSUPPORTED, null);
            if (result.usable()) {
                if (used + result.data().entries() > MAX_PROJECT_ENTRIES) {
                    result = new Result(null, Problem.LIMIT, null);
                } else {
                    used += result.data().entries();
                }
            }
            Manifest manifest = new Manifest(file.path(), format, result);
            files.add(manifest);
            String directory = parent(file.path());
            scopes.computeIfAbsent(directory, unused -> new Scope()).add(manifest);
            if (result.data() instanceof Npm npm && npm.workspace() || result.data() instanceof Lock lock && lock.workspace()) {
                workspaces.add(directory);
            }
            // Keep one diagnostic per rejected upload before rule output can exhaust the finding budget.
            if (!result.usable()) {
                String id = switch (result.problem()) {
                    case LIMIT -> "DEPENDENCIES.LIMIT";
                    case INVALID, DUPLICATE_DEPENDENCY -> "DEPENDENCIES.PARSE_ERROR";
                    case UNSUPPORTED -> "DEPENDENCIES.NOT_CHECKED";
                };
                String explanation = switch (result.problem()) {
                    case LIMIT -> "A manifest or project analysis limit was reached; the upload is not partially analyzed.";
                    case INVALID, DUPLICATE_DEPENDENCY -> "The upload is invalid or ambiguous; dependent checks could not be completed.";
                    case UNSUPPORTED -> "The manifest representation is unreadable or is not supported for reliable analysis.";
                };
                output.add(support(id, explanation, file.path(), result.line()));
            }
        }
        if (files.isEmpty()) {
            output.add(finding(Rule.STRUCTURE, FindingStatus.NOT_CHECKED, "No supported Maven or npm manifest was supplied.", null, null));
            return output.finish();
        }
        for (Manifest file : files) {
            Problem problem = file.result.problem();
            if (problem == null) {
                output.add(finding(Rule.STRUCTURE, FindingStatus.PASS,
                        "The uploaded file has readable syntax and the supported dependency structure.", file.path, null));
            } else if (problem == Problem.INVALID || problem == Problem.DUPLICATE_DEPENDENCY) {
                output.add(finding(Rule.STRUCTURE, FindingStatus.FAIL,
                        "The uploaded file has malformed syntax or an invalid dependency structure.", file.path, file.result.line()));
                if (problem == Problem.DUPLICATE_DEPENDENCY) {
                    output.add(finding(Rule.DUPLICATES, FindingStatus.FAIL,
                            "A dependency map repeats a declaration; no value was selected from that map.", file.path, file.result.line()));
                }
            } else {
                output.add(finding(Rule.STRUCTURE, FindingStatus.NOT_CHECKED,
                        "The uploaded dependency structure could not be checked reliably.", file.path, file.result.line()));
            }
        }
        for (var entry : scopes.entrySet()) {
            if (output.limited) {
                break;
            }
            Manifest pom = entry.getValue().files.get(Format.MAVEN);
            if (pom != null) {
                analyzeMaven(pom, output);
            }
            Manifest npm = entry.getValue().files.get(Format.NPM);
            Manifest lock = entry.getValue().files.get(Format.LOCK);
            if (npm != null || lock != null) {
                analyzeNpm(npm, lock, workspaceAt(entry.getKey(), workspaces), output);
            }
        }
        return output.finish();
    }

    private void analyzeNpm(Manifest npmFile, Manifest lockFile, boolean workspace, Output output) {
        String path = npmFile == null ? lockFile.path : npmFile.path;
        Npm npm = npmFile != null && npmFile.result.data() instanceof Npm data ? data : null;
        Lock lock = lockFile != null && lockFile.result.data() instanceof Lock data ? data : null;
        if (npm == null || workspace || npm.unsupported() || (lock != null && lock.root() != null && lock.root().unsupported())) {
            String reason = workspace ? "Workspace dependency resolution is outside the supported directory-local comparison."
                    : npm == null ? "A readable adjacent npm manifest is required for dependency comparison."
                    : "Overrides or bundled declarations prevent reliable comparison in this mode.";
            unchecked(output, path, reason, Rule.LOCK, Rule.CONSISTENCY, Rule.REPRODUCIBILITY, Rule.DUPLICATES);
            return;
        }
        Decision duplicates = new Decision();
        Map<String, Declaration> unique = new LinkedHashMap<>();
        Set<String> conflicts = new HashSet<>();
        for (var group : npm.groups().values()) {
            for (var entry : group.entrySet()) {
                Declaration prior = unique.putIfAbsent(entry.getKey(), entry.getValue());
                if (prior != null) {
                    if (prior.spec().equals(entry.getValue().spec())) {
                        duplicates.warn("The same dependency is declared in more than one dependency group.", entry.getValue().line());
                    } else {
                        conflicts.add(entry.getKey());
                        duplicates.fail("A dependency has conflicting declarations across groups; no override is inferred.", entry.getValue().line());
                    }
                }
            }
        }
        duplicates.emit(output, Rule.DUPLICATES, path, "No duplicate direct declarations were found in the supported npm groups.");
        if (lockFile == null) {
            output.add(finding(Rule.LOCK, unique.isEmpty() ? FindingStatus.NOT_CHECKED : FindingStatus.WARNING,
                    "No adjacent npm lockfile was uploaded for this manifest.", path, null));
            output.add(finding(Rule.CONSISTENCY, FindingStatus.NOT_CHECKED, "An adjacent lockfile is required for consistency comparison.", path, null));
            Declaration floating = unique.values().stream().filter(decl -> NpmVersionSpec.knownFloating(decl.spec())).findFirst().orElse(null);
            output.add(finding(Rule.REPRODUCIBILITY, floating == null ? FindingStatus.NOT_CHECKED : FindingStatus.WARNING,
                    floating == null ? "Direct dependency resolution cannot be verified without a usable lockfile."
                            : "A floating declaration has no supplied lockfile to fix the selected version.",
                    path, floating == null ? null : floating.line()));
            return;
        }
        if (lock == null) {
            unchecked(output, path, "The adjacent lockfile is unreadable, invalid, or unsupported.",
                    Rule.LOCK, Rule.CONSISTENCY, Rule.REPRODUCIBILITY);
            return;
        }
        output.add(finding(Rule.LOCK, FindingStatus.PASS, "A supported adjacent npm lockfile was supplied.", lockFile.path, null));
        Decision consistency = new Decision();
        if (differ(npm.name(), lock.name()) || differ(npm.version(), lock.version()) || lock.root() != null
                && (differ(npm.name(), lock.root().name()) || differ(npm.version(), lock.root().version()))) {
            consistency.fail("The supplied lockfile's root identity differs from the manifest.", null);
        }
        if (!conflicts.isEmpty()) {
            consistency.unknown("Conflicting declarations make some dependency comparisons ambiguous.", null);
        }
        for (String group : GROUPS) {
            var declared = npm.groups().get(group);
            if (lock.root() != null) {
                var lockedDeclarations = lock.root().groups().get(group);
                if (!declared.keySet().equals(lockedDeclarations.keySet())) {
                    consistency.fail("The lockfile root and manifest list different direct dependencies in a group.", null);
                }
                for (var item : declared.entrySet()) {
                    Declaration wanted = lockedDeclarations.get(item.getKey());
                    if (wanted != null && !wanted.spec().equals(item.getValue().spec())) {
                        consistency.fail("A direct specification differs from its lockfile root declaration.", item.getValue().line());
                    }
                }
            } else if (group.equals("peerDependencies") && !declared.isEmpty()) {
                consistency.unknown("Lockfile version 1 does not reliably establish direct peer resolutions.", null);
                continue;
            }
            for (var item : declared.entrySet()) {
                if (!conflicts.contains(item.getKey())) {
                    compareNpm(item.getKey(), item.getValue(), group, lock.packages().get(item.getKey()), consistency);
                }
            }
        }
        if (unique.isEmpty() && lock.root() == null) {
            consistency.unknown("No direct dependency resolutions are available to compare in the supplied version 1 lockfile.", null);
        }
        consistency.emit(output, Rule.CONSISTENCY, path, lock.format() == 1
                ? "Supported direct declarations agree with the locked version 1 entries. Extra hoisted entries were not classified as drift."
                : "The lockfile root declarations and supported direct resolutions agree with the manifest.");
        if (consistency.incomplete != null || unique.isEmpty()) {
            output.add(finding(Rule.REPRODUCIBILITY, FindingStatus.NOT_CHECKED,
                    "Complete direct dependency reproducibility could not be established from the supplied lock metadata.", path, null));
        } else if (consistency.issue != null) {
            output.add(finding(Rule.REPRODUCIBILITY, FindingStatus.WARNING,
                    "The supplied inconsistent lockfile does not reliably pin the manifest's direct dependencies.", path, consistency.issue.line));
        } else {
            output.add(finding(Rule.REPRODUCIBILITY, FindingStatus.PASS,
                    "The supplied consistent lockfile pins the checked direct declarations, including supported ranges.", path, null));
        }
    }

    private void compareNpm(String name, Declaration declared, String group, Locked locked, Decision consistency) {
        if (locked == null && !NpmVersionSpec.knownFloating(declared.spec()) && !NpmVersionSpec.reproduciblePin(declared.spec())) {
            consistency.unknown("A nonstandard direct source cannot be resolved using the supplied lockfile.", declared.line());
        } else if (locked == null) {
            if (group.equals("optionalDependencies") || group.equals("peerDependencies")) {
                consistency.unknown("An optional or peer resolution may depend on install settings or platform.", declared.line());
            } else {
                consistency.fail("A required direct declaration is missing from the supported lockfile entries.", declared.line());
            }
        } else if (locked.link() || differ(name, locked.name())) {
            consistency.unknown("A linked or aliased lock entry cannot be evaluated as a regular versioned dependency.", declared.line());
        } else {
            switch (NpmVersionSpec.compare(declared.spec(), locked.version())) {
                case MATCH -> { }
                case MISMATCH -> consistency.fail("A concrete locked version does not satisfy the direct declaration.", declared.line());
                case UNKNOWN -> consistency.unknown("A version expression, tag, or locked source is outside supported offline comparison.", declared.line());
            }
        }
    }

    private void analyzeMaven(Manifest file, Output output) {
        if (!(file.result.data() instanceof Maven pom) || pom.conditional()) {
            unchecked(output, file.path, "Maven dependency settings are not readable or depend on unmodeled profile selection.",
                    Rule.SNAPSHOT, Rule.FLOATING, Rule.VERSION, Rule.DUPLICATES);
            return;
        }
        Decision duplicates = new Decision();
        PropertyResolver resolver = new PropertyResolver(pom.properties());
        Map<Coordinate, Resolved> declarations = new LinkedHashMap<>();
        Set<Coordinate> conflicts = new HashSet<>();
        boolean bom = false;
        boolean unknownManagement = false;
        for (Artifact declared : pom.managed()) {
            Resolved resolved = resolved(declared, resolver);
            if ("import".equals(resolved.scope)) {
                bom = true;
            }
            unknownManagement |= resolved.key == null || resolved.scope == null;
            if (duplicate(declarations, resolved, duplicates) && resolved.key != null) {
                conflicts.add(resolved.key);
            }
        }
        Decision snapshots = new Decision();
        Decision floating = new Decision();
        Decision versions = new Decision();
        Map<Coordinate, Resolved> direct = new LinkedHashMap<>();
        if (pom.direct().isEmpty()) {
            versions.unknown("No direct Maven dependencies were supplied for version analysis.", null);
            snapshots.unknown("No direct Maven versions were available to check.", null);
            floating.unknown("No direct Maven versions were available to check.", null);
        }
        for (Artifact declared : pom.direct()) {
            Resolved dependency = resolved(declared, resolver);
            duplicate(direct, dependency, duplicates);
            String version = dependency.version;
            if (declared.version() == null) {
                Resolved local = dependency.key == null ? null : declarations.get(dependency.key);
                if (local != null && !"import".equals(local.scope)) {
                    version = conflicts.contains(dependency.key) ? null : local.version;
                } else if (dependency.key == null || unknownManagement) {
                    versions.unknown("The dependency identity or uploaded management is unresolved; no managed version is inferred.", declared.line());
                } else if (pom.parent() || bom) {
                    String source = pom.parent() && bom ? "a parent POM or an imported BOM" : pom.parent() ? "a parent POM" : "an imported BOM";
                    versions.unknown("No local version was found; " + source + " may supply it. External management is not resolved.", declared.line());
                } else {
                    versions.fail("A direct Maven dependency is missing a version and no local or external management hint was found.", declared.line());
                }
            }
            MavenVersion flags = mavenVersion(version);
            if (flags == null) {
                if (declared.version() != null || dependency.key != null && declarations.containsKey(dependency.key)) {
                    versions.unknown("An explicit or locally managed version is unresolved, conflicting, or unsupported.", declared.line());
                }
                snapshots.unknown("An unresolved Maven version prevented a complete SNAPSHOT check.", declared.line());
                floating.unknown("An unresolved Maven version prevented a complete dynamic-version check.", declared.line());
            } else {
                if (flags.snapshot) {
                    snapshots.warn("A direct Maven dependency uses a SNAPSHOT version, including versions supplied by local management.", declared.line());
                }
                if (flags.floating) {
                    floating.warn("A direct Maven dependency uses a floating selector or version range.", declared.line());
                }
            }
        }
        snapshots.emit(output, Rule.SNAPSHOT, file.path, "The evaluated Maven versions contain no SNAPSHOT selector.");
        floating.emit(output, Rule.FLOATING, file.path, "The evaluated Maven versions are fixed selectors.");
        versions.emit(output, Rule.VERSION, file.path, "Direct Maven versions were explicit or resolved from the supplied POM and its local management.");
        duplicates.emit(output, Rule.DUPLICATES, file.path, "No duplicate direct or locally managed Maven declarations were found.");
    }

    /** Returns true when the identity's duplicate entries cannot be treated as one reliable declaration. */
    private boolean duplicate(Map<Coordinate, Resolved> entries, Resolved next, Decision decision) {
        if (next.key == null) {
            decision.unknown("A Maven dependency identity is unresolved; duplicate comparison is incomplete.", next.line);
            return true;
        }
        Resolved previous = entries.putIfAbsent(next.key, next);
        if (previous == null) {
            return false;
        }
        if (differ(previous.version, next.version) || differ(previous.scope, next.scope)
                || differ(previous.optional, next.optional)) {
            decision.fail("A Maven dependency identity has conflicting versions, scopes, or optional settings.", next.line);
            return true;
        }
        decision.warn("A Maven dependency identity is repeated within one declaration set.", next.line);
        boolean uncertain = previous.version == null || next.version == null || previous.scope == null || next.scope == null
                || previous.optional == null || next.optional == null;
        if (uncertain) {
            decision.unknown("The repeated Maven declaration has values that could not be compared.", next.line);
        }
        return uncertain;
    }

    private Resolved resolved(Artifact artifact, PropertyResolver resolver) {
        String group = resolver.resolve(artifact.group());
        String name = resolver.resolve(artifact.artifact());
        String type = resolver.resolve(artifact.type());
        String classifier = resolver.resolve(artifact.classifier());
        Coordinate key = present(group) && present(name) && present(type) && classifier != null
                ? new Coordinate(group, name, type, classifier) : null;
        return new Resolved(key, resolver.resolve(artifact.version()), resolver.resolve(artifact.scope()),
                resolver.resolve(artifact.optional()), artifact.line());
    }

    private static MavenVersion mavenVersion(String version) {
        if (version == null || version.isEmpty() || version.length() > 256) {
            return null;
        }
        if (version.startsWith("[") && version.endsWith("]") && !version.contains(",")) {
            String singleton = version.substring(1, version.length() - 1).strip();
            return MAVEN_LITERAL.matcher(singleton).matches() ? simpleMavenVersion(singleton) : null;
        }
        if (version.startsWith("[") || version.startsWith("(")) {
            Matcher intervals = MAVEN_INTERVAL.matcher(version);
            int end = 0;
            boolean snapshot = false;
            boolean fixed = false;
            while (intervals.find()) {
                String gap = version.substring(end, intervals.start()).strip();
                if (!(end == 0 ? gap.isEmpty() : gap.equals(",")) || (intervals.group(2).isEmpty() && intervals.group(3).isEmpty())) {
                    return null;
                }
                snapshot |= snapshot(intervals.group(2)) || snapshot(intervals.group(3));
                var bound = mavenVersionLiteral(intervals.group(2));
                fixed = end == 0 && intervals.start() == 0 && intervals.end() == version.length()
                        && intervals.group(1).equals("[") && intervals.group(4).equals("]")
                        && intervals.group(2).equals(intervals.group(3)) && bound != null && !bound.floating;
                end = intervals.end();
            }
            return end == version.length() ? new MavenVersion(snapshot, !fixed) : null;
        }
        return mavenVersionLiteral(version);
    }

    private static MavenVersion mavenVersionLiteral(String version) {
        if (version.contains("*") && MAVEN_WILDCARD.matcher(version).matches()) {
            return new MavenVersion(false, true);
        }
        return MAVEN_LITERAL.matcher(version).matches() ? simpleMavenVersion(version) : null;
    }

    private static MavenVersion simpleMavenVersion(String version) {
        return new MavenVersion(snapshot(version), "LATEST".equalsIgnoreCase(version) || "RELEASE".equalsIgnoreCase(version)
                || version.endsWith(".+"));
    }

    private static boolean snapshot(String value) {
        return "SNAPSHOT".equalsIgnoreCase(value) || value.toUpperCase(Locale.ROOT).endsWith("-SNAPSHOT");
    }

    private static boolean workspaceAt(String directory, Set<String> workspaces) {
        for (String cursor = directory; ; cursor = parent(cursor)) {
            if (workspaces.contains(cursor)) return true;
            if (cursor.isEmpty()) return false;
        }
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }

    private static boolean differ(String a, String b) { return a != null && b != null && !Objects.equals(a, b); }

    private static void unchecked(Output output, String path, String explanation, Rule... rules) {
        for (Rule rule : rules) output.add(finding(rule, FindingStatus.NOT_CHECKED, explanation, path, null));
    }

    private static Finding finding(Rule rule, String status, String explanation, String path, Integer line) {
        String severity = switch (status) {
            case FindingStatus.FAIL -> FindingSeverity.HIGH;
            case FindingStatus.WARNING -> FindingSeverity.MEDIUM;
            case FindingStatus.NOT_CHECKED -> FindingSeverity.LOW;
            default -> FindingSeverity.INFO;
        };
        String action = FindingStatus.PASS.equals(status) ? "No change is required for the evaluated inputs." : rule.action;
        return new Finding(rule.id, "DEPENDENCIES", rule.title, status, severity, explanation, action, action, path, line,
                "dependency-metadata (values withheld)", LIMITATIONS);
    }

    private static Finding support(String id, String explanation, String path, Integer line) {
        String action = "Supply supported text manifests and matching lockfiles within the analysis limits.";
        return new Finding(id, "DEPENDENCIES", "Dependency Analysis Coverage", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                explanation, action, action, path, line, null, LIMITATIONS);
    }

    private enum Rule {
        STRUCTURE("DEP-001", "Manifest Structure", "Supply a valid supported POM, npm manifest, or lockfile."),
        LOCK("DEP-002", "npm Lockfile Availability", "Supply the matching npm lockfile beside the manifest."),
        CONSISTENCY("DEP-003", "npm Manifest and Lockfile Consistency", "Reconcile the direct declarations and lockfile for this project."),
        REPRODUCIBILITY("DEP-004", "npm Direct Version Reproducibility", "Supply a consistent lockfile that pins the declared direct versions."),
        SNAPSHOT("DEP-005", "Maven SNAPSHOT Versions", "Use a stable published version when repeatable builds are required."),
        FLOATING("DEP-006", "Maven Dynamic Versions", "Prefer explicit fixed versions or fixed local dependency management."),
        VERSION("DEP-007", "Maven Version Availability", "Supply a resolvable explicit or local managed version for the checked dependency."),
        DUPLICATES("DEP-008", "Duplicate Dependency Declarations", "Consolidate duplicate declarations and make version selection unambiguous.");

        private final String id;
        private final String title;
        private final String action;
        Rule(String id, String title, String action) { this.id = id; this.title = title; this.action = action; }
    }

    private record Manifest(String path, Format format, Result result) {
        boolean shrinkwrap() {
            return path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase("npm-shrinkwrap.json");
        }
    }

    private static final class Scope {
        private final Map<Format, Manifest> files = new LinkedHashMap<>();

        void add(Manifest manifest) {
            // npm uses shrinkwrap ahead of package-lock even if the shrinkwrap cannot be parsed.
            files.merge(manifest.format(), manifest, (current, next) -> current.shrinkwrap() ? current : next);
        }
    }
    private record Coordinate(String group, String name, String type, String classifier) { }
    private record Resolved(Coordinate key, String version, String scope, String optional, Integer line) { }
    private record MavenVersion(boolean snapshot, boolean floating) { }
    private record Note(String status, String explanation, Integer line) { }

    private static final class Decision {
        private Note issue;
        private Note incomplete;
        void fail(String explanation, Integer line) { issue = issue != null && FindingStatus.FAIL.equals(issue.status) ? issue
                : new Note(FindingStatus.FAIL, explanation, line); }
        void warn(String explanation, Integer line) { if (issue == null) issue = new Note(FindingStatus.WARNING, explanation, line); }
        void unknown(String explanation, Integer line) { if (incomplete == null) incomplete = new Note(FindingStatus.NOT_CHECKED, explanation, line); }
        void emit(Output output, Rule rule, String path, String passing) {
            if (issue != null) output.add(finding(rule, issue.status, issue.explanation, path, issue.line));
            if (incomplete != null) output.add(finding(rule, incomplete.status, incomplete.explanation, path, incomplete.line));
            if (issue == null && incomplete == null) output.add(finding(rule, FindingStatus.PASS, passing, path, null));
        }
    }

    private static final class Output {
        private final List<Finding> findings = new ArrayList<>();
        private boolean limited;
        void add(Finding finding) {
            if (findings.size() < MAX_FINDINGS - 1) findings.add(finding);
            else limited = true;
        }
        List<Finding> finish() {
            if (limited) findings.add(support("DEPENDENCIES.LIMIT", "The finding limit was reached; coverage is incomplete.", null, null));
            return List.copyOf(findings);
        }
    }

    /** Resolves only literal values and bounded substitutions from the same uploaded POM. */
    private static final class PropertyResolver {
        private final Map<String, String> properties;
        PropertyResolver(Map<String, String> properties) { this.properties = properties; }

        String resolve(String text) {
            return text == null ? null : expand(text, new LinkedHashSet<>(), new int[]{64});
        }

        private String expand(String text, Set<String> active, int[] remaining) {
            if (text.length() > 1_024 || active.size() >= 12 || text.chars().anyMatch(Character::isISOControl)) {
                return null;
            }
            StringBuilder result = new StringBuilder();
            int start = 0;
            for (int expression; (expression = text.indexOf("${", start)) >= 0;) {
                int end = text.indexOf('}', expression + 2);
                if (end < 0 || remaining[0]-- <= 0) return null;
                String property = text.substring(expression + 2, end);
                String literal = properties.get(property);
                if (literal == null || literal.isBlank() || property.startsWith("env.") || property.startsWith("settings.")
                        || !active.add(property)) return null;
                String value = expand(literal, active, remaining);
                active.remove(property);
                if (value == null || result.length() + expression - start + value.length() > 1_024) return null;
                result.append(text, start, expression).append(value);
                start = end + 1;
            }
            if (result.length() + text.length() - start > 1_024) return null;
            return result.append(text, start, text.length()).toString().strip();
        }
    }
}
