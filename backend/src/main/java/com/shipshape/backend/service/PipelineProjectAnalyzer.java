package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import com.shipshape.backend.service.PipelineYaml.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.shipshape.backend.dto.FindingStatus.*;

@Component("CI_CD")
public class PipelineProjectAnalyzer implements ProjectAnalyzer.WithInventory {
    private static final String MODULE = "CI_CD";
    private static final int MAX_FILES = 16;
    private static final int MAX_TOTAL_CHARS = 400_000;
    private static final int MAX_JOBS = 40;
    private static final int MAX_STEPS = 60;
    private static final int MAX_FINDINGS = 180;
    private static final Pattern ACTION = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*+@[A-Za-z0-9_./-]+");
    private static final Pattern SHA = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern DIGEST = Pattern.compile("docker://[^\\s@]+@sha256:[a-fA-F0-9]{64}");
    private static final Pattern GL_INPUT = Pattern.compile("\\$\\{?CI_(?:MERGE_REQUEST_[A-Z_]+|COMMIT_REF_NAME|PIPELINE_SOURCE)\\b");
    private static final Pattern GL_INTERPRET = Pattern.compile("(?m)^\\h*(?:eval\\h|(?:ba)?sh\\h+-c\\h)");
    private static final Pattern MAVEN_GOAL = Pattern.compile("(?:^|\\s)(?:package|verify|install)(?:$|\\s)");
    private static final Pattern MAVEN_TEST = Pattern.compile("(?:^|\\s)(?:test|verify|package|install)(?:$|\\s)");
    private static final Pattern GL_TIMEOUT = Pattern.compile("([1-9][0-9]{0,3})\\h+(?:s|sec(?:ond)?s?|m|min(?:ute)?s?|h|hours?)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> GL_GLOBAL = Set.of("default", "include", "stages", "types", "workflow", "variables", "image", "services", "cache", "before_script", "after_script", "spec");
    private static final Set<String> GH_PRIVILEGED = Set.of("pull_request_target", "workflow_run");
    private static final List<String> LIMITS = List.of(
            "Static checks cover the supplied literal YAML subset. Workflows and scripts are never executed or fetched.",
            "Hosted permissions, runner behavior, branch protection, and environment approvals are not verified."
    );

    private final SecretDetectionService secretScan;

    public PipelineProjectAnalyzer(SecretDetectionService secretScan) {
        this.secretScan = secretScan;
    }

    @Override public String module() { return MODULE; }

    static boolean isPipelinePath(String path) {
        return format(path) != Format.UNSUPPORTED;
    }

    private static Format format(String path) {
        String workflowPrefix = "/.github/workflows/";
        String rooted = "/" + path;
        int start = rooted.lastIndexOf(workflowPrefix);
        if (start >= 0) {
            String file = rooted.substring(start + workflowPrefix.length());
            if (!file.contains("/") && (file.endsWith(".yml") || file.endsWith(".yaml"))) return Format.GITHUB;
        }
        if (path.equals(".gitlab-ci.yml") || path.endsWith("/.gitlab-ci.yml")) return Format.GITLAB;
        return Format.UNSUPPORTED;
    }

    @Override public Evaluation evaluate(ProjectContext context) {
        List<Finding> findings = new ArrayList<>();
        List<ProjectAnalyzerFileResult> files = new ArrayList<>();
        int accepted = 0;
        int chars = 0;
        for (var file : context.files()) {
            var kind = format(file.path());
            if (kind == Format.UNSUPPORTED && file.type() != ProjectFileType.CI_CONFIG) continue;
            if (++accepted > MAX_FILES || findings.size() >= MAX_FINDINGS - 1) {
                findings.add(finding(Rule.LIMIT, NOT_CHECKED, "The project pipeline scan reached a file or finding limit.", file.path(), null));
                break;
            }
            if (kind == Format.UNSUPPORTED || !file.textContent()) {
                findings.add(finding(Rule.INPUT, NOT_CHECKED, "This pipeline format or encoding is unsupported.", file.path(), null));
                files.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.UNSUPPORTED));
                continue;
            }
            if (file.content().length() > PipelineYaml.MAX_CHARS || file.content().length() > MAX_TOTAL_CHARS - chars) {
                findings.add(finding(Rule.LIMIT, NOT_CHECKED, "The pipeline exceeds a file or project parsing budget.", file.path(), null));
                continue;
            }
            chars += file.content().length();
            try {
                var checks = inspect(file, kind, PipelineYaml.read(file.content()));
                if (checks.size() >= MAX_FINDINGS - findings.size()) {
                    findings.add(finding(Rule.LIMIT, NOT_CHECKED, "The finding limit left this pipeline unchecked.", file.path(), null));
                    break;
                }
                findings.addAll(checks);
                files.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.ANALYZED));
            } catch (PipelineYaml.Rejected error) {
                findings.add(finding(error.limited ? Rule.LIMIT : Rule.PARSE, NOT_CHECKED,
                        error.limited ? "The pipeline exceeded an analysis limit." : "Invalid or unsupported YAML was rejected.", file.path(), error.line));
                files.add(new ProjectAnalyzerFileResult(file.path(), error.limited ? FileAnalysisStatus.NOT_ANALYZED : FileAnalysisStatus.PARSE_ERROR));
            }
        }
        if (findings.isEmpty()) findings.add(finding(Rule.INPUT, NOT_CHECKED, "No recognized pipeline definition was uploaded.", null, null));
        return new Evaluation(List.copyOf(findings), List.copyOf(files));
    }

    private List<Finding> inspect(ProjectFile file, Format kind, Value root) {
        boolean github = kind == Format.GITHUB;
        var jobs = jobs(root, github);
        var checks = new Checks(file.path());
        boolean unresolved = jobs.isEmpty() || (!github && (root.has("include") || root.has("spec")));
        var triggers = root.field("on");
        var events = github ? events(triggers) : Set.<String>of();
        if (github && events.isEmpty()) unresolved = true;
        if (github) {
            boolean privileged = events.stream().anyMatch(GH_PRIVILEGED::contains);
            checks.add(Rule.PR, privileged ? WARNING : events.isEmpty() ? NOT_CHECKED : PASS,
                    privileged ? "A privileged pull-request or workflow-completion trigger warrants a trust-boundary review."
                            : events.isEmpty() ? "Supported workflow triggers could not be established."
                            : "No supported privileged pull-request or workflow-completion trigger was identified.", triggers);
        } else {
            checks.add(Rule.PR, NOT_CHECKED, "Merge request trust and protected variable settings are not available in this file.", root);
        }

        Map<String, Job> work = new LinkedHashMap<>();
        for (var entry : jobs.entrySet()) {
            var job = entry.getValue();
            if (job.mapping() == null) {
                unresolved = true;
                continue;
            }
            if (github && job.has("uses")) {
                references(checks, job.field("uses"));
                unresolved = true; // Reusable job behavior is external to this definition.
            }
            if (!github && (job.has("extends") || job.has("trigger") || job.has("inherit") || job.has("before_script"))) unresolved = true;
            var body = job.field(github ? "steps" : "script");
            if (github && (body == null || body.sequence() == null || body.items().isEmpty())) unresolved = true;
            if (!github && (body == null || body.text() == null && body.sequence() == null)) unresolved = true;
            var steps = github ? body == null ? List.<Value>of() : body.items()
                    : body == null ? List.<Value>of() : body.text() != null ? List.of(body) : body.items();
            if (steps.size() > MAX_STEPS) throw new PipelineYaml.Rejected(true, body.line());
            if (github) {
                Value permission = job.has("permissions") ? job.field("permissions") : root.field("permissions");
                int permissionLevel = permissions(permission);
                checks.add(Rule.PERMISSION, permissionLevel == 2 ? WARNING : permissionLevel < 0 ? NOT_CHECKED : PASS,
                        permissionLevel == 2 ? "A workflow token has broad write permissions." : permissionLevel < 0
                                ? "Effective workflow token permissions cannot be established." : "Explicit token scope is within the supported breadth policy.",
                        permission != null ? permission : job);
            }
            Value timeout = job.field(github ? "timeout-minutes" : "timeout");
            if (!github && timeout == null && root.field("default") != null) timeout = root.field("default").field("timeout");
            boolean bounded = positiveTimeout(timeout, github);
            checks.add(Rule.TIMEOUT, bounded ? PASS : timeout != null && dynamic(timeout.text()) ? NOT_CHECKED : WARNING,
                    bounded ? "An explicit timeout in the supported range is configured."
                            : "A finite explicit timeout could not be established.", timeout != null ? timeout : job);

            boolean build = false, test = false, buildBeforeDeploy = false, testBeforeDeploy = false;
            String stage = text(job.field("stage"));
            boolean deploy = job.has("environment") || "deploy".equals(stage);
            boolean sawScript = false, sawDeployCommand = false;
            for (var step : steps) {
                Value script = github ? step.field("run") : step;
                if (github && step.has("uses")) references(checks, step.field("uses"));
                if (github && !step.has("uses") && script == null) unresolved = true;
                if (script == null) continue;
                if (script.text() == null || script.text().isBlank()) { unresolved = true; continue; }
                sawScript = true;
                String command = script.text();
                boolean inputRisk = github ? githubInput(command) : GL_INPUT.matcher(command).find() && GL_INTERPRET.matcher(command).find();
                checks.add(Rule.INPUT_SCRIPT, inputRisk ? WARNING : dynamic(command) || !github && GL_INPUT.matcher(command).find() ? NOT_CHECKED : PASS,
                        inputRisk ? "Untrusted pipeline input is passed directly into a script interpreter."
                                : "Only direct, supported input interpolation patterns were evaluated.", script);
                if (dynamic(command)) unresolved = true;
                if (github && (step.has("if") || step.has("continue-on-error"))) { unresolved = true; continue; }
                for (String line : command.split("\\R")) {
                    String literal = line.strip();
                    if (literal.isEmpty() || literal.startsWith("#")) continue;
                    var intent = intent(literal);
                    if (intent.deploy()) {
                        deploy = true;
                        sawDeployCommand = true;
                    }
                    if (!sawDeployCommand) {
                        buildBeforeDeploy |= intent.build();
                        testBeforeDeploy |= intent.test();
                    }
                    build |= intent.build();
                    test |= intent.test();
                }
            }
            if (!sawScript && !steps.isEmpty()) {
                checks.add(Rule.INPUT_SCRIPT, NOT_CHECKED, "External action or template script handling is not inspected.", job);
            }
            boolean conditional = job.has("if") || job.has("rules") || job.has("only") || job.has("except")
                    || job.has("continue-on-error") || job.has("allow_failure") || "manual".equals(text(job.field("when")));
            work.put(entry.getKey(), new Job(job, build, test, conditional, deploy,
                    sawDeployCommand && buildBeforeDeploy, sawDeployCommand && testBeforeDeploy,
                    dependencies(job.field("needs"), github)));
        }

        if (!github) checks.add(Rule.PERMISSION, NOT_CHECKED, "GitLab token rights are not established by the supplied YAML.", root);
        if (unresolved) checks.add(Rule.INPUT, NOT_CHECKED, "Some workflow structure, templates, or dynamic behavior cannot be resolved from the upload.", root);
        boolean build = work.values().stream().anyMatch(Job::build);
        boolean test = work.values().stream().anyMatch(Job::test);
        checks.add(Rule.BUILD_TEST, build && test ? PASS : unresolved ? NOT_CHECKED : WARNING,
                build && test ? "Recognizable build and test commands are present." : "Explicit build and test work could not both be identified.", root);

        for (var entry : work.entrySet()) {
            var job = entry.getValue();
            if (!job.deploy()) continue;
            var upstream = validation(entry.getKey(), work, new HashSet<>(), new LinkedHashMap<>());
            boolean customSuccessCondition = github ? job.value().has("if")
                    : job.value().has("rules") || Set.of("always", "on_failure").contains(text(job.value().field("when")));
            boolean unverified = unresolved || upstream.unresolved() || customSuccessCondition;
            boolean validated = !unverified
                    && (upstream.build() || job.buildBeforeDeploy()) && (upstream.test() || job.testBeforeDeploy());
            checks.add(Rule.DEPLOY_VALIDATION, validated ? PASS : unverified ? NOT_CHECKED : WARNING,
                    validated ? "Recognizable validation is linked to the deployment." : customSuccessCondition
                            ? "A custom deployment condition prevents verifying that validation success is required."
                            : "No complete, explicit build and test prerequisite was established for deployment.", job.value());
            boolean environment = !text(job.value().field("environment")).isBlank()
                    || job.value().field("environment") != null && !text(job.value().field("environment").field("name")).isBlank();
            boolean gate = github ? events.equals(Set.of("workflow_dispatch")) : "manual".equals(text(job.value().field("when")));
            checks.add(Rule.DEPLOY_GATE, !environment || !gate ? WARNING : NOT_CHECKED,
                    !environment || !gate ? "A deployment does not have both a named environment and a supported explicit manual gate."
                            : "A manual gate and environment are declared; branch restrictions and approvals cannot be verified.", job.value());
        }
        var scan = secretScan.scan(file.path(), ProjectFileType.CI_CONFIG, file.content());
        if (!scan.findings().isEmpty()) {
            checks.add(Rule.SECRET, FAIL, "A literal credential pattern was found in the pipeline definition.", scan.findings().get(0).getLineNumber());
        }
        if (scan.truncated() || scan.findingLimitReached() || scan.referencesSeen()) {
            checks.add(Rule.SECRET, NOT_CHECKED, "The bounded credential scan could not resolve all references or inputs.", root);
        } else if (scan.findings().isEmpty()) {
            checks.add(Rule.SECRET, PASS, "No supported literal credential pattern was detected.", root);
        }
        return checks.finish();
    }

    private static Map<String, Value> jobs(Value root, boolean github) {
        Value source = github ? root.field("jobs") : root;
        if (source == null || source.mapping() == null) return Map.of();
        Map<String, Value> result = new LinkedHashMap<>();
        for (var item : source.mapping().entrySet()) {
            if (!github && (GL_GLOBAL.contains(item.getKey()) || item.getKey().startsWith("."))) continue;
            if (result.size() == MAX_JOBS) throw new PipelineYaml.Rejected(true, item.getValue().line());
            result.put(item.getKey(), item.getValue());
        }
        return result;
    }

    private static Set<String> events(Value trigger) {
        if (trigger == null) return Set.of();
        if (trigger.mapping() != null) return trigger.mapping().keySet().stream().allMatch(PipelineProjectAnalyzer::eventName)
                ? trigger.mapping().keySet() : Set.of();
        if (trigger.text() != null) return eventName(trigger.text()) ? Set.of(trigger.text()) : Set.of();
        var events = new HashSet<String>();
        for (var item : trigger.items()) {
            if (!eventName(item.text())) return Set.of();
            events.add(item.text());
        }
        return events;
    }

    private static boolean eventName(String value) {
        return value != null && value.matches("[a-z][a-z0-9_]{0,63}");
    }

    private static int permissions(Value value) {
        if (value == null) return -1;
        if (value.mapping() == null) return switch (text(value)) {
            case "read-all" -> 0;
            case "write-all" -> 2;
            default -> -1;
        };
        int writes = 0;
        for (Value scope : value.mapping().values()) {
            switch (text(scope)) {
                case "write" -> writes++;
                case "read", "none" -> { }
                default -> { return -1; }
            }
        }
        return writes >= 3 ? 2 : writes;
    }

    private static void references(Checks checks, Value ref) {
        String value = text(ref);
        boolean recognized = ACTION.matcher(value).matches() || value.startsWith("docker://");
        boolean pinned = DIGEST.matcher(value).matches() || recognized && !value.startsWith("docker://")
                && SHA.matcher(value.substring(value.lastIndexOf('@') + 1)).matches();
        checks.add(Rule.REFERENCE, pinned ? PASS : recognized ? WARNING : NOT_CHECKED,
                pinned ? "A remote reference is pinned to an immutable identifier." : recognized
                        ? "A remote action or image reference is mutable." : "A local, dynamic or unsupported action reference cannot be assessed.", ref);
    }

    private static boolean githubInput(String script) {
        // Inspect bounded expression fragments individually. No expressions are evaluated.
        int start = 0;
        while ((start = script.indexOf("${{", start)) >= 0) {
            int end = script.indexOf("}}", start + 3);
            if (end < 0) return false;
            String expression = script.substring(start + 3, end).toLowerCase(Locale.ROOT);
            if (expression.contains("github.event.") || expression.contains("github.head_ref")
                    || expression.contains("github.ref_name") || expression.contains("inputs.")) return true;
            start = end + 2;
        }
        return false;
    }

    private static Intent intent(String command) {
        if (dynamic(command) || command.contains(";") || command.contains("||") || command.contains("&&")) return Intent.NONE;
        boolean maven = command.startsWith("mvn ") || command.startsWith("./mvnw ");
        boolean skipped = command.contains("-DskipTests") || command.contains("-Dmaven.test.skip");
        boolean build = maven && MAVEN_GOAL.matcher(command).find() || command.matches("(?:npm|pnpm|yarn) (?:run )?build(?: .*)?")
                || command.startsWith("docker build ") || command.equals("./gradlew build");
        boolean test = maven && !skipped && MAVEN_TEST.matcher(command).find() || command.matches("(?:npm|pnpm|yarn) (?:run )?test(?: .*)?")
                || command.matches("(?:python3? -m )?pytest(?: .*)?") || command.equals("./gradlew test")
                || command.equals("./gradlew build");
        boolean deploy = command.startsWith("kubectl apply ") || command.startsWith("helm upgrade ") || command.startsWith("docker push ")
                || command.startsWith("npm publish") || command.startsWith("aws ecs update-service ")
                || command.startsWith("terraform apply");
        return new Intent(build, test, deploy);
    }

    private static List<String> dependencies(Value needs, boolean github) {
        if (needs == null) return List.of();
        if (github && needs.text() != null && !dynamic(needs.text())) return List.of(needs.text());
        if (needs.sequence() == null) return null;
        List<String> names = new ArrayList<>();
        for (var item : needs.items()) {
            String name = item.text();
            if (!github && item.mapping() != null && !item.has("project") && !item.has("pipeline") && !item.has("optional")) name = text(item.field("job"));
            if (name == null || name.isBlank() || dynamic(name)) return null;
            names.add(name);
        }
        return List.copyOf(names);
    }

    private static Validation validation(String name, Map<String, Job> all, Set<String> active, Map<String, Validation> cache) {
        if (cache.containsKey(name)) return cache.get(name);
        if (!active.add(name)) return new Validation(false, false, true);
        var job = all.get(name);
        if (job.needs() == null) {
            active.remove(name);
            return new Validation(false, false, true);
        }
        boolean build = false, test = false, unresolved = false;
        for (String prerequisite : job.needs()) {
            Job upstream = all.get(prerequisite);
            if (upstream == null || upstream.conditional() || upstream.deploy()) { unresolved = true; continue; }
            var inherited = validation(prerequisite, all, active, cache);
            build |= upstream.build() || inherited.build();
            test |= upstream.test() || inherited.test();
            unresolved |= inherited.unresolved();
        }
        active.remove(name);
        var result = new Validation(build, test, unresolved);
        cache.put(name, result);
        return result;
    }

    private static boolean positiveTimeout(Value timeout, boolean github) {
        String value = text(timeout);
        if (!github) return GL_TIMEOUT.matcher(value).matches();
        return value.matches("[1-9][0-9]{0,2}") && Integer.parseInt(value) <= 360;
    }

    private static String text(Value value) { return value == null || value.text() == null ? "" : value.text().strip(); }
    private static boolean dynamic(String value) { return value != null && (value.contains("${{") || value.contains("$[[") || value.contains("${")); }

    private static Finding finding(Rule rule, String status, String message, String path, Integer line) {
        String severity = FAIL.equals(status) ? FindingSeverity.HIGH : WARNING.equals(status) ? FindingSeverity.MEDIUM
                : NOT_CHECKED.equals(status) ? FindingSeverity.LOW : FindingSeverity.INFO;
        return new Finding(rule.id, MODULE, rule.title, status, severity, message, rule.action, rule.action, path, line,
                "pipeline-setting (value withheld)", LIMITS);
    }

    private static final class Checks {
        private final String path;
        private final Map<Rule, Finding> findings = new LinkedHashMap<>();
        private Checks(String path) { this.path = path; }
        void add(Rule rule, String status, String message, Value at) { add(rule, status, message, at == null ? null : at.line()); }
        void add(Rule rule, String status, String message, Integer line) {
            // Keep a decisive example per rule and a separate coverage finding when needed.
            findings.merge(rule, finding(rule, status, message, path, line), (old, next) -> priority(old.getStatus()) >= priority(status) ? old : next);
            if (NOT_CHECKED.equals(status) && rule != Rule.INPUT) {
                findings.putIfAbsent(Rule.INPUT, finding(Rule.INPUT, NOT_CHECKED, "Some pipeline behavior could not be checked statically.", path, line));
            }
        }
        private static int priority(String status) {
            return switch (status) { case FAIL -> 3; case WARNING -> 2; case NOT_CHECKED -> 1; default -> 0; };
        }
        List<Finding> finish() { return List.copyOf(findings.values()); }
    }

    private enum Format { GITHUB, GITLAB, UNSUPPORTED }
    private record Job(Value value, boolean build, boolean test, boolean conditional, boolean deploy,
                       boolean buildBeforeDeploy, boolean testBeforeDeploy, List<String> needs) { }
    private record Validation(boolean build, boolean test, boolean unresolved) { }
    private record Intent(boolean build, boolean test, boolean deploy) { static final Intent NONE = new Intent(false, false, false); }
    private enum Rule {
        INPUT("CICD.INPUT", "Pipeline Coverage", "Supply complete, supported literal pipeline definitions."),
        PARSE("CICD.PARSE_ERROR", "Pipeline Parsing", "Supply one safe YAML document without aliases or unsupported tags."),
        LIMIT("CICD.LIMIT", "Pipeline Limit", "Upload a smaller subset of pipeline definitions."),
        BUILD_TEST("CICD-001", "Build and Test Validation", "Define recognizable build and test jobs or steps."),
        PERMISSION("CICD-002", "Workflow Permissions", "Set explicit least-privilege token scopes per job."),
        REFERENCE("CICD-003", "Action Reference Pinning", "Pin actions to reviewed full commit SHAs and images to digests."),
        PR("CICD-004", "Pull Request Trust", "Isolate untrusted validation from privileged jobs and secrets."),
        SECRET("CICD-005", "Pipeline Credentials", "Remove literal credentials and use scoped secret references."),
        INPUT_SCRIPT("CICD-006", "Workflow Input Handling", "Pass untrusted inputs as data and quote variable access."),
        TIMEOUT("CICD-007", "Job Timeout", "Set a finite explicit job timeout."),
        DEPLOY_VALIDATION("CICD-008", "Deployment Validation", "Require build and test validation before deployment."),
        DEPLOY_GATE("CICD-009", "Deployment Safeguards", "Declare an explicit deployment gate and review environment restrictions separately.");

        final String id;
        final String title;
        final String action;
        Rule(String id, String title, String action) { this.id = id; this.title = title; this.action = action; }
    }
}
