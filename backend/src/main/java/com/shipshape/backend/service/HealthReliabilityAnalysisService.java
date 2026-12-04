package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import com.shipshape.backend.service.SpringProductionConfig.Location;
import com.shipshape.backend.service.SpringProductionConfig.Source;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.shipshape.backend.service.SpringConfigParser.key;
import static com.shipshape.backend.service.SpringProductionConfig.setting;

@Service
public class HealthReliabilityAnalysisService {
    private static final int MAX_PROJECT_SETTINGS = 6_000;
    private static final int MAX_PROJECT_DOCUMENTS = 128;
    private static final int MAX_FINDINGS = 240;
    private static final Duration MAX_DURATION = Duration.ofDays(7);
    private static final long MAX_DURATION_NANOS = MAX_DURATION.toNanos();
    private static final Pattern ENDPOINT = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern INDICATOR = Pattern.compile("\\*|[A-Za-z0-9_.-]++(?:/[A-Za-z0-9_.-]++)*+");
    private static final int MAX_QUANTITY_LENGTH = 128;
    private static final String DECIMAL = "(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)";
    private static final Pattern DURATION_PART = Pattern.compile("(" + DECIMAL + ")(ns|us|µs|μs|ms|s|m|h)");
    private static final Pattern MEMORY = Pattern.compile("(" + DECIMAL + ")(b|[kmgt]i?b?)?");
    private static final String HEALTH_GROUP = key("management.endpoint.health.group");
    private static final List<String> LIMITATIONS = List.of(
            "Health and reliability checks inspect supplied static configuration only; runtime health is not verified.",
            "Framework and container-runtime defaults are not treated as explicit production configuration.",
            "Healthcheck, dependency, and resource settings are never executed or enforced by this analysis."
    );

    private final SpringConfigParser springParser = new SpringConfigParser();
    private final ComposeAnalysisService composeAnalysisService;
    private final DockerfileAnalysisService dockerfileAnalysisService;

    public HealthReliabilityAnalysisService(ComposeAnalysisService composeAnalysisService,
                                            DockerfileAnalysisService dockerfileAnalysisService) {
        this.composeAnalysisService = composeAnalysisService;
        this.dockerfileAnalysisService = dockerfileAnalysisService;
    }

    public List<Finding> analyze(ProjectContext context) {
        return evaluate(context).findings();
    }

    ProjectAnalyzer.Evaluation evaluate(ProjectContext context) {
        Output output = new Output();
        analyzeSpring(context, output);
        analyzeCompose(context, output);
        analyzeDockerfiles(context, output);
        return output.finish();
    }

    private void analyzeSpring(ProjectContext context, Output output) {
        List<ProjectFile> files = context.files().stream()
                .filter(SpringConfigParser::supports)
                .sorted(Comparator.comparing(ProjectFile::path))
                .toList();
        if (files.isEmpty()) {
            output.add(coverage("HEALTH_RELIABILITY.SPRING.NOT_CHECKED", "Spring Health Configuration",
                    "No supported Spring Boot application configuration was uploaded.", null));
            return;
        }

        Map<String, List<Source>> scopes = new LinkedHashMap<>();
        int settings = 0;
        int documents = 0;
        for (ProjectFile file : files) {
            String profile = SpringConfigParser.filenameProfile(file.path());
            String directory = file.path().substring(0, Math.max(0, file.path().lastIndexOf('/')));
            var scope = scopes.computeIfAbsent(directory, ignored -> new ArrayList<>());
            if (profile != null && !SpringProductionConfig.isProduction(profile)) {
                scope.add(new Source(file.path(), profile, null));
                continue;
            }
            if (output.limited) {
                return;
            }
            SpringConfigParser.Result result = file.textContent() ? springParser.parse(file.path(), file.content()) : null;
            if (result != null && result.usable()) {
                if (settings + result.settings() > MAX_PROJECT_SETTINGS
                        || documents + result.documents().size() > MAX_PROJECT_DOCUMENTS) {
                    result = new SpringConfigParser.Result(List.of(), SpringConfigParser.Problem.LIMIT, null, 0);
                } else {
                    settings += result.settings();
                    documents += result.documents().size();
                }
            }
            if (result == null) {
                output.file(file.path(), FileAnalysisStatus.UNSUPPORTED);
                output.add(coverage("HEALTH_RELIABILITY.INPUT.NOT_CHECKED", "Spring Health Configuration Input",
                        "An uploaded application configuration was not readable text.", new Location(file.path(), null)));
            } else if (!result.usable()) {
                boolean limited = result.problem() == SpringConfigParser.Problem.LIMIT;
                output.file(file.path(), limited ? FileAnalysisStatus.NOT_ANALYZED : FileAnalysisStatus.PARSE_ERROR);
                output.add(coverage(limited ? "HEALTH_RELIABILITY.LIMIT" : "HEALTH_RELIABILITY.PARSE_ERROR",
                        limited ? "Spring Health Configuration Limit" : "Spring Health Configuration Parsing",
                        limited ? "A Spring configuration analysis limit was reached. No partial settings are used."
                                : "The uploaded configuration could not be parsed completely. No partial settings are used.",
                        new Location(file.path(), result.line())));
            }
            scope.add(new Source(file.path(), profile, result));
        }

        for (List<Source> scope : scopes.values()) {
            if (output.limited) {
                break;
            }
            analyzeSpringScope(scope, output);
            if (!output.limited) {
                scope.stream().filter(Source::usable).forEach(file -> output.file(file.path(), FileAnalysisStatus.ANALYZED));
            }
        }
    }

    private void analyzeSpringScope(List<Source> files, Output output) {
        var candidates = SpringProductionConfig.discover(files);
        var active = candidates.unresolvedActive();
        if (candidates.profiles().isEmpty()) {
            uncheckedSpring(output, active == null ? "No explicit supported production profile was established in this configuration directory."
                            : "The configured active profile is unresolved, conflicting, or unsupported.",
                    location(active, files.get(0).location()));
            return;
        }
        if (active != null) {
            output.add(coverage("HEALTH_RELIABILITY.SPRING.NOT_CHECKED", "Spring Health Configuration",
                    "The active profile is unresolved; only independently established candidates are considered.",
                    SpringProductionConfig.location(active)));
        }
        for (var candidate : candidates.profiles().entrySet()) {
            if (output.limited) {
                return;
            }
            var result = SpringProductionConfig.resolve(candidate.getKey(), candidate.getValue(), files);
            Location evidence = result.location();
            if (!result.usable()) {
                uncheckedSpring(output, result.issue(), evidence);
                continue;
            }
            var settings = result.settings();
            springEndpoint(settings, evidence, output);
            springProbes(settings, evidence, output);
            springDetails(settings, evidence, output);
            springShutdown(settings, evidence, output);
        }
    }

    private void springEndpoint(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var include = setting(settings, "management.endpoints.web.exposure.include");
        var exclude = setting(settings, "management.endpoints.web.exposure.exclude");
        var healthEnabled = setting(settings, "management.endpoint.health.enabled");
        var healthAccess = setting(settings, "management.endpoint.health.access");
        if (healthEnabled == null) {
            healthEnabled = setting(settings, "management.endpoints.enabled-by-default");
        }
        if (healthAccess == null) {
            healthAccess = setting(settings, "management.endpoints.access.default");
        }
        var maximumAccess = setting(settings, "management.endpoints.access.max-permitted");
        var port = setting(settings, "management.server.port");

        Set<String> excluded = exclude == null ? Set.of() : endpointNames(exclude);
        if ("-1".equals(literal(port)) || "none".equals(access(maximumAccess))) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "Management HTTP exposure or all endpoint access is explicitly disabled.",
                    location("-1".equals(literal(port)) ? port : maximumAccess, evidence)));
            return;
        }
        if (excluded != null && (excluded.contains("*") || excluded.contains("health"))) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The supplied settings explicitly exclude the health endpoint from web exposure.", location(exclude, evidence)));
            return;
        }
        Boolean enabled = bool(healthEnabled);
        String endpointAccess = access(healthAccess);
        boolean accessDisabled = "none".equals(endpointAccess);
        if (enabled != null && endpointAccess != null && enabled == accessDisabled) {
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "The legacy and current endpoint access settings disagree.", location(healthAccess, evidence)));
            return;
        }
        if (invalidBoolean(healthEnabled) || invalidAccess(healthAccess) || invalidAccess(maximumAccess) || invalidPort(port)) {
            var source = invalidBoolean(healthEnabled) ? healthEnabled : invalidAccess(healthAccess) ? healthAccess
                    : invalidAccess(maximumAccess) ? maximumAccess : port;
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "The health endpoint enablement, access, or management port setting is unresolved or unsupported.",
                    location(source, evidence)));
            return;
        }
        if (Boolean.FALSE.equals(enabled) || accessDisabled) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The Actuator health endpoint is explicitly disabled.",
                    location(accessDisabled ? healthAccess : healthEnabled, evidence)));
            return;
        }

        if (include == null) {
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "No explicit management web exposure include setting was available; framework defaults are not assumed.",
                    location(excluded == null ? exclude : null, evidence)));
            return;
        }
        Set<String> included = endpointNames(include);
        if (included == null || excluded == null) {
            var source = included == null ? include : exclude;
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "A management web exposure setting is unresolved or unsupported.", location(source, evidence)));
            return;
        }
        if (!included.contains("health") && !included.contains("*")) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The supplied settings do not include the Actuator health endpoint.", location(include, evidence)));
            return;
        }
        output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.PASS,
                "The health endpoint is explicitly included in management web exposure.", location(include, evidence)));
    }

    private void springProbes(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var enabled = setting(settings, "management.endpoint.health.probes.enabled");
        var additionalPaths = setting(settings, "management.endpoint.health.probes.add-additional-paths");
        var readiness = setting(settings, "management.endpoint.health.group.readiness.include");
        var liveness = setting(settings, "management.endpoint.health.group.liveness.include");
        var livenessState = setting(settings, "management.health.livenessstate.enabled");
        var readinessState = setting(settings, "management.health.readinessstate.enabled");

        if (Boolean.FALSE.equals(bool(enabled))
                || Boolean.FALSE.equals(bool(livenessState)) || Boolean.FALSE.equals(bool(readinessState))) {
            var source = Boolean.FALSE.equals(bool(enabled)) ? enabled
                    : Boolean.FALSE.equals(bool(livenessState)) ? livenessState : readinessState;
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.WARNING,
                    "Readiness or liveness probes are explicitly disabled.", location(source, evidence)));
            return;
        }
        var readinessList = indicators(readiness);
        var livenessList = indicators(liveness);
        if (readinessList == Indicators.EMPTY || livenessList == Indicators.EMPTY) {
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.WARNING,
                    "An explicit readiness or liveness probe group has no indicators.",
                    location(readinessList == Indicators.EMPTY ? readiness : liveness, evidence)));
            return;
        }
        if (invalidBoolean(enabled) || invalidBoolean(additionalPaths) || invalidBoolean(livenessState) || invalidBoolean(readinessState)
                || readinessList == Indicators.UNKNOWN || livenessList == Indicators.UNKNOWN) {
            var source = invalidBoolean(enabled) ? enabled : invalidBoolean(additionalPaths) ? additionalPaths
                    : invalidBoolean(livenessState) ? livenessState : invalidBoolean(readinessState) ? readinessState
                    : readinessList == Indicators.UNKNOWN ? readiness : liveness;
            output.add(notChecked(Rule.SPRING_PROBES,
                    "A readiness or liveness probe setting is unresolved or unsupported.", location(source, evidence)));
            return;
        }
        if (Boolean.TRUE.equals(bool(enabled))) {
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.PASS,
                    "Readiness and liveness probe support is explicitly enabled.", location(enabled, evidence)));
            return;
        }
        if (readinessList == Indicators.PRESENT && livenessList == Indicators.PRESENT) {
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.PASS,
                    "Explicit readiness and liveness probe groups are configured.", location(readiness, evidence)));
            return;
        }
        output.add(notChecked(Rule.SPRING_PROBES,
                "Probe enablement is not explicit; availability depends on the platform and framework defaults.",
                additionalPaths == null ? evidence : new Location(additionalPaths.path(), additionalPaths.line())));
    }

    private void springDetails(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var details = setting(settings, "management.endpoint.health.show-details");
        var components = setting(settings, "management.endpoint.health.show-components");
        List<SpringConfigParser.Setting> disclosure = new ArrayList<>();
        if (details != null) {
            disclosure.add(details);
        }
        if (components != null) {
            disclosure.add(components);
        }
        settings.forEach((name, value) -> {
            if (name.equals(HEALTH_GROUP) || name.startsWith(HEALTH_GROUP + "[")) {
                disclosure.add(SpringConfigParser.Setting.unresolvedAt(value.path(), value.line()));
            } else if (name.startsWith(HEALTH_GROUP + ".")) {
                int field = name.indexOf('.', HEALTH_GROUP.length() + 1);
                String property = field < 0 ? "" : name.substring(field + 1);
                if (property.equals("showdetails") || property.equals("showcomponents")) {
                    disclosure.add(value);
                } else if (field < 0 || property.startsWith("showdetails[") || property.startsWith("showdetails.")
                        || property.startsWith("showcomponents[") || property.startsWith("showcomponents.")) {
                    disclosure.add(SpringConfigParser.Setting.unresolvedAt(value.path(), value.line()));
                }
            }
        });
        SpringConfigParser.Setting uncertain = null;
        for (var item : disclosure) {
            String value = showSetting(item);
            if ("always".equals(value)) {
                output.add(finding(Rule.SPRING_DETAILS, FindingStatus.WARNING,
                        "Health details or components are configured for unconditional disclosure.", location(item, evidence)));
                return;
            }
            if (uncertain == null && !"never".equals(value)) {
                uncertain = item;
            }
        }
        if (uncertain != null) {
            output.add(notChecked(Rule.SPRING_DETAILS,
                    "A disclosure setting is unresolved, unsupported, or dependent on runtime authorization.", location(uncertain, evidence)));
            return;
        }
        if ("never".equals(showSetting(details)) && "never".equals(showSetting(components))) {
            output.add(finding(Rule.SPRING_DETAILS, FindingStatus.PASS,
                    "Both health detail and component disclosure are explicitly disabled.", location(details, evidence)));
            return;
        }
        output.add(notChecked(Rule.SPRING_DETAILS,
                "Health detail and component disclosure are not both explicitly configured; framework defaults are not assumed.",
                details == null ? evidence : location(details, evidence)));
    }

    private void springShutdown(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var shutdown = setting(settings, "server.shutdown");
        var timeout = setting(settings, "spring.lifecycle.timeout-per-shutdown-phase");
        String mode = literal(shutdown);
        if (shutdown == null) {
            output.add(notChecked(Rule.SPRING_SHUTDOWN,
                    "No explicit graceful shutdown mode was configured.", evidence));
            return;
        }
        if (mode == null) {
            output.add(notChecked(Rule.SPRING_SHUTDOWN,
                    "The configured shutdown mode is unresolved or unsupported.", location(shutdown, evidence)));
            return;
        }
        if ("immediate".equals(mode)) {
            output.add(finding(Rule.SPRING_SHUTDOWN, FindingStatus.WARNING,
                    "Immediate shutdown is explicitly configured instead of graceful shutdown.", location(shutdown, evidence)));
            return;
        }
        if (!"graceful".equals(mode)) {
            output.add(notChecked(Rule.SPRING_SHUTDOWN,
                    "The configured shutdown mode is not a supported graceful mode.", location(shutdown, evidence)));
            return;
        }
        if (timeout == null) {
            output.add(notChecked(Rule.SPRING_SHUTDOWN,
                    "Graceful shutdown is configured but no explicit shutdown timeout was supplied.", location(shutdown, evidence)));
            return;
        }
        if (literal(timeout) == null) {
            output.add(notChecked(Rule.SPRING_SHUTDOWN,
                    "The configured graceful shutdown timeout is unresolved or unsupported.", location(timeout, evidence)));
            return;
        }
        if (!validShutdownDuration(timeout.text().strip())) {
            output.add(finding(Rule.SPRING_SHUTDOWN, FindingStatus.WARNING,
                    "The graceful shutdown timeout is invalid, zero, or unreasonably large.", location(timeout, evidence)));
            return;
        }
        output.add(finding(Rule.SPRING_SHUTDOWN, FindingStatus.PASS,
                "Graceful shutdown and a positive, bounded shutdown timeout are explicitly configured.", location(timeout, evidence)));
    }

    private void analyzeCompose(ProjectContext context, Output output) {
        List<ProjectFile> files = context.files().stream()
                .filter(file -> file.type() == ProjectFileType.COMPOSE && file.textContent())
                .toList();
        if (files.isEmpty()) {
            output.add(coverage("HEALTH_RELIABILITY.COMPOSE.NOT_CHECKED", "Compose Reliability Configuration",
                    "No supported Docker Compose file was uploaded.", null));
            return;
        }
        for (ProjectFile file : files) {
            if (output.limited) {
                return;
            }
            ComposeAnalysisService.HealthReliabilityView view;
            try {
                view = composeAnalysisService.readHealthReliability(file.content());
            } catch (RuntimeException ex) {
                output.file(file.path(), FileAnalysisStatus.PARSE_ERROR);
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Compose Reliability Parsing",
                        "The Compose file could not be analyzed for reliability settings.", new Location(file.path(), null)));
                continue;
            }
            if (view.limited()) {
                output.file(file.path(), FileAnalysisStatus.NOT_ANALYZED);
                output.add(coverage("HEALTH_RELIABILITY.LIMIT", "Compose Reliability Limit",
                        "A Compose reliability analysis limit was reached; coverage is incomplete.", new Location(file.path(), null)));
                continue;
            }
            if (!view.readable()) {
                output.file(file.path(), FileAnalysisStatus.PARSE_ERROR);
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Compose Reliability Parsing",
                        view.incomplete() ? "The Compose structure is incomplete or ambiguous for reliability analysis."
                                : "The Compose file could not be parsed for reliability analysis.",
                        new Location(file.path(), null)));
                continue;
            }
            if (view.services().isEmpty()) {
                output.file(file.path(), FileAnalysisStatus.ANALYZED);
                output.add(coverage("HEALTH_RELIABILITY.COMPOSE.NOT_CHECKED", "Compose Services",
                        "The Compose file does not declare analyzable services.", new Location(file.path(), null)));
                continue;
            }
            for (ComposeAnalysisService.ServiceReliability service : view.services()) {
                composeHealthcheck(file, service, output);
                for (ComposeAnalysisService.DependencyReliability dependency : service.dependencies()) {
                    if (output.limited) {
                        break;
                    }
                    composeDependency(file, dependency, output);
                }
                if (output.limited) {
                    break;
                }
                composeResources(file, service, output);
                if (output.limited) {
                    break;
                }
            }
            output.file(file.path(), output.limited ? FileAnalysisStatus.NOT_ANALYZED : FileAnalysisStatus.ANALYZED);
        }
    }

    private void composeHealthcheck(ProjectFile file, ComposeAnalysisService.ServiceReliability service, Output output) {
        ComposeAnalysisService.HealthcheckReliability healthcheck = service.healthcheck();
        Location location = new Location(file.path(), healthcheck.line());
        if (healthcheck.state() == ComposeAnalysisService.HealthcheckState.MISSING
                || healthcheck.state() == ComposeAnalysisService.HealthcheckState.DISABLED) {
            output.add(notChecked(Rule.COMPOSE_HEALTHCHECK,
                    "No usable explicit Compose healthcheck is declared for this service; healthcheck presence is covered separately.",
                    location, service.serviceIdentifier()));
            return;
        }
        if (healthcheck.state() != ComposeAnalysisService.HealthcheckState.USABLE) {
            output.add(notChecked(Rule.COMPOSE_HEALTHCHECK,
                    "The Compose healthcheck declaration is unresolved or unsupported for timing analysis.",
                    location, service.serviceIdentifier()));
            return;
        }
        output.add(timing(Rule.COMPOSE_HEALTHCHECK, healthcheck.options(), location, service.serviceIdentifier()));
    }

    private void composeDependency(ProjectFile file, ComposeAnalysisService.DependencyReliability dependency, Output output) {
        Location location = new Location(file.path(), dependency.line());
        if (dependency.malformed()) {
            output.add(notChecked(Rule.COMPOSE_DEPENDENCY,
                    "A Compose dependency declaration is malformed or unsupported.", location, dependency.target()));
            return;
        }
        String condition = dependency.condition();
        if (!"service_healthy".equals(condition)) {
            boolean nonHealth = condition == null || condition.equals("service_started")
                    || condition.equals("service_completed_successfully");
            output.add(notChecked(Rule.COMPOSE_DEPENDENCY, nonHealth
                    ? "The Compose dependency does not declare a health-based startup condition."
                    : "A Compose dependency condition is unsupported or unresolved.", location, dependency.target()));
            return;
        }
        output.add(switch (dependency.targetHealth()) {
            case ABSENT -> notChecked(Rule.COMPOSE_DEPENDENCY,
                    "The health-based dependency target is not declared in the supplied Compose file.", location, dependency.target());
            case UNKNOWN -> notChecked(Rule.COMPOSE_DEPENDENCY,
                    "The health-based dependency's target healthcheck is malformed or unresolved.", location, dependency.target());
            case MISSING, DISABLED -> finding(Rule.COMPOSE_DEPENDENCY, FindingStatus.WARNING,
                    "A dependency waits for service health but the target lacks an enabled explicit healthcheck.", location, dependency.target());
            case USABLE -> finding(Rule.COMPOSE_DEPENDENCY, FindingStatus.PASS,
                    "A health-based dependency targets a service with a usable explicit healthcheck declaration.", location, dependency.target());
        });
    }

    private void composeResources(ProjectFile file, ComposeAnalysisService.ServiceReliability service, Output output) {
        ComposeAnalysisService.ResourceReliability resource = service.resources();
        Location location = new Location(file.path(), resource.line());
        Map<String, String> limits = resource.limits();
        if (resource.malformed() || unresolvedValues(limits)) {
            output.add(notChecked(Rule.COMPOSE_RESOURCES,
                    "Compose resource constraints are malformed or unresolved.", location, service.serviceIdentifier()));
            return;
        }
        if (limits.isEmpty()) {
            output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.WARNING,
                    "No explicit Compose CPU, memory, or PID limit is configured for this service.",
                    location, service.serviceIdentifier()));
            return;
        }
        for (Resource kind : Resource.values()) {
            String serviceValue = limits.get("service." + kind.serviceKey);
            String deployValue = limits.get("deploy." + kind.deployKey);
            var serviceLimit = kind.normalize(serviceValue);
            var deployLimit = kind.normalize(deployValue);
            if ((serviceValue != null && serviceLimit == null) || (deployValue != null && deployLimit == null)) {
                output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.WARNING,
                        "A Compose CPU, memory, or PID limit is invalid or outside the supported bounds.", location, service.serviceIdentifier()));
                return;
            }
            if (serviceLimit != null && deployLimit != null && serviceLimit.compareTo(deployLimit) != 0) {
                output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.WARNING,
                        "A service-level resource limit disagrees with its deploy limit.", location, service.serviceIdentifier()));
                return;
            }
        }
        output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.PASS,
                "At least one explicit Compose CPU, memory, or PID limit is configured with a supported value.",
                location, service.serviceIdentifier()));
    }

    private void analyzeDockerfiles(ProjectContext context, Output output) {
        List<ProjectFile> files = context.files().stream()
                .filter(file -> file.type() == ProjectFileType.DOCKERFILE && file.textContent())
                .toList();
        if (files.isEmpty()) {
            output.add(coverage("HEALTH_RELIABILITY.DOCKERFILE.NOT_CHECKED", "Dockerfile Healthcheck Configuration",
                    "No supported Dockerfile was uploaded.", null));
            return;
        }
        for (ProjectFile file : files) {
            if (output.limited) {
                return;
            }
            DockerfileAnalysisService.HealthcheckOptions options;
            try {
                options = dockerfileAnalysisService.readHealthcheckOptions(file.content());
            } catch (RuntimeException ex) {
                output.file(file.path(), FileAnalysisStatus.PARSE_ERROR);
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Dockerfile Healthcheck Parsing",
                        "The Dockerfile could not be analyzed for healthcheck options.", new Location(file.path(), null)));
                continue;
            }
            Location location = new Location(file.path(), options.line());
            if (options.limited()) {
                output.file(file.path(), FileAnalysisStatus.NOT_ANALYZED);
                output.add(coverage("HEALTH_RELIABILITY.LIMIT", "Dockerfile Healthcheck Limit",
                        "A Dockerfile healthcheck analysis limit was reached; coverage is incomplete.", location));
                continue;
            }
            if (!options.readable()) {
                output.file(file.path(), FileAnalysisStatus.PARSE_ERROR);
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Dockerfile Healthcheck Parsing",
                        "The Dockerfile healthcheck options could not be parsed completely.", location));
                continue;
            }
            Finding result = !options.declared() ? notChecked(Rule.DOCKER_HEALTHCHECK,
                    "No explicit HEALTHCHECK instruction was supplied; absence is covered separately.", location)
                    : options.disabled() ? notChecked(Rule.DOCKER_HEALTHCHECK,
                            "The Dockerfile explicitly disables healthchecks; timing is not applicable.", location)
                    : !options.hasTest() ? notChecked(Rule.DOCKER_HEALTHCHECK,
                            "The Dockerfile HEALTHCHECK instruction has no analyzable test command.", location)
                    : timing(Rule.DOCKER_HEALTHCHECK, options.options(), location, null);
            output.add(result);
            output.file(file.path(), output.limited ? FileAnalysisStatus.NOT_ANALYZED : FileAnalysisStatus.ANALYZED);
        }
    }

    private Finding timing(Rule rule, Map<String, String> options, Location location, String serviceIdentifier) {
        if (unresolvedValues(options)) {
            return notChecked(rule, "A healthcheck timing value is unresolved or has an unsupported structure.", location, serviceIdentifier);
        }
        Long interval = containerDurationNanos(options.get("interval"));
        Long timeout = containerDurationNanos(options.get("timeout"));
        Long startPeriod = containerDurationNanos(options.get("start_period"));
        Long startInterval = containerDurationNanos(options.get("start_interval"));
        Integer retries = integer(options.get("retries"));
        boolean invalid = (options.containsKey("interval") && (interval == null || interval <= 0))
                || (options.containsKey("timeout") && (timeout == null || timeout <= 0))
                || (options.containsKey("start_period") && (startPeriod == null || startPeriod < 0))
                || (options.containsKey("start_interval") && (startInterval == null || startInterval <= 0))
                || (options.containsKey("retries") && (retries == null || retries < 1 || retries > 1000))
                || (interval != null && timeout != null && timeout >= interval);
        if (invalid) {
            return finding(rule, FindingStatus.WARNING,
                    "A healthcheck duration, retry count, or timing relationship is invalid.", location, serviceIdentifier);
        }
        if (interval != null && timeout != null) {
            return finding(rule, FindingStatus.PASS,
                    "The explicit healthcheck interval and timeout are consistent; supplied optional values are valid.", location, serviceIdentifier);
        }
        return notChecked(rule, "Healthcheck interval or timeout is missing; runtime defaults are not assumed.", location, serviceIdentifier);
    }

    private static boolean unresolvedValues(Map<String, String> values) {
        return values.values().stream().anyMatch(value -> value == null || ComposeAnalysisService.hasInterpolation(value));
    }

    private static Set<String> endpointNames(SpringConfigParser.Setting setting) {
        if (!setting.known()) {
            return null;
        }
        Set<String> names = new LinkedHashSet<>();
        for (String text : setting.values()) {
            for (String item : setting.scalar() ? text.split(",", -1) : new String[]{text}) {
                String name = item.strip().toLowerCase(Locale.ROOT);
                if (name.isEmpty()) {
                    continue;
                }
                if ((!name.equals("*") && !ENDPOINT.matcher(name).matches()) || names.size() >= 128) {
                    return null;
                }
                names.add(name);
            }
        }
        return names;
    }

    private static Indicators indicators(SpringConfigParser.Setting setting) {
        if (setting == null) {
            return Indicators.MISSING;
        }
        if (!setting.known()) {
            return Indicators.UNKNOWN;
        }
        int count = 0;
        for (String text : setting.values()) {
            for (String item : setting.scalar() ? text.split(",", -1) : new String[]{text}) {
                String indicator = item.strip();
                if (!indicator.isEmpty() && (++count > 128 || !INDICATOR.matcher(indicator).matches())) {
                    return Indicators.UNKNOWN;
                }
            }
        }
        return count == 0 ? Indicators.EMPTY : Indicators.PRESENT;
    }

    private enum Indicators { MISSING, EMPTY, UNKNOWN, PRESENT }

    private static String showSetting(SpringConfigParser.Setting setting) {
        String value = literal(setting);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "never", "always", "when-authorized", "when_authorized" ->
                    "when_authorized".equals(value) ? "when-authorized" : value;
            default -> null;
        };
    }

    private static boolean invalidBoolean(SpringConfigParser.Setting setting) {
        return setting != null && bool(setting) == null;
    }

    private static boolean invalidAccess(SpringConfigParser.Setting setting) {
        return setting != null && access(setting) == null;
    }

    private static boolean invalidPort(SpringConfigParser.Setting setting) {
        if (setting == null) {
            return false;
        }
        String value = literal(setting);
        return value == null || !(value.equals("-1") || value.length() <= 5 && value.matches("[0-9]+")
                && Integer.parseInt(value) <= 65535);
    }

    private static String access(SpringConfigParser.Setting setting) {
        String value = literal(setting);
        return value != null && Set.of("none", "read-only", "unrestricted").contains(value) ? value : null;
    }

    private static BigDecimal memoryBytes(String value) {
        Matcher matcher = MEMORY.matcher(value.strip().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            return null;
        }
        String unit = matcher.group(2);
        int exponent = unit == null ? 0 : "bkmgt".indexOf(unit.charAt(0));
        return new BigDecimal(matcher.group(1)).multiply(BigDecimal.valueOf(1L << (10 * exponent)));
    }

    private enum Resource {
        CPU("cpus", "cpus"), MEMORY("mem_limit", "memory"), PIDS("pids_limit", "pids");

        private final String serviceKey;
        private final String deployKey;

        Resource(String serviceKey, String deployKey) {
            this.serviceKey = serviceKey;
            this.deployKey = deployKey;
        }

        BigDecimal normalize(String value) {
            if (value == null || value.length() > MAX_QUANTITY_LENGTH) {
                return null;
            }
            try {
                return switch (this) {
                    case CPU -> {
                        var cpus = new BigDecimal(value.strip());
                        yield cpus.signum() > 0 && cpus.compareTo(BigDecimal.valueOf(1024)) <= 0 ? cpus : null;
                    }
                    case MEMORY -> {
                        var bytes = memoryBytes(value);
                        yield bytes != null && bytes.longValueExact() > 0 ? bytes : null;
                    }
                    case PIDS -> {
                        int pids = Integer.parseInt(value.strip());
                        yield pids >= 1 && pids <= 1_000_000 ? BigDecimal.valueOf(pids) : null;
                    }
                };
            } catch (NumberFormatException | ArithmeticException ex) {
                return null;
            }
        }
    }

    private static Integer integer(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean validShutdownDuration(String value) {
        try {
            var duration = DurationStyle.detectAndParse(value, ChronoUnit.MILLIS);
            return !duration.isNegative() && !duration.isZero() && duration.compareTo(MAX_DURATION) <= 0;
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return false;
        }
    }

    private static Long containerDurationNanos(String value) {
        if (value == null || value.length() > MAX_QUANTITY_LENGTH) {
            return null;
        }
        String text = value.strip();
        if (text.startsWith("+")) {
            text = text.substring(1);
        }
        if (text.equals("0")) {
            return 0L;
        }
        if (text.isEmpty()) {
            return null;
        }
        Matcher matcher = DURATION_PART.matcher(text);
        long total = 0;
        int end = 0;
        while (end < text.length()) {
            if (!matcher.region(end, text.length()).lookingAt()) {
                return null;
            }
            long nanosPerUnit = switch (matcher.group(2)) {
                case "h" -> 3_600_000_000_000L;
                case "m" -> 60_000_000_000L;
                case "s" -> 1_000_000_000L;
                case "ms" -> 1_000_000L;
                case "us", "µs", "μs" -> 1_000L;
                default -> 1L; // ns
            };
            var nanos = new BigDecimal(matcher.group(1)).multiply(BigDecimal.valueOf(nanosPerUnit));
            if (nanos.compareTo(BigDecimal.valueOf(MAX_DURATION_NANOS - total)) > 0) {
                return null;
            }
            try {
                total += nanos.longValueExact();
            } catch (ArithmeticException ex) { // Do not round sub-nanosecond values across a boundary.
                return null;
            }
            end = matcher.end();
        }
        return total;
    }

    private static String literal(SpringConfigParser.Setting setting) {
        String text = setting == null ? null : setting.text();
        return text == null ? null : text.strip().toLowerCase(Locale.ROOT);
    }

    private static Boolean bool(SpringConfigParser.Setting setting) {
        String value = literal(setting);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "true", "yes", "on", "1" -> true;
            case "false", "no", "off", "0" -> false;
            default -> null;
        };
    }

    private static Location location(SpringConfigParser.Setting setting, Location fallback) {
        return setting == null ? fallback : new Location(setting.path(), setting.line());
    }

    private static void uncheckedSpring(Output output, String explanation, Location location) {
        output.add(notChecked(Rule.SPRING_ENDPOINT, explanation, location));
        output.add(notChecked(Rule.SPRING_PROBES, explanation, location));
        output.add(notChecked(Rule.SPRING_DETAILS, explanation, location));
        output.add(notChecked(Rule.SPRING_SHUTDOWN, explanation, location));
    }

    private static Finding finding(Rule rule, String status, String explanation, Location location) {
        return finding(rule, status, explanation, location, null);
    }

    private static Finding finding(Rule rule, String status, String explanation, Location location, String serviceIdentifier) {
        String severity = switch (status) {
            case FindingStatus.FAIL -> FindingSeverity.HIGH;
            case FindingStatus.WARNING -> FindingSeverity.MEDIUM;
            case FindingStatus.NOT_CHECKED -> FindingSeverity.LOW;
            default -> FindingSeverity.INFO;
        };
        String action = FindingStatus.PASS.equals(status)
                ? "No change is required for the evaluated setting."
                : rule.action;
        Finding finding = new Finding(rule.id, "HEALTH_RELIABILITY", rule.title, status, severity, explanation,
                action, action, location.path(), location.line(), rule.evidence, LIMITATIONS);
        finding.setServiceIdentifier(serviceIdentifier);
        return finding;
    }

    private static Finding notChecked(Rule rule, String explanation, Location location) {
        return notChecked(rule, explanation, location, null);
    }

    private static Finding notChecked(Rule rule, String explanation, Location location, String serviceIdentifier) {
        return finding(rule, FindingStatus.NOT_CHECKED, explanation, location, serviceIdentifier);
    }

    private static Finding coverage(String id, String title, String explanation, Location location) {
        String action = "Supply supported, unambiguous text configuration within the analysis limits.";
        return new Finding(id, "HEALTH_RELIABILITY", title, FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                explanation, action, action, location == null ? null : location.path(),
                location == null ? null : location.line(), null, LIMITATIONS);
    }

    private static final class Output {
        private final List<Finding> findings = new ArrayList<>();
        private final List<ProjectAnalyzerFileResult> files = new ArrayList<>();
        private boolean limited;

        void file(String path, FileAnalysisStatus status) {
            files.add(new ProjectAnalyzerFileResult(path, status));
        }

        void add(Finding finding) {
            if (findings.size() < MAX_FINDINGS - 1) {
                findings.add(finding);
            } else {
                limited = true;
            }
        }

        ProjectAnalyzer.Evaluation finish() {
            if (limited) {
                findings.add(coverage("HEALTH_RELIABILITY.LIMIT", "Health and Reliability Finding Limit",
                        "More findings were available than the response allows; coverage is incomplete.", null));
            }
            return new ProjectAnalyzer.Evaluation(List.copyOf(findings), List.copyOf(files));
        }
    }

    private enum Rule {
        SPRING_ENDPOINT("HEALTH-001", "Health Endpoint Exposure",
                "Expose only the required health endpoints and keep management access explicit.",
                "spring-setting (value withheld)"),
        SPRING_PROBES("HEALTH-002", "Readiness and Liveness Probes",
                "Configure explicit readiness and liveness probe support for the deployment platform.",
                "spring-setting (value withheld)"),
        SPRING_DETAILS("HEALTH-003", "Health Detail Disclosure",
                "Avoid unconditional health detail or component disclosure.",
                "spring-setting (value withheld)"),
        SPRING_SHUTDOWN("HEALTH-004", "Graceful Shutdown",
                "Configure graceful shutdown with a positive, bounded shutdown timeout.",
                "spring-setting (value withheld)"),
        COMPOSE_HEALTHCHECK("RELIABILITY-001", "Compose Healthcheck Timing",
                "Configure valid healthcheck intervals, timeouts, and retries.",
                "compose-health-setting (value withheld)"),
        COMPOSE_DEPENDENCY("RELIABILITY-002", "Health-Based Startup Dependencies",
                "Use health-based dependencies only when the target service has a usable healthcheck.",
                "compose-health-setting (value withheld)"),
        COMPOSE_RESOURCES("RELIABILITY-003", "Container Resource Constraints",
                "Configure valid CPU, memory, or PID limits for containerized services.",
                "compose-health-setting (value withheld)"),
        DOCKER_HEALTHCHECK("RELIABILITY-001", "Dockerfile Healthcheck Timing",
                "Configure valid Dockerfile healthcheck intervals, timeouts, and retries.",
                "dockerfile-healthcheck (value withheld)");

        private final String id;
        private final String title;
        private final String action;
        private final String evidence;

        Rule(String id, String title, String action, String evidence) {
            this.id = id;
            this.title = title;
            this.action = action;
            this.evidence = evidence;
        }
    }
}
