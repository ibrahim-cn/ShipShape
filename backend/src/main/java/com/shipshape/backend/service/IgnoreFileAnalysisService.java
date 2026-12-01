package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static com.shipshape.backend.service.IgnorePatternMatcher.Dialect.DOCKER;
import static com.shipshape.backend.service.IgnorePatternMatcher.Dialect.GIT;

@Service
public class IgnoreFileAnalysisService {
    private static final int MAX_PROJECT_PATTERNS = 4_000;
    private static final int MAX_BUILD_SCOPES = 64;
    private static final int MAX_FINDINGS = 240;
    private static final long MAX_MATCH_WORK = 4_000_000;
    private static final List<String> SECRET_PROBES = List.of(
            ".env", ".env.local", ".env.production", "app.env", "credentials.json", "private.pem", "signing.key", "id_rsa"
    );
    private static final List<String> CLUTTER_PROBES = List.of(
            ".DS_Store", ".idea/workspace.xml", ".vscode/settings.json", "runtime.log", "runtime.pid", "local.tmp"
    );
    private static final Set<String> ARTIFACT_DIRECTORIES = Set.of(
            "node_modules", "target", "dist", "build", "coverage", ".venv", "__pycache__"
    );
    private static final Set<String> CLUTTER_DIRECTORIES = Set.of(".git", ".idea", ".vscode");
    private static final List<String> LIMITATIONS = List.of(
            "Match results apply to the uploaded policies and paths or representative probes, not to a live working tree or build.",
            "Git index, history, and external exclude sources are unavailable. A sensitive filename does not establish that it contains a credential.",
            "Paths are matched case-sensitively using supported syntax. No uploaded content is executed."
    );

    private final ComposeAnalysisService compose;
    private final DockerfileAnalysisService dockerfile;

    public IgnoreFileAnalysisService(ComposeAnalysisService compose, DockerfileAnalysisService dockerfile) {
        this.compose = compose;
        this.dockerfile = dockerfile;
    }

    public static boolean isIgnorePath(String path) {
        String name = filename(path);
        return ".gitignore".equals(name) || name.endsWith(".dockerignore");
    }

    public List<Finding> analyze(ProjectContext context) {
        Findings findings = new Findings();
        Map<String, ProjectFile> uploaded = new LinkedHashMap<>();
        Map<String, IgnorePatternMatcher.Policy> policies = new LinkedHashMap<>();
        int remaining = MAX_PROJECT_PATTERNS;
        for (ProjectFile file : context.files()) {
            uploaded.put(file.path(), file);
            if (!isIgnorePath(file.path())) {
                continue;
            }
            var dialect = filename(file.path()).equals(".gitignore") ? GIT : DOCKER;
            if (!file.textContent()) {
                policies.put(file.path(), new IgnorePatternMatcher.Policy(dialect, List.of(), IgnorePatternMatcher.Problem.SYNTAX, null));
                findings.add(notChecked("IGNORE.NOT_CHECKED", "Ignore File Content",
                        "An uploaded ignore policy was not readable as UTF-8 text.", file.path(), null));
                continue;
            }
            var policy = IgnorePatternMatcher.parse(file.content(), dialect, remaining);
            policies.put(file.path(), policy);
            remaining -= policy.rules().size();
            if (!policy.usable()) {
                boolean limited = policy.problem() == IgnorePatternMatcher.Problem.LIMIT;
                findings.add(notChecked(limited ? "IGNORE.LIMIT" : "IGNORE.PARSE_ERROR", "Ignore Policy Parsing",
                        limited ? "The ignore policy exceeded a parsing limit."
                                : "The ignore policy contains malformed or unsupported syntax; no partial match is used.",
                        file.path(), policy.problemLine()));
            }
        }
        if (policies.isEmpty()) {
            findings.add(notChecked("IGNORE.NOT_CHECKED", "Ignore Analysis Input",
                    "No Git or Docker ignore policy was uploaded.", null, null));
        }

        var budget = new IgnorePatternMatcher.Budget(MAX_MATCH_WORK);
        try {
            analyzeGit(context.files(), policies, findings, budget);
            analyzeDocker(context.files(), uploaded, policies, findings, budget);
        } catch (IgnorePatternMatcher.MatchLimit ex) {
            findings.add(notChecked("IGNORE.LIMIT", "Ignore Matching Limit",
                    "The matching work limit was reached; remaining path decisions were not checked.", null, null));
        }
        return findings.finish();
    }

    private void analyzeGit(List<ProjectFile> files, Map<String, IgnorePatternMatcher.Policy> policies, Findings findings,
                            IgnorePatternMatcher.Budget budget) {
        if (!policies.containsKey(".gitignore")) {
            findings.add(notChecked("IGNORE-001", "Git Ignore Policy", "No root Git ignore policy was uploaded.", null, null));
        }
        Map<String, List<ProjectFile>> byPolicy = new LinkedHashMap<>();
        for (ProjectFile file : files) {
            byPolicy.computeIfAbsent(nearestGitPolicy(file.path(), policies), path -> new ArrayList<>()).add(file);
        }
        for (var entry : policies.entrySet()) {
            if (entry.getValue().dialect() != GIT) {
                continue;
            }
            String policyPath = entry.getKey();
            if (!entry.getValue().usable()) {
                findings.add(notChecked("IGNORE-001", "Git Ignore Policy", "The Git ignore policy is not usable.", policyPath, null));
                continue;
            }
            String scope = parent(policyPath);
            findings.add(pass("IGNORE-001", "Git Ignore Policy",
                    "The uploaded Git ignore policy was parsed; exclusions are evaluated separately.", policyPath, null));
            List<ProjectFile> scoped = byPolicy.getOrDefault(policyPath, List.of());
            Function<String, Decision> match = path -> matchGit(join(scope, path), policies, budget);
            evaluateScope(scoped, scope, policyPath, false, match, gitInputs(scoped, scope), false, findings);
        }
    }

    private String nearestGitPolicy(String path, Map<String, IgnorePatternMatcher.Policy> policies) {
        String directory = parent(path);
        for (;;) {
            String policy = join(directory, ".gitignore");
            if (policies.containsKey(policy) || directory.isEmpty()) {
                return policy;
            }
            directory = parent(directory);
        }
    }

    private Decision matchGit(String path, Map<String, IgnorePatternMatcher.Policy> policies,
                              IgnorePatternMatcher.Budget budget) {
        List<ScopedGitPolicy> active = new ArrayList<>();
        String directory = "";
        for (int start = 0; start < path.length();) {
            budget.spend(1);
            String policyPath = join(directory, ".gitignore");
            var policy = policies.get(policyPath);
            if (policy != null) {
                if (!policy.usable()) {
                    return Decision.UNKNOWN;
                }
                active.add(new ScopedGitPolicy(policyPath, policy, start));
            }
            int slash = path.indexOf('/', start);
            int end = slash < 0 ? path.length() : slash;
            Decision match = Decision.INCLUDED;
            // More local policies outrank the ancestor policies, even if the latter contain more specific globs.
            for (int index = active.size() - 1; index >= 0; index--) {
                var candidate = active.get(index);
                var rule = IgnorePatternMatcher.lastGitMatch(candidate.policy(), path.substring(candidate.offset(), end),
                        slash >= 0, budget);
                if (rule != null) {
                    match = new Decision(rule.negated() ? State.INCLUDED : State.EXCLUDED, candidate.path(), rule.line());
                    break;
                }
            }
            // An ignored parent is pruned before a child rule or child ignore file can reopen a descendant.
            if (slash < 0 || match.state() == State.EXCLUDED) {
                return match;
            }
            directory = path.substring(0, end);
            start = end + 1;
        }
        return Decision.INCLUDED;
    }

    private void analyzeDocker(List<ProjectFile> files, Map<String, ProjectFile> uploaded,
                               Map<String, IgnorePatternMatcher.Policy> policies, Findings findings,
                               IgnorePatternMatcher.Budget budget) {
        Map<BuildKey, BuildScope> scopes = resolveBuilds(files, uploaded, findings);
        Set<String> coveredPolicies = new LinkedHashSet<>();
        Map<String, DockerfileAnalysisService.CopyInputs> inputsByDockerfile = new LinkedHashMap<>();
        for (BuildScope scope : scopes.values()) {
            String override = scope.key().dockerfile() + ".dockerignore";
            String fallback = join(scope.key().directory(), ".dockerignore");
            coveredPolicies.add(override);
            coveredPolicies.add(fallback);
            boolean specific = policies.containsKey(override);
            String selected = specific ? override : fallback;
            var policy = policies.get(selected);
            if (policy == null || !policy.usable()) {
                findings.add(notChecked("IGNORE-002", "Docker Ignore Policy",
                        policy == null ? "No ignore policy was uploaded for this Docker build context."
                                : "The selected Docker ignore policy is not usable; a Dockerfile-specific policy does not fall back on parse failure.",
                        policy == null ? scope.source() : selected, policy == null ? scope.line() : null));
                continue;
            }
            String selection = specific ? "The Dockerfile-specific ignore policy takes precedence for this build context."
                    : "The context-root Docker ignore policy was selected.";
            findings.add(pass("IGNORE-002", "Docker Ignore Policy", scope.assumed()
                    ? selection + " The conventional project-root context is assumed for the root Dockerfile." : selection,
                    selected, null));

            String directory = scope.key().directory();
            List<ProjectFile> scoped = files.stream().filter(file -> inside(directory, file.path())).toList();
            Function<String, Decision> match = path -> {
                var rule = IgnorePatternMatcher.lastDockerMatch(policy, path, budget);
                return rule == null ? Decision.INCLUDED
                        : new Decision(rule.negated() ? State.INCLUDED : State.EXCLUDED, selected, rule.line());
            };
            var copyInputs = inputsByDockerfile.computeIfAbsent(scope.key().dockerfile(),
                    path -> dockerfile.readCopyInputs(uploaded.get(path).content()));
            Set<String> required = new LinkedHashSet<>();
            boolean incomplete = copyInputs.incomplete();
            for (String source : copyInputs.sources()) {
                String input = resolve("", source.startsWith("/") ? source.substring(1) : source);
                if (input == null || input.isEmpty() || scoped.stream().noneMatch(file -> {
                    String relative = relative(directory, file.path());
                    return relative.equals(input) || relative.startsWith(input + "/");
                })) {
                    incomplete = true;
                } else {
                    required.add(input);
                }
            }
            evaluateScope(scoped, directory, selected, true, match, required, incomplete, findings);
        }
        for (var entry : policies.entrySet()) {
            if (entry.getValue().dialect() == DOCKER && !coveredPolicies.contains(entry.getKey())) {
                findings.add(notChecked("IGNORE-002", "Docker Ignore Policy",
                        "The uploaded Docker ignore policy could not be associated with a supported build context.", entry.getKey(), null));
            }
        }
    }

    private Map<BuildKey, BuildScope> resolveBuilds(List<ProjectFile> files, Map<String, ProjectFile> uploaded, Findings findings) {
        Map<BuildKey, BuildScope> scopes = new LinkedHashMap<>();
        int remaining = MAX_BUILD_SCOPES;
        boolean buildEvidence = false;
        for (ProjectFile file : files) {
            if (file.type() != ProjectFileType.COMPOSE) {
                // The multipart classifier marks unreadable files UNSUPPORTED rather than COMPOSE.
                if (!file.textContent() && isComposeFilename(filename(file.path()))) {
                    buildEvidence = true;
                    findings.add(notChecked("IGNORE-002", "Docker Ignore Policy",
                            "An unreadable Compose upload could not be used to determine build contexts.", file.path(), null));
                }
                continue;
            }
            var builds = compose.readLocalBuilds(file.content(), remaining);
            remaining -= builds.builds().size();
            buildEvidence |= builds.incomplete() || !builds.builds().isEmpty();
            if (builds.incomplete()) {
                findings.add(notChecked(builds.limited() ? "IGNORE.LIMIT" : "IGNORE-002", "Docker Ignore Policy",
                        builds.limited() ? "The build-context inspection limit was reached."
                                : "Not all build contexts could be determined from the uploaded Compose document.", file.path(), null));
            }
            for (var build : builds.builds()) {
                String directory = resolve(parent(file.path()), build.context());
                String dockerPath = directory == null ? null : resolve(directory, build.dockerfile());
                ProjectFile input = uploaded.get(dockerPath);
                if (input == null || uploaded.containsKey(directory) || !input.textContent() || input.content() == null || input.content().isBlank()
                        || isIgnorePath(dockerPath) || files.stream().noneMatch(item -> inside(directory, item.path()))) {
                    findings.add(notChecked("IGNORE-002", "Docker Ignore Policy",
                            "A build context or its Dockerfile was not a supported local upload. External and dynamic paths are not resolved.",
                            file.path(), build.line()));
                    continue;
                }
                BuildKey key = new BuildKey(directory, dockerPath);
                scopes.putIfAbsent(key, new BuildScope(key, file.path(), build.line(), false));
            }
        }
        ProjectFile rootDockerfile = uploaded.get("Dockerfile");
        if (!buildEvidence && rootDockerfile != null && rootDockerfile.textContent()
                && rootDockerfile.content() != null && !rootDockerfile.content().isBlank()) {
            BuildKey key = new BuildKey("", rootDockerfile.path());
            scopes.put(key, new BuildScope(key, rootDockerfile.path(), null, true));
        }
        Set<String> coveredDockerfiles = new LinkedHashSet<>();
        scopes.keySet().forEach(key -> coveredDockerfiles.add(key.dockerfile()));
        for (ProjectFile file : files) {
            if (file.type() == ProjectFileType.DOCKERFILE && !coveredDockerfiles.contains(file.path())) {
                findings.add(notChecked("IGNORE-002", "Docker Ignore Policy",
                        "No supported build context was available for this uploaded Dockerfile.", file.path(), null));
            }
        }
        if (scopes.isEmpty() && !buildEvidence && files.stream().noneMatch(file -> file.type() == ProjectFileType.DOCKERFILE)) {
            findings.add(notChecked("IGNORE-002", "Docker Ignore Policy", "No supported Docker build context was uploaded.", null, null));
        }
        return scopes;
    }

    private void evaluateScope(List<ProjectFile> files, String scope, String policyPath, boolean docker,
                               Function<String, Decision> match, Set<String> required, boolean incompleteInputs, Findings findings) {
        Map<String, Boolean> secrets = new LinkedHashMap<>();
        SECRET_PROBES.forEach(path -> secrets.put(path, false));
        Set<String> clutter = new LinkedHashSet<>(CLUTTER_PROBES);
        if (docker) {
            clutter.add(".git/config");
        }
        Set<String> artifacts = new LinkedHashSet<>();
        for (ProjectFile file : files) {
            String path = relative(scope, file.path());
            if (!docker && directoryComponent(path, Set.of(".git"))) {
                continue; // Git metadata is not a normal Git tracking candidate.
            }
            if (sensitive(filename(path))) {
                secrets.put(path, true);
            }
            if (directoryComponent(path, ARTIFACT_DIRECTORIES)) {
                artifacts.add(path);
            } else if (file.type() == ProjectFileType.PACKAGE_MANIFEST) {
                addArtifactProbes(artifacts, path);
            }
            if (directoryComponent(path, CLUTTER_DIRECTORIES) || localClutter(filename(path))) {
                clutter.add(path);
            }
        }

        Map<String, Decision> evaluated = new LinkedHashMap<>();
        Function<String, Decision> cached = path -> evaluated.computeIfAbsent(path, match);
        evaluate(Check.SECRETS, secrets.keySet(), secrets, docker, policyPath, cached, false, findings);
        evaluate(Check.ARTIFACTS, artifacts, Map.of(), docker, policyPath, cached, false, findings);
        evaluate(Check.CLUTTER, clutter, Map.of(), docker, policyPath, cached, false, findings);
        evaluate(Check.INPUTS, required, Map.of(), docker, policyPath, cached, incompleteInputs, findings);
    }

    private void evaluate(Check check, Set<String> candidates, Map<String, Boolean> sensitiveUploads, boolean docker,
                          String policyPath, Function<String, Decision> match, boolean incomplete, Findings findings) {
        Decision gap = null;
        boolean fail = false;
        for (String path : candidates) {
            Decision result = match.apply(path);
            if (result.state() == State.UNKNOWN) {
                incomplete = true;
                continue;
            }
            State unexpected = check == Check.INPUTS ? State.EXCLUDED : State.INCLUDED;
            if (result.state() == unexpected) {
                boolean actualSensitiveUpload = docker && Boolean.TRUE.equals(sensitiveUploads.get(path));
                if (gap == null || (!fail && actualSensitiveUpload)) {
                    gap = result;
                    fail = actualSensitiveUpload;
                }
            }
        }
        if (gap != null) {
            String explanation = fail ? "An uploaded sensitive-path candidate is included in the analyzed Docker context."
                    : check.warning;
            findings.add(finding(check.id, check.title, fail ? FindingStatus.FAIL : FindingStatus.WARNING,
                    fail ? FindingSeverity.HIGH : FindingSeverity.MEDIUM, explanation, check.action,
                    gap.path() == null ? policyPath : gap.path(), gap.line(), check.evidence));
        }
        if (incomplete || candidates.isEmpty()) {
            findings.add(notChecked(check.id, check.title,
                    incomplete ? "Some path decisions could not be verified from the supported uploads."
                            : "No applicable paths could be verified from the uploaded inputs.", policyPath, null));
        } else if (gap == null) {
            findings.add(pass(check.id, check.title, check.passed, policyPath, null));
        }
    }

    private Set<String> gitInputs(List<ProjectFile> files, String scope) {
        Set<String> required = new LinkedHashSet<>();
        for (ProjectFile file : files) {
            String path = file.path();
            if (directoryComponent(path, ARTIFACT_DIRECTORIES) || directoryComponent(path, CLUTTER_DIRECTORIES)) {
                continue;
            }
            if (file.type() == ProjectFileType.PACKAGE_MANIFEST || file.type() == ProjectFileType.DOCKERFILE
                    || file.type() == ProjectFileType.COMPOSE || (file.type() == ProjectFileType.SOURCE
                    && directoryComponent(path, Set.of("src")))) {
                required.add(relative(scope, path));
            }
        }
        return required;
    }

    private static void addArtifactProbes(Set<String> artifacts, String manifest) {
        String base = parent(manifest);
        switch (filename(manifest)) {
            case "package.json", "package-lock.json" -> {
                artifacts.add(join(base, "node_modules/example/index.js"));
                artifacts.add(join(base, "dist/app.js"));
                artifacts.add(join(base, "coverage/report.json"));
            }
            case "pom.xml" -> artifacts.add(join(base, "target/app.jar"));
            case "build.gradle", "build.gradle.kts", "go.mod" -> artifacts.add(join(base, "build/app.bin"));
            case "cargo.toml" -> artifacts.add(join(base, "target/app.bin"));
            case "requirements.txt" -> {
                artifacts.add(join(base, ".venv/bin/python"));
                artifacts.add(join(base, "__pycache__/app.pyc"));
            }
            default -> { }
        }
    }

    private static boolean sensitive(String filename) {
        String name = filename.toLowerCase(Locale.ROOT);
        if (name.endsWith(".example") || name.endsWith(".sample") || name.endsWith(".template")) {
            return false;
        }
        return name.equals(".env") || name.startsWith(".env.") || name.endsWith(".env") || name.endsWith(".pem")
                || name.endsWith(".key") || name.endsWith(".p12") || name.endsWith(".pfx") || name.endsWith(".jks")
                || Set.of("credentials.json", "service-account.json", "id_rsa", "id_ed25519", ".netrc").contains(name);
    }

    private static boolean localClutter(String name) {
        return name.equals(".DS_Store") || name.endsWith(".log") || name.endsWith(".pid") || name.endsWith(".tmp");
    }

    private static boolean directoryComponent(String path, Set<String> names) {
        int start = 0;
        for (int end = path.indexOf('/'); end >= 0; end = path.indexOf('/', start)) {
            if (names.contains(path.substring(start, end))) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    private static boolean isComposeFilename(String name) {
        return Set.of("compose.yml", "compose.yaml", "docker-compose.yml", "docker-compose.yaml")
                .contains(name.toLowerCase(Locale.ROOT));
    }

    /** Resolves normalized relative paths purely within the upload namespace, never via the host. */
    private static String resolve(String base, String supplied) {
        if (supplied == null || supplied.isBlank() || supplied.length() > 500 || !supplied.equals(supplied.strip())
                || supplied.startsWith("/") || supplied.startsWith("~") || supplied.contains("\\")
                || supplied.contains(":") || supplied.contains("$") || supplied.contains("*") || supplied.contains("?")
                || supplied.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (!base.isEmpty()) {
            parts.addAll(List.of(base.split("/")));
        }
        for (String segment : supplied.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                if (parts.isEmpty()) {
                    return null;
                }
                parts.remove(parts.size() - 1);
            } else if (segment.length() > 255 || segment.isBlank()) {
                return null;
            } else {
                parts.add(segment);
            }
        }
        String result = String.join("/", parts);
        return result.length() <= 500 ? result : null;
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String filename(String path) {
        return path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
    }

    private static String join(String parent, String name) {
        return parent.isEmpty() ? name : parent + "/" + name;
    }

    private static boolean inside(String root, String path) {
        return root.isEmpty() || path.startsWith(root + "/");
    }

    private static String relative(String root, String path) {
        return root.isEmpty() ? path : path.substring(root.length() + 1);
    }

    private static Finding pass(String id, String title, String explanation, String path, Integer line) {
        return finding(id, title, FindingStatus.PASS, FindingSeverity.INFO, explanation,
                "No change is required for the evaluated paths.", path, line, null);
    }

    private static Finding notChecked(String id, String title, String explanation, String path, Integer line) {
        return finding(id, title, FindingStatus.NOT_CHECKED, FindingSeverity.LOW, explanation,
                "Supply supported text policies, local build inputs, or a smaller project as applicable.", path, line, null);
    }

    private static Finding finding(String id, String title, String status, String severity, String explanation,
                                   String action, String path, Integer line, String evidence) {
        return new Finding(id, "IGNORE", title, status, severity, explanation, action, action, path, line, evidence, LIMITATIONS);
    }

    private static final class Findings {
        private final List<Finding> findings = new ArrayList<>();
        private boolean limited;

        void add(Finding finding) {
            if (findings.size() < MAX_FINDINGS - 1) {
                findings.add(finding);
            } else {
                limited = true;
            }
        }

        List<Finding> finish() {
            if (limited) {
                findings.add(notChecked("IGNORE.LIMIT", "Ignore Finding Limit",
                        "More findings were available than the response allows; coverage is incomplete.", null, null));
            }
            return List.copyOf(findings);
        }
    }

    private enum State { INCLUDED, EXCLUDED, UNKNOWN }

    private record Decision(State state, String path, Integer line) {
        private static final Decision INCLUDED = new Decision(State.INCLUDED, null, null);
        private static final Decision UNKNOWN = new Decision(State.UNKNOWN, null, null);
    }

    private record ScopedGitPolicy(String path, IgnorePatternMatcher.Policy policy, int offset) { }

    private record BuildKey(String directory, String dockerfile) { }

    private record BuildScope(BuildKey key, String source, Integer line, boolean assumed) { }

    private enum Check {
        SECRETS("IGNORE-003", "Sensitive Path Protection", "One or more representative sensitive paths are still included.",
                "Exclude sensitive paths and keep only intentionally public examples.", "The evaluated sensitive paths were excluded.",
                "sensitive-path (withheld)"),
        ARTIFACTS("IGNORE-004", "Dependency and Build Output", "A relevant dependency or generated-output path is still included.",
                "Exclude regenerated dependencies and build output where appropriate.", "The evaluated dependency and output paths were excluded.",
                "artifact-path (withheld)"),
        CLUTTER("IGNORE-005", "Local and Repository Clutter", "A repository metadata or local clutter path is still included.",
                "Exclude local artifacts and keep repository metadata out of Docker contexts.", "The evaluated clutter paths were excluded.",
                "clutter-path (withheld)"),
        INPUTS("IGNORE-006", "Required Project Inputs", "An evaluated source, manifest, or literal build input is excluded by an ignore rule.",
                "Narrow the exclusions or explicitly include the required input and its parent directories.",
                "The evaluated required inputs remain included.", "required-input (withheld)");

        private final String id;
        private final String title;
        private final String warning;
        private final String action;
        private final String passed;
        private final String evidence;

        Check(String id, String title, String warning, String action, String passed, String evidence) {
            this.id = id;
            this.title = title;
            this.warning = warning;
            this.action = action;
            this.passed = passed;
            this.evidence = evidence;
        }
    }
}
