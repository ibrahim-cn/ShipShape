package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.shipshape.backend.service.SpringConfigParser.key;

@Service
public class SpringConfigurationAnalysisService {
    private static final int MAX_PROJECT_SETTINGS = 6_000;
    private static final int MAX_PROJECT_DOCUMENTS = 128;
    private static final int MAX_FINDINGS = 240;
    private static final Set<String> PRODUCTION = Set.of("prod", "production");
    private static final Pattern SIMPLE_PROFILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern ENDPOINT = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Set<String> SENSITIVE_ENDPOINTS = Set.of("env", "configprops", "heapdump", "shutdown", "loggers", "threaddump");
    private static final Set<String> LOADER_KEYS = Set.of(key("spring.config.import"), key("spring.config.location"),
            key("spring.config.additional-location"), key("spring.config.name"), key("spring.profiles.include"),
            key("spring.config.activate.on-cloud-platform"));
    private static final String ACTIVE = "spring.profiles.active";
    private static final List<String> LIMITATIONS = List.of(
            "Only supplied configuration in the same upload directory is considered; runtime profile activation is not verified.",
            "Placeholders, external imports, runtime overrides, and deployment topology are not resolved.",
            "Findings describe static configuration and never include raw setting values."
    );

    private final SpringConfigParser parser = new SpringConfigParser();

    public List<Finding> analyze(ProjectContext context) {
        Map<String, List<ConfigFile>> scopes = new LinkedHashMap<>();
        Output output = new Output();
        int settings = 0;
        int documents = 0;
        for (ProjectFile file : context.files()) {
            if (!SpringConfigParser.supports(file)) {
                continue;
            }
            SpringConfigParser.Result result = file.textContent() ? parser.parse(file.path(), file.content()) : null;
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
                output.add(coverage("SPRING_CONFIG.NOT_CHECKED", "Spring Configuration Input",
                        "An uploaded application configuration was not readable UTF-8 text.", new Location(file.path(), null)));
            } else if (!result.usable()) {
                boolean limited = result.problem() == SpringConfigParser.Problem.LIMIT;
                output.add(coverage(limited ? "SPRING_CONFIG.LIMIT" : "SPRING_CONFIG.PARSE_ERROR", "Spring Configuration Parsing",
                        limited ? "A Spring configuration analysis limit was reached. No partial settings are used."
                                : "The uploaded configuration has malformed or unsupported syntax. No partial settings are used.",
                        new Location(file.path(), result.line())));
            }
            String directory = file.path().substring(0, Math.max(0, file.path().lastIndexOf('/')));
            scopes.computeIfAbsent(directory, ignored -> new ArrayList<>())
                    .add(new ConfigFile(new Location(file.path(), null), SpringConfigParser.filenameProfile(file.path()), result));
        }
        if (scopes.isEmpty()) {
            output.add(notChecked(Rule.PROFILE, "No supported application configuration was uploaded.", new Location(null, null)));
        }
        for (List<ConfigFile> scope : scopes.values()) {
            if (output.limited) {
                break;
            }
            analyzeScope(scope, output);
        }
        return output.finish();
    }

    private void analyzeScope(List<ConfigFile> files, Output output) {
        Map<String, Location> profiles = new LinkedHashMap<>();
        SpringConfigParser.Setting active = null;
        for (ConfigFile file : files) {
            if (isProduction(file.profile())) {
                profiles.putIfAbsent(file.profile(), file.location());
            }
            if (file.profile() != null || !file.usable()) {
                continue;
            }
            SpringConfigParser.Setting fileActive = null;
            for (var document : file.result().documents()) {
                Activation activation = activation(document.items());
                if (isProduction(activation.profile())) {
                    profiles.putIfAbsent(activation.profile(), location(activation.source()));
                }
                if (activation.source() == null) {
                    var value = setting(document.items(), ACTIVE);
                    if (value != null) {
                        fileActive = value;
                    }
                }
            }
            if (fileActive != null) {
                active = active == null ? fileActive : active.agreeOrUnresolved(fileActive);
            }
        }
        if (active != null) {
            String declared = simpleProfile(active);
            if (isProduction(declared)) {
                profiles.putIfAbsent(declared, location(active));
            } else if (declared == null) {
                output.add(notChecked(Rule.PROFILE, "The active profile is unresolved, conflicting, or not a single supported identifier.",
                        location(active)));
            }
        }
        if (profiles.isEmpty()) {
            output.add(notChecked(Rule.PROFILE, "No literal supported production profile was established in this configuration directory.",
                    files.get(0).location()));
        }
        profiles.forEach((profile, evidence) -> analyzeProfile(profile, evidence, files, output));
    }

    private void analyzeProfile(String profile, Location evidence, List<ConfigFile> files, Output output) {
        Map<String, SpringConfigParser.Setting> base = new LinkedHashMap<>();
        Map<String, SpringConfigParser.Setting> overlay = new LinkedHashMap<>();
        for (ConfigFile file : files) {
            if (file.profile() != null && !file.profile().equals(profile)) {
                continue;
            }
            if (!file.usable()) {
                uncheckedProfile(output, "A relevant configuration file was unreadable or could not be parsed completely.", file.location());
                return;
            }
            Map<String, SpringConfigParser.Setting> fileSettings = new LinkedHashMap<>();
            for (var document : file.result().documents()) {
                Activation activation = activation(document.items());
                if (activation.profile() == null && activation.source() != null) {
                    uncheckedProfile(output, "A relevant document has unresolved or unsupported profile activation.", location(activation.source()));
                    return;
                }
                if (activation.profile() != null && !activation.profile().equals(profile)) {
                    continue;
                }
                SpringConfigParser.Setting unsupported = loaderDirective(document.items(), file.profile() != null || activation.source() != null);
                if (unsupported != null) {
                    uncheckedProfile(output, "An external import or unsupported loading directive could affect these settings.", location(unsupported));
                    return;
                }
                // Within a single file later applicable documents override earlier ones.
                fileSettings.putAll(document.items());
            }
            Map<String, SpringConfigParser.Setting> bucket = file.profile() == null ? base : overlay;
            fileSettings.forEach((name, value) -> bucket.merge(name, value, SpringConfigParser.Setting::agreeOrUnresolved));
        }
        base.putAll(overlay);
        if (base.isEmpty()) {
            uncheckedProfile(output, "No applicable settings were available for the supplied production profile.", evidence);
            return;
        }
        output.add(finding(Rule.PROFILE, FindingStatus.PASS, "A supported production candidate was assembled from supplied configuration.", evidence));
        actuator(base, evidence, output);
        flags(Rule.CONSOLE, base, evidence, output, "spring.h2.console.enabled");
        flags(Rule.ERRORS, base, evidence, output, "server.error.include-stacktrace", "server.error.include-message",
                "server.error.include-binding-errors", "server.error.include-exception");
        flags(Rule.LOGGING, base, evidence, output, "debug", "trace", "logging.level.root", "spring.jpa.show-sql");
        schema(base, evidence, output);
        flags(Rule.COOKIES, base, evidence, output, "server.servlet.session.cookie.http-only", "server.servlet.session.cookie.secure");
    }

    private void uncheckedProfile(Output output, String issue, Location location) {
        output.add(notChecked(Rule.PROFILE, issue, location));
        for (Rule rule : Rule.values()) {
            if (rule != Rule.PROFILE) {
                output.add(notChecked(rule, "The effective production setting could not be checked from the supplied configuration.", location));
            }
        }
    }

    private Activation activation(Map<String, SpringConfigParser.Setting> settings) {
        var modern = setting(settings, "spring.config.activate.on-profile");
        var legacy = setting(settings, "spring.profiles");
        if (modern != null && legacy != null) {
            String value = simpleProfile(modern);
            return new Activation(value != null && value.equals(simpleProfile(legacy)) ? value : null, modern);
        }
        var source = modern != null ? modern : legacy;
        return new Activation(simpleProfile(source), source);
    }

    private SpringConfigParser.Setting loaderDirective(Map<String, SpringConfigParser.Setting> settings, boolean profileSpecific) {
        for (var entry : settings.entrySet()) {
            String name = entry.getKey();
            int indexed = name.indexOf('[');
            String base = indexed < 0 ? name : name.substring(0, indexed);
            if (LOADER_KEYS.stream().anyMatch(loader -> base.equals(loader) || base.startsWith(loader + "."))
                    || base.startsWith("spring.profiles.group.") || base.equals("spring.profiles.group")
                    || (profileSpecific && base.equals(key(ACTIVE)))) {
                var value = entry.getValue();
                if (!value.known() || value.values().stream().anyMatch(item -> !item.isBlank())) {
                    return value;
                }
            }
        }
        return null;
    }

    private void actuator(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var include = setting(settings, "management.endpoints.web.exposure.include");
        var exclude = setting(settings, "management.endpoints.web.exposure.exclude");
        var port = setting(settings, "management.server.port");
        var maximumAccess = setting(settings, "management.endpoints.access.max-permitted");
        Set<String> excluded = exclude == null ? Set.of() : endpoints(exclude);
        if (excluded != null && excluded.contains("*")) {
            output.add(finding(Rule.ACTUATOR, FindingStatus.PASS, "The supplied settings exclude all management endpoints from web exposure.", location(exclude)));
            return;
        }
        if ("-1".equals(literal(port)) || "none".equals(access(maximumAccess))) {
            output.add(finding(Rule.ACTUATOR, FindingStatus.PASS, "The supplied settings explicitly disable management HTTP exposure or all endpoint access.",
                    location("-1".equals(literal(port)) ? port : maximumAccess)));
            return;
        }
        Set<String> included = endpoints(include);
        if (excluded == null || included == null || (port != null && !validManagementPort(port))
                || (maximumAccess != null && access(maximumAccess) == null)) {
            var source = excluded == null ? exclude : included == null ? include
                    : port != null && !validManagementPort(port) ? port : maximumAccess;
            output.add(notChecked(Rule.ACTUATOR, "The management web exposure settings are missing, unresolved, or unsupported.",
                    source == null ? evidence : location(source)));
            return;
        }
        if (included.contains("*")) {
            output.add(finding(Rule.ACTUATOR, FindingStatus.WARNING,
                    "Wildcard management web exposure is configured; access at runtime depends on endpoint, version, and deployment settings.", location(include)));
            return;
        }
        SpringConfigParser.Setting unclearAccess = null;
        boolean sensitiveExposure = false;
        for (String name : included) {
            if (!SENSITIVE_ENDPOINTS.contains(name) || excluded.contains(name)) {
                continue;
            }
            EndpointDecision decision = endpointEnabled(settings, name);
            sensitiveExposure |= decision.enabled();
            if (unclearAccess == null) {
                unclearAccess = decision.unknown();
            }
        }
        if (sensitiveExposure) {
            output.add(finding(Rule.ACTUATOR, FindingStatus.WARNING,
                    "A sensitive management endpoint is configured for web exposure. Runtime access is not verified.", location(include)));
        }
        if (unclearAccess != null) {
            output.add(notChecked(Rule.ACTUATOR, "Endpoint access or enablement is ambiguous or unresolved.", location(unclearAccess)));
        } else if (!sensitiveExposure) {
            output.add(finding(Rule.ACTUATOR, FindingStatus.PASS,
                    "The evaluated web exposure does not include supported sensitive endpoints.", location(include)));
        }
    }

    private EndpointDecision endpointEnabled(Map<String, SpringConfigParser.Setting> settings, String name) {
        String endpoint = "management.endpoint." + name;
        var enable = setting(settings, endpoint + ".enabled");
        var access = setting(settings, endpoint + ".access");
        if (enable == null) {
            enable = setting(settings, "management.endpoints.enabled-by-default");
        }
        if (access == null) {
            access = setting(settings, "management.endpoints.access.default");
        }
        Boolean legacy = enable == null ? null : bool(enable);
        String current = access(access);
        if (enable != null && legacy == null) {
            return new EndpointDecision(false, enable);
        }
        if (access != null && current == null) {
            return new EndpointDecision(false, access);
        }
        if (legacy != null && current != null && legacy == "none".equals(current)) {
            return new EndpointDecision(false, access); // Legacy and current controls disagree.
        }
        return new EndpointDecision(current != null ? !"none".equals(current) : legacy == null || legacy, null);
    }

    private static String access(SpringConfigParser.Setting setting) {
        String value = literal(setting);
        return value != null && Set.of("none", "read-only", "unrestricted").contains(value) ? value : null;
    }

    private static boolean validManagementPort(SpringConfigParser.Setting setting) {
        String value = literal(setting);
        return value != null && value.length() <= 5 && value.matches("[0-9]+") && Integer.parseInt(value) <= 65535;
    }

    private static Set<String> endpoints(SpringConfigParser.Setting setting) {
        if (setting == null || !setting.known()) {
            return null;
        }
        Set<String> endpoints = new LinkedHashSet<>();
        for (String text : setting.values()) {
            // YAML sequence entries and comma-separated literal properties are both supported.
            for (String item : setting.scalar() ? text.split(",", -1) : new String[]{text}) {
                String name = item.strip();
                if (name.isEmpty()) {
                    continue;
                }
                if ((!name.equals("*") && !ENDPOINT.matcher(name).matches()) || endpoints.size() >= 128) {
                    return null;
                }
                endpoints.add(name);
            }
        }
        return endpoints;
    }

    private void flags(Rule rule, Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output, String... names) {
        boolean available = false;
        for (String name : names) {
            var value = setting(settings, name);
            if (name.startsWith("server.error.")) {
                var modern = setting(settings, "spring.web.error." + name.substring("server.error.".length()));
                if (modern != null) {
                    value = value == null ? modern : value.agreeOrUnresolved(modern);
                }
            }
            if (value == null) {
                continue;
            }
            available = true;
            Boolean risk = switch (name) {
                case "server.error.include-stacktrace", "server.error.include-message", "server.error.include-binding-errors" ->
                        exposure(literal(value));
                case "logging.level.root" -> verbose(literal(value));
                case "server.servlet.session.cookie.http-only", "server.servlet.session.cookie.secure" -> {
                    Boolean enabled = bool(value);
                    yield enabled == null ? null : !enabled;
                }
                default -> bool(value);
            };
            if (risk == null) {
                output.add(notChecked(rule, "A relevant configuration setting is unresolved, conflicting, or unsupported.", location(value)));
            } else {
                output.add(finding(rule, risk ? FindingStatus.WARNING : FindingStatus.PASS,
                        "The supplied " + controlName(name) + (risk ? " setting is a production concern. " + rule.context
                                : " setting does not indicate the evaluated risk."), location(value)));
            }
        }
        if (!available) {
            output.add(notChecked(rule, "No explicit supported setting was available for this check.", evidence));
        }
    }

    private static String controlName(String name) {
        return switch (name) {
            case "spring.h2.console.enabled" -> "H2 console";
            case "server.error.include-stacktrace" -> "stack trace response";
            case "server.error.include-message" -> "error message response";
            case "server.error.include-binding-errors" -> "binding error response";
            case "server.error.include-exception" -> "exception response";
            case "debug" -> "debug mode";
            case "trace" -> "trace mode";
            case "logging.level.root" -> "root logging level";
            case "spring.jpa.show-sql" -> "SQL logging";
            case "server.servlet.session.cookie.http-only" -> "HttpOnly cookie";
            case "server.servlet.session.cookie.secure" -> "Secure cookie";
            default -> "production";
        };
    }

    private static Boolean exposure(String value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "always", "on-param", "on_param" -> true;
            case "never" -> false;
            default -> null;
        };
    }

    private static Boolean verbose(String value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "trace", "debug" -> true;
            case "info", "warn", "error", "fatal", "off" -> false;
            default -> null;
        };
    }

    private void schema(Map<String, SpringConfigParser.Setting> settings, Location evidence, Output output) {
        var mode = setting(settings, "spring.jpa.hibernate.ddl-auto");
        var nativeMode = setting(settings, "spring.jpa.properties.hibernate.hbm2ddl.auto");
        var source = nativeMode != null ? nativeMode : mode;
        String value = literal(source);
        if (value == null || (mode != null && nativeMode != null && !value.equals(literal(mode)))) {
            output.add(notChecked(Rule.SCHEMA, "Schema generation settings are missing, unresolved, or conflicting.",
                    source == null ? evidence : location(source)));
            return;
        }
        output.add(switch (value) {
            case "create", "create-drop" -> finding(Rule.SCHEMA, FindingStatus.FAIL,
                    "A destructive automatic database schema mode is configured for the production candidate.", location(source));
            case "update" -> finding(Rule.SCHEMA, FindingStatus.WARNING,
                    "Automatic database schema updates are configured for the production candidate.", location(source));
            case "none", "validate" -> finding(Rule.SCHEMA, FindingStatus.PASS,
                    "The evaluated schema setting does not automatically mutate the database.", location(source));
            default -> notChecked(Rule.SCHEMA, "The supplied schema generation mode is unsupported.", location(source));
        });
    }

    private static SpringConfigParser.Setting setting(Map<String, SpringConfigParser.Setting> settings, String name) {
        String property = key(name);
        String indexedPrefix = property + "[";
        String nestedPrefix = property + ".";
        for (int separator = property.lastIndexOf('.'); separator >= 0; separator = property.lastIndexOf('.', separator - 1)) {
            // A scalar/list at an ancestor isn't a supported nested configuration object.
            var ancestor = settings.get(property.substring(0, separator));
            if (ancestor != null) {
                return SpringConfigParser.Setting.unresolvedAt(ancestor.path(), ancestor.line());
            }
        }
        // Indexed lists and nested objects at scalar settings need framework-specific binding; don't guess their value.
        for (var entry : settings.entrySet()) {
            if (entry.getKey().startsWith(indexedPrefix)
                    || (!"spring.profiles".equals(name) && entry.getKey().startsWith(nestedPrefix))) {
                return SpringConfigParser.Setting.unresolvedAt(entry.getValue().path(), entry.getValue().line());
            }
        }
        return settings.get(property);
    }

    private static boolean isProduction(String profile) {
        return profile != null && PRODUCTION.contains(profile);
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

    private static Location location(SpringConfigParser.Setting setting) {
        return new Location(setting.path(), setting.line());
    }

    private static Finding finding(Rule rule, String status, String explanation, Location location) {
        String severity = switch (status) {
            case FindingStatus.FAIL -> FindingSeverity.HIGH;
            case FindingStatus.WARNING -> FindingSeverity.MEDIUM;
            case FindingStatus.NOT_CHECKED -> FindingSeverity.LOW;
            default -> FindingSeverity.INFO;
        };
        String action = FindingStatus.PASS.equals(status) ? "No change is required for the evaluated setting." : rule.action;
        return new Finding(rule.id, "SPRING_CONFIG", rule.title, status, severity, explanation, action, action,
                location.path(), location.line(), rule == Rule.PROFILE ? null : "spring-setting (value withheld)", LIMITATIONS);
    }

    private static Finding notChecked(Rule rule, String explanation, Location location) {
        return finding(rule, FindingStatus.NOT_CHECKED, explanation, location);
    }

    private static Finding coverage(String id, String title, String explanation, Location location) {
        String action = "Supply supported, unambiguous text configuration within the analysis limits.";
        return new Finding(id, "SPRING_CONFIG", title, FindingStatus.NOT_CHECKED, FindingSeverity.LOW, explanation, action,
                action, location.path(), location.line(), null, LIMITATIONS);
    }

    private record Location(String path, Integer line) { }

    private record ConfigFile(Location location, String profile, SpringConfigParser.Result result) {
        boolean usable() { return result != null && result.usable(); }
    }

    private record Activation(String profile, SpringConfigParser.Setting source) { }
    private record EndpointDecision(boolean enabled, SpringConfigParser.Setting unknown) { }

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
                findings.add(coverage("SPRING_CONFIG.LIMIT", "Spring Configuration Finding Limit",
                        "More findings were available than the response allows; coverage is incomplete.", new Location(null, null)));
            }
            return List.copyOf(findings);
        }
    }

    private enum Rule {
        PROFILE("SPRING-001", "Production Configuration Coverage", "Supply a supported production profile and its base configuration.", ""),
        ACTUATOR("SPRING-002", "Management Web Exposure", "Expose only the management endpoints needed, with appropriate access controls.", ""),
        CONSOLE("SPRING-003", "Development Console", "Disable the H2 console in production configuration.",
                "An enabled development console can expose database access when H2 is present."),
        ERRORS("SPRING-004", "Error Response Disclosure", "Keep exception details out of production responses.",
                "Detailed error responses can disclose internal application data."),
        LOGGING("SPRING-005", "Verbose Production Logging", "Use a production-appropriate logging level and disable unnecessary SQL logging.",
                "Verbose logs can disclose implementation or data details."),
        SCHEMA("SPRING-006", "Database Schema Changes", "Use reviewed migrations and a non-mutating schema setting for production.", ""),
        COOKIES("SPRING-007", "Session Cookie Protection", "Review HttpOnly and Secure session cookie settings for the deployment.",
                "Actual cookie and HTTPS behavior depends on the deployment and proxy configuration.");

        private final String id;
        private final String title;
        private final String action;
        private final String context;

        Rule(String id, String title, String action, String context) {
            this.id = id;
            this.title = title;
            this.action = action;
            this.context = context;
        }
    }
}
