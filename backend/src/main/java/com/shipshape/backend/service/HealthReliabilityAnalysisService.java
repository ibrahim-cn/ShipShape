package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.shipshape.backend.service.SpringConfigParser.key;

@Service
public class HealthReliabilityAnalysisService {
    private static final int MAX_PROJECT_SETTINGS = 6_000;
    private static final int MAX_PROJECT_DOCUMENTS = 128;
    private static final int MAX_FINDINGS = 240;
    private static final Duration MAX_DURATION = Duration.ofDays(7);
    private static final long MAX_DURATION_NANOS = MAX_DURATION.toNanos();
    private static final Set<String> PRODUCTION = Set.of("prod", "production");
    private static final Pattern SIMPLE_PROFILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern ENDPOINT = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    // Seven days in nanoseconds fits in 15 digits.
    private static final Pattern DURATION_PART = Pattern.compile("([0-9]{1,15})(ms|us|ns|s|m|h)");
    private static final Pattern MEMORY = Pattern.compile("([0-9]{1,12})(?:\\.[0-9]{1,6})?([kmgt]i?b?)?");
    private static final Set<String> HEALTH_ENDPOINTS = Set.of(
            "health", "liveness", "readiness", "healthz", "livez", "readyz"
    );
    private static final Set<String> LOADER_KEYS = Set.of(
            key("spring.config.import"), key("spring.config.location"),
            key("spring.config.additional-location"), key("spring.config.name"),
            key("spring.profiles.include"), key("spring.profiles.group")
    );
    private static final String ACTIVE = "spring.profiles.active";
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
        Output output = new Output();
        analyzeSpring(context, output);
        analyzeCompose(context, output);
        analyzeDockerfiles(context, output);
        return output.finish();
    }

    private void analyzeSpring(ProjectContext context, Output output) {
        List<ProjectFile> files = context.files().stream()
                .filter(SpringConfigParser::supports)
                .toList();
        if (files.isEmpty()) {
            output.add(coverage("HEALTH_RELIABILITY.SPRING.NOT_CHECKED", "Spring Health Configuration",
                    "No supported Spring Boot application configuration was uploaded.", null));
            return;
        }

        Map<String, List<ConfigFile>> scopes = new LinkedHashMap<>();
        int settings = 0;
        int documents = 0;
        for (ProjectFile file : files) {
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
                output.add(coverage("HEALTH_RELIABILITY.INPUT.NOT_CHECKED", "Spring Health Configuration Input",
                        "An uploaded application configuration was not readable text.", new Location(file.path(), null)));
            } else if (!result.usable()) {
                boolean limited = result.problem() == SpringConfigParser.Problem.LIMIT;
                output.add(coverage(limited ? "HEALTH_RELIABILITY.LIMIT" : "HEALTH_RELIABILITY.PARSE_ERROR",
                        limited ? "Spring Health Configuration Limit" : "Spring Health Configuration Parsing",
                        limited ? "A Spring configuration analysis limit was reached. No partial settings are used."
                                : "The uploaded configuration could not be parsed completely. No partial settings are used.",
                        new Location(file.path(), result.line())));
            }
            String directory = file.path().substring(0, Math.max(0, file.path().lastIndexOf('/')));
            scopes.computeIfAbsent(directory, ignored -> new ArrayList<>())
                    .add(new ConfigFile(new Location(file.path(), null), SpringConfigParser.filenameProfile(file.path()), result));
        }

        for (List<ConfigFile> scope : scopes.values()) {
            if (output.limited) {
                break;
            }
            analyzeSpringScope(scope, output);
        }
    }

    private void analyzeSpringScope(List<ConfigFile> files, Output output) {
        Location evidence = files.get(0).location();
        for (ConfigFile file : files) {
            if (!file.usable()) {
                uncheckedSpring(output, "A relevant Spring configuration file could not be parsed completely.", file.location());
                return;
            }
        }

        Set<String> profiles = new LinkedHashSet<>();
        SpringConfigParser.Setting active = null;
        for (ConfigFile file : files) {
            if (file.profile() != null) {
                profiles.add(file.profile());
                continue;
            }
            for (SpringConfigParser.Document document : file.result().documents()) {
                Activation activation = activation(document.items());
                if (activation.source() != null) {
                    if (activation.profile() == null) {
                        uncheckedSpring(output, "A relevant configuration document has unresolved or unsupported profile activation.",
                                location(activation.source(), file.location()));
                        return;
                    }
                    profiles.add(activation.profile());
                } else {
                    SpringConfigParser.Setting declared = setting(document.items(), ACTIVE);
                    if (declared != null) {
                        active = active == null ? declared : active.agreeOrUnresolved(declared);
                    }
                }
            }
        }
        if (active != null) {
            String profile = simpleProfile(active);
            if (profile == null) {
                uncheckedSpring(output, "The configured active profile is unresolved, conflicting, or unsupported.", location(active, evidence));
                return;
            }
            profiles.add(profile);
        }
        boolean production = profiles.stream().anyMatch(PRODUCTION::contains);
        if (!production) {
            uncheckedSpring(output, "No explicit supported production profile was established in this configuration directory.", evidence);
            return;
        }

        Map<String, SpringConfigParser.Setting> base = new LinkedHashMap<>();
        Map<String, SpringConfigParser.Setting> overlay = new LinkedHashMap<>();
        for (ConfigFile file : files) {
            if (file.profile() != null && !PRODUCTION.contains(file.profile())) {
                continue;
            }
            Map<String, SpringConfigParser.Setting> fileSettings = new LinkedHashMap<>();
            for (SpringConfigParser.Document document : file.result().documents()) {
                Activation activation = activation(document.items());
                if (activation.source() != null) {
                    if (activation.profile() == null || !PRODUCTION.contains(activation.profile())) {
                        continue;
                    }
                }
                if (unsafeLoader(document.items())) {
                    uncheckedSpring(output, "An external import or loading directive could affect the health configuration.", file.location());
                    return;
                }
                fileSettings.putAll(document.items());
            }
            Map<String, SpringConfigParser.Setting> bucket = file.profile() == null ? base : overlay;
            fileSettings.forEach((name, value) -> bucket.merge(name, value, SpringConfigParser.Setting::agreeOrUnresolved));
        }
        base.putAll(overlay);
        if (base.isEmpty()) {
            uncheckedSpring(output, "No applicable settings were available for the supplied production profile.", evidence);
            return;
        }

        springEndpoint(base, evidence, output);
        springProbes(base, evidence, output);
        springDetails(base, evidence, output);
        springShutdown(base, evidence, output);
    }

    private void springEndpoint(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var include = setting(settings, "management.endpoints.web.exposure.include");
        var exclude = setting(settings, "management.endpoints.web.exposure.exclude");
        var healthEnabled = setting(settings, "management.endpoint.health.enabled");
        var healthAccess = setting(settings, "management.endpoint.health.access");
        var defaultAccess = setting(settings, "management.endpoints.access.default");
        var maximumAccess = setting(settings, "management.endpoints.access.max-permitted");
        var port = setting(settings, "management.server.port");

        if (invalidBoolean(healthEnabled) || invalidAccess(healthAccess) || invalidAccess(defaultAccess)
                || invalidAccess(maximumAccess) || invalidPort(port)) {
            var source = invalidBoolean(healthEnabled) ? healthEnabled : invalidAccess(healthAccess) ? healthAccess
                    : invalidAccess(defaultAccess) ? defaultAccess : invalidAccess(maximumAccess) ? maximumAccess : port;
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "The health endpoint enablement, access, or management port setting is unresolved or unsupported.",
                    location(source, evidence)));
            return;
        }
        if (Boolean.FALSE.equals(bool(healthEnabled))) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The Actuator health endpoint is explicitly disabled.", location(healthEnabled, evidence)));
            return;
        }
        if ("-1".equals(literal(port)) || "none".equals(access(healthAccess))
                || "none".equals(access(defaultAccess)) || "none".equals(access(maximumAccess))) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "Management HTTP exposure or health endpoint access is explicitly disabled.", location(port, evidence)));
            return;
        }

        Set<String> excluded = exclude == null ? Set.of() : endpointNames(exclude);
        if (include == null) {
            if (excluded != null && (excluded.contains("*") || excluded.containsAll(HEALTH_ENDPOINTS))) {
                output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                        "The supplied settings explicitly exclude all supported health endpoints from web exposure.",
                        location(exclude, evidence)));
            } else {
                output.add(notChecked(Rule.SPRING_ENDPOINT,
                        "No explicit management web exposure include setting was available; framework defaults are not assumed.",
                        evidence));
            }
            return;
        }
        Set<String> included = endpointNames(include);
        if (included == null || excluded == null) {
            var source = included == null ? include : exclude;
            output.add(notChecked(Rule.SPRING_ENDPOINT,
                    "A management web exposure setting is unresolved or unsupported.", location(source, evidence)));
            return;
        }
        if (included.isEmpty()) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The supplied settings explicitly expose no management web endpoints.", location(include, evidence)));
            return;
        }
        if (excluded.contains("*")) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The supplied settings explicitly exclude all management web endpoints.", location(exclude, evidence)));
            return;
        }
        Set<String> exposed = new LinkedHashSet<>(included);
        if (exposed.contains("*")) {
            exposed = new LinkedHashSet<>(HEALTH_ENDPOINTS);
        }
        exposed.removeAll(excluded);
        if (exposed.stream().noneMatch(HEALTH_ENDPOINTS::contains)) {
            output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.WARNING,
                    "The supplied settings do not expose a supported health endpoint.", location(include, evidence)));
            return;
        }
        output.add(finding(Rule.SPRING_ENDPOINT, FindingStatus.PASS,
                "A supported health endpoint is explicitly included in management web exposure.", location(include, evidence)));
    }

    private void springProbes(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var enabled = setting(settings, "management.endpoint.health.probes.enabled");
        var additionalPaths = setting(settings, "management.endpoint.health.probes.add-additional-paths");
        var readiness = setting(settings, "management.endpoint.health.group.readiness.include");
        var liveness = setting(settings, "management.endpoint.health.group.liveness.include");
        var livenessState = setting(settings, "management.health.livenessstate.enabled");
        var readinessState = setting(settings, "management.health.readinessstate.enabled");

        if (invalidBoolean(enabled) || invalidBoolean(additionalPaths) || invalidBoolean(livenessState) || invalidBoolean(readinessState)
                || invalidIndicatorList(readiness) || invalidIndicatorList(liveness)) {
            var source = invalidBoolean(enabled) ? enabled : invalidBoolean(additionalPaths) ? additionalPaths
                    : invalidBoolean(livenessState) ? livenessState : invalidBoolean(readinessState) ? readinessState
                    : invalidIndicatorList(readiness) ? readiness : liveness;
            output.add(notChecked(Rule.SPRING_PROBES,
                    "A readiness or liveness probe setting is unresolved or unsupported.", location(source, evidence)));
            return;
        }
        if (Boolean.FALSE.equals(bool(enabled))
                || Boolean.FALSE.equals(bool(livenessState)) || Boolean.FALSE.equals(bool(readinessState))) {
            var source = Boolean.FALSE.equals(bool(enabled)) ? enabled
                    : Boolean.FALSE.equals(bool(livenessState)) ? livenessState : readinessState;
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.WARNING,
                    "Readiness or liveness probes are explicitly disabled.", location(source, evidence)));
            return;
        }
        if (emptyIndicators(readiness) || emptyIndicators(liveness)) {
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.WARNING,
                    "An explicit readiness or liveness probe group has no indicators.", location(readiness, evidence)));
            return;
        }
        if (Boolean.TRUE.equals(bool(enabled))) {
            output.add(finding(Rule.SPRING_PROBES, FindingStatus.PASS,
                    "Readiness and liveness probe support is explicitly enabled.", location(enabled, evidence)));
            return;
        }
        if (readiness != null && liveness != null) {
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
        var roles = setting(settings, "management.endpoint.health.roles");
        String detailValue = showSetting(details);
        String componentValue = showSetting(components);
        if ((details != null && detailValue == null) || (components != null && componentValue == null)
                || (roles != null && !roles.known())) {
            var source = details != null && detailValue == null ? details
                    : components != null && componentValue == null ? components : roles;
            output.add(notChecked(Rule.SPRING_DETAILS,
                    "A health detail or component disclosure setting is unresolved or unsupported.", location(source, evidence)));
            return;
        }
        if ("always".equals(detailValue) || "always".equals(componentValue)) {
            output.add(finding(Rule.SPRING_DETAILS, FindingStatus.WARNING,
                    "Health details or components are configured for unconditional disclosure.",
                    location("always".equals(detailValue) ? details : components, evidence)));
            return;
        }
        if ("when-authorized".equals(detailValue) || "when-authorized".equals(componentValue)) {
            output.add(notChecked(Rule.SPRING_DETAILS,
                    "Health detail disclosure depends on authorization behavior that is not verified statically.",
                    location("when-authorized".equals(detailValue) ? details : components, evidence)));
            return;
        }
        if ("never".equals(detailValue) && "never".equals(componentValue)) {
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
        Long nanos = durationNanos(literal(timeout));
        if (nanos == null || nanos <= 0) {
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
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Compose Reliability Parsing",
                        "The Compose file could not be analyzed for reliability settings.", new Location(file.path(), null)));
                continue;
            }
            if (view.limited()) {
                output.add(coverage("HEALTH_RELIABILITY.LIMIT", "Compose Reliability Limit",
                        "A Compose reliability analysis limit was reached; coverage is incomplete.", new Location(file.path(), null)));
                continue;
            }
            if (!view.readable()) {
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Compose Reliability Parsing",
                        view.incomplete() ? "The Compose structure is incomplete or ambiguous for reliability analysis."
                                : "The Compose file could not be parsed for reliability analysis.",
                        new Location(file.path(), null)));
                continue;
            }
            if (view.services().isEmpty()) {
                output.add(coverage("HEALTH_RELIABILITY.COMPOSE.NOT_CHECKED", "Compose Services",
                        "The Compose file does not declare analyzable services.", new Location(file.path(), null)));
                continue;
            }
            for (ComposeAnalysisService.ServiceReliability service : view.services()) {
                composeHealthcheck(file, service, output);
                for (ComposeAnalysisService.DependencyReliability dependency : service.dependencies()) {
                    composeDependency(file, dependency, output);
                }
                composeResources(file, service, output);
            }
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
        Map<String, String> options = healthcheck.options();
        Long interval = durationNanos(options.get("interval"));
        Long timeout = durationNanos(options.get("timeout"));
        Long startPeriod = durationNanos(options.get("start_period"));
        Long startInterval = durationNanos(options.get("start_interval"));
        Integer retries = integer(options.get("retries"));
        boolean timingOptions = options.containsKey("interval") || options.containsKey("timeout")
                || options.containsKey("start_period") || options.containsKey("start_interval");
        boolean invalid = (options.containsKey("interval") && (interval == null || interval <= 0))
                || (options.containsKey("timeout") && (timeout == null || timeout <= 0))
                || (options.containsKey("start_period") && (startPeriod == null || startPeriod < 0))
                || (options.containsKey("start_interval") && (startInterval == null || startInterval <= 0))
                || (options.containsKey("retries") && (retries == null || retries < 1 || retries > 1000))
                || (interval != null && timeout != null && timeout >= interval)
                || (interval != null && startInterval != null && startInterval < interval);
        if (invalid) {
            output.add(finding(Rule.COMPOSE_HEALTHCHECK, FindingStatus.WARNING,
                    "A Compose healthcheck duration, retry count, or timing relationship is invalid.",
                    location, service.serviceIdentifier()));
            return;
        }
        if (interval != null && timeout != null) {
            output.add(finding(Rule.COMPOSE_HEALTHCHECK, FindingStatus.PASS,
                    "Explicit Compose healthcheck intervals, timeouts, and retries are internally consistent.",
                    location, service.serviceIdentifier()));
            return;
        }
        if (options.containsKey("retries") && !timingOptions) {
            output.add(finding(Rule.COMPOSE_HEALTHCHECK, FindingStatus.PASS,
                    "An explicit Compose healthcheck retry count is configured.", location, service.serviceIdentifier()));
            return;
        }
        output.add(notChecked(Rule.COMPOSE_HEALTHCHECK,
                "Compose healthcheck timing is missing or incomplete; runtime defaults are not assumed.",
                location, service.serviceIdentifier()));
    }

    private void composeDependency(ProjectFile file, ComposeAnalysisService.DependencyReliability dependency, Output output) {
        Location location = new Location(file.path(), dependency.line());
        if (dependency.malformed()) {
            output.add(notChecked(Rule.COMPOSE_DEPENDENCY,
                    "A Compose dependency declaration is malformed or unsupported.", location, dependency.target()));
            return;
        }
        String condition = dependency.condition() == null ? null : dependency.condition().toLowerCase(Locale.ROOT);
        if (condition == null || !"service_healthy".equals(condition)) {
            if (condition == null || Set.of("service_started", "service_completed_successfully").contains(condition)) {
                output.add(finding(Rule.COMPOSE_DEPENDENCY, FindingStatus.PASS,
                        "The evaluated Compose dependency does not declare a health-based startup condition.",
                        location, dependency.target()));
            } else {
                output.add(notChecked(Rule.COMPOSE_DEPENDENCY,
                        "A Compose dependency condition is unsupported or unresolved.", location, dependency.target()));
            }
            return;
        }
        if (dependency.targetHealth() == ComposeAnalysisService.HealthcheckState.ABSENT) {
            output.add(notChecked(Rule.COMPOSE_DEPENDENCY,
                    "The health-based dependency target is not declared in the supplied Compose file.",
                    location, dependency.target()));
            return;
        }
        if (dependency.targetHealth() != ComposeAnalysisService.HealthcheckState.USABLE) {
            output.add(finding(Rule.COMPOSE_DEPENDENCY, FindingStatus.WARNING,
                    "A dependency waits for service health but the target has no usable explicit healthcheck.",
                    location, dependency.target()));
            return;
        }
        output.add(finding(Rule.COMPOSE_DEPENDENCY, FindingStatus.PASS,
                "A health-based dependency targets a service with a usable explicit healthcheck.",
                location, dependency.target()));
    }

    private void composeResources(ProjectFile file, ComposeAnalysisService.ServiceReliability service, Output output) {
        ComposeAnalysisService.ResourceReliability resource = service.resources();
        Location location = new Location(file.path(), resource.line());
        if (resource.malformed()) {
            output.add(notChecked(Rule.COMPOSE_RESOURCES,
                    "Compose resource constraints are malformed or unresolved.", location, service.serviceIdentifier()));
            return;
        }
        Map<String, String> limits = resource.limits();
        if (limits.isEmpty()) {
            output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.WARNING,
                    "No explicit Compose CPU, memory, or PID limit is configured for this service.",
                    location, service.serviceIdentifier()));
            return;
        }
        boolean valid = false;
        boolean invalid = false;
        for (Map.Entry<String, String> limit : limits.entrySet()) {
            boolean current = validLimit(limit.getKey(), limit.getValue());
            valid |= current;
            invalid |= !current;
        }
        if (invalid || !valid) {
            output.add(finding(Rule.COMPOSE_RESOURCES, FindingStatus.WARNING,
                    "A Compose CPU, memory, or PID limit is invalid or unsupported.",
                    location, service.serviceIdentifier()));
            return;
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
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Dockerfile Healthcheck Parsing",
                        "The Dockerfile could not be analyzed for healthcheck options.", new Location(file.path(), null)));
                continue;
            }
            Location location = new Location(file.path(), options.line());
            if (options.limited()) {
                output.add(coverage("HEALTH_RELIABILITY.LIMIT", "Dockerfile Healthcheck Limit",
                        "A Dockerfile healthcheck analysis limit was reached; coverage is incomplete.", location));
                continue;
            }
            if (!options.readable()) {
                output.add(coverage("HEALTH_RELIABILITY.PARSE_ERROR", "Dockerfile Healthcheck Parsing",
                        "The Dockerfile healthcheck options could not be parsed completely.", location));
                continue;
            }
            if (!options.declared()) {
                output.add(notChecked(Rule.DOCKER_HEALTHCHECK,
                        "No explicit HEALTHCHECK instruction was supplied; absence is covered separately.", location));
                continue;
            }
            if (options.disabled()) {
                output.add(notChecked(Rule.DOCKER_HEALTHCHECK,
                        "The Dockerfile explicitly disables healthchecks; timing is not applicable.", location));
                continue;
            }
            if (!options.hasTest()) {
                output.add(notChecked(Rule.DOCKER_HEALTHCHECK,
                        "The Dockerfile HEALTHCHECK instruction has no analyzable test command.", location));
                continue;
            }
            dockerHealthcheck(options, location, output);
        }
    }

    private void dockerHealthcheck(DockerfileAnalysisService.HealthcheckOptions healthcheck, Location location, Output output) {
        Map<String, String> options = healthcheck.options();
        Long interval = durationNanos(options.get("interval"));
        Long timeout = durationNanos(options.get("timeout"));
        Long startPeriod = durationNanos(options.get("start_period"));
        Long startInterval = durationNanos(options.get("start_interval"));
        Integer retries = integer(options.get("retries"));
        boolean timingOptions = options.containsKey("interval") || options.containsKey("timeout")
                || options.containsKey("start_period") || options.containsKey("start_interval");
        boolean invalid = (options.containsKey("interval") && (interval == null || interval <= 0))
                || (options.containsKey("timeout") && (timeout == null || timeout <= 0))
                || (options.containsKey("start_period") && (startPeriod == null || startPeriod < 0))
                || (options.containsKey("start_interval") && (startInterval == null || startInterval <= 0))
                || (options.containsKey("retries") && (retries == null || retries < 1 || retries > 1000))
                || (interval != null && timeout != null && timeout >= interval)
                || (interval != null && startInterval != null && startInterval < interval);
        if (invalid) {
            output.add(finding(Rule.DOCKER_HEALTHCHECK, FindingStatus.WARNING,
                    "A Dockerfile healthcheck duration, retry count, or timing relationship is invalid.", location));
            return;
        }
        if (interval != null && timeout != null) {
            output.add(finding(Rule.DOCKER_HEALTHCHECK, FindingStatus.PASS,
                    "Explicit Dockerfile healthcheck intervals, timeouts, and retries are internally consistent.", location));
            return;
        }
        if (options.containsKey("retries") && !timingOptions) {
            output.add(finding(Rule.DOCKER_HEALTHCHECK, FindingStatus.PASS,
                    "An explicit Dockerfile healthcheck retry count is configured.", location));
            return;
        }
        output.add(notChecked(Rule.DOCKER_HEALTHCHECK,
                "Dockerfile healthcheck timing is missing or incomplete; runtime defaults are not assumed.", location));
    }

    private static SpringConfigParser.Setting setting(Map<String, SpringConfigParser.Setting> settings, String name) {
        String property = key(name);
        String indexedPrefix = property + "[";
        String nestedPrefix = property + ".";
        for (int separator = property.lastIndexOf('.'); separator >= 0; separator = property.lastIndexOf('.', separator - 1)) {
            var ancestor = settings.get(property.substring(0, separator));
            if (ancestor != null) {
                return SpringConfigParser.Setting.unresolvedAt(ancestor.path(), ancestor.line());
            }
        }
        for (var entry : settings.entrySet()) {
            if (entry.getKey().startsWith(indexedPrefix)
                    || (!"spring.profiles".equals(name) && entry.getKey().startsWith(nestedPrefix))) {
                return SpringConfigParser.Setting.unresolvedAt(entry.getValue().path(), entry.getValue().line());
            }
        }
        return settings.get(property);
    }

    private static Activation activation(Map<String, SpringConfigParser.Setting> settings) {
        var modern = setting(settings, "spring.config.activate.on-profile");
        var legacy = setting(settings, "spring.profiles");
        if (modern != null && legacy != null) {
            String profile = simpleProfile(modern);
            return new Activation(profile != null && profile.equals(simpleProfile(legacy)) ? profile : null, modern);
        }
        var source = modern != null ? modern : legacy;
        return new Activation(simpleProfile(source), source);
    }

    private static boolean unsafeLoader(Map<String, SpringConfigParser.Setting> settings) {
        for (String name : settings.keySet()) {
            int indexed = name.indexOf('[');
            String base = indexed < 0 ? name : name.substring(0, indexed);
            if (LOADER_KEYS.stream().anyMatch(loader -> base.equals(loader) || base.startsWith(loader + "."))) {
                return true;
            }
        }
        return false;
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

    private static boolean invalidIndicatorList(SpringConfigParser.Setting setting) {
        return setting != null && !setting.known();
    }

    private static boolean emptyIndicators(SpringConfigParser.Setting setting) {
        return setting != null && setting.known() && setting.values().stream().allMatch(String::isBlank);
    }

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

    private static boolean validLimit(String name, String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        if (name.endsWith("memory") || name.endsWith("mem_limit")) {
            return validMemory(value);
        }
        if (name.endsWith("cpus") || name.endsWith("cpu")) {
            return validCpus(value);
        }
        if (name.endsWith("pids") || name.endsWith("pids_limit")) {
            return validPids(value);
        }
        return false;
    }

    private static boolean validMemory(String value) {
        Matcher matcher = MEMORY.matcher(value.strip().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            return false;
        }
        try {
            return new BigDecimal(matcher.group(1)).signum() > 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean validCpus(String value) {
        try {
            BigDecimal cpus = new BigDecimal(value.strip());
            return cpus.signum() > 0 && cpus.compareTo(BigDecimal.valueOf(1024)) <= 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean validPids(String value) {
        try {
            long pids = Long.parseLong(value.strip());
            return pids >= 1 && pids <= 1_000_000;
        } catch (NumberFormatException ex) {
            return false;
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

    private static Long durationNanos(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip().toLowerCase(Locale.ROOT);
        if (text.startsWith("p")) {
            try {
                Duration duration = Duration.parse(text);
                return duration.isNegative() || duration.compareTo(MAX_DURATION) > 0 ? null : duration.toNanos();
            } catch (DateTimeParseException ex) {
                return null;
            }
        }
        Matcher matcher = DURATION_PART.matcher(text);
        long total = 0;
        int end = 0;
        while (matcher.find()) {
            if (matcher.start() != end) {
                return null;
            }
            long amount = Long.parseLong(matcher.group(1));
            long nanosPerUnit = switch (matcher.group(2)) {
                case "h" -> 3_600_000_000_000L;
                case "m" -> 60_000_000_000L;
                case "s" -> 1_000_000_000L;
                case "ms" -> 1_000_000L;
                case "us" -> 1_000L;
                default -> 1L; // ns
            };
            if (amount > (MAX_DURATION_NANOS - total) / nanosPerUnit) {
                return null;
            }
            total += amount * nanosPerUnit;
            end = matcher.end();
        }
        return end == text.length() ? total : null;
    }

    private static String simpleProfile(SpringConfigParser.Setting setting) {
        String text = setting == null ? null : setting.text();
        return text != null && SIMPLE_PROFILE.matcher(text.strip()).matches() ? text.strip() : null;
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

    private record Location(String path, Integer line) {
    }

    private record ConfigFile(Location location, String profile, SpringConfigParser.Result result) {
        boolean usable() {
            return result != null && result.usable();
        }
    }

    private record Activation(String profile, SpringConfigParser.Setting source) {
    }

    private static final class Output {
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
                findings.add(coverage("HEALTH_RELIABILITY.LIMIT", "Health and Reliability Finding Limit",
                        "More findings were available than the response allows; coverage is incomplete.", null));
            }
            return List.copyOf(findings);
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
