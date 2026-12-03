package com.shipshape.backend.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.shipshape.backend.service.SpringConfigParser.key;

/** Bounded static production candidates, not an approximation of the runtime environment. */
final class SpringProductionConfig {
    private static final Set<String> PRODUCTION = Set.of("prod", "production");
    private static final Pattern SIMPLE_PROFILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final String ACTIVE = "spring.profiles.active";
    private static final Set<String> LOADER_KEYS = Set.of(key("spring.config.import"), key("spring.config.location"),
            key("spring.config.additional-location"), key("spring.config.name"), key("spring.profiles.include"),
            key("spring.profiles.group"));

    private SpringProductionConfig() { }

    record Source(String path, String profile, SpringConfigParser.Result result) {
        boolean usable() { return result != null && result.usable(); }
        Location location() { return new Location(path, null); }
    }

    record Location(String path, Integer line) { }
    record Candidates(Map<String, Location> profiles, SpringConfigParser.Setting unresolvedActive) { }
    record Resolution(Map<String, SpringConfigParser.Setting> settings, String issue, Location location) {
        boolean usable() { return issue == null; }
    }

    static boolean isProduction(String profile) {
        return profile != null && PRODUCTION.contains(profile);
    }

    static Candidates discover(List<Source> files) {
        Map<String, Location> profiles = new LinkedHashMap<>();
        SpringConfigParser.Setting active = null;
        for (Source file : files) {
            if (isProduction(file.profile())) {
                profiles.putIfAbsent(file.profile(), file.location());
            }
            if (file.profile() != null || !file.usable()) {
                continue;
            }
            SpringConfigParser.Setting fileActive = null;
            for (var document : file.result().documents()) {
                var activation = activation(document.items());
                if (isProduction(activation.profile())) {
                    profiles.putIfAbsent(activation.profile(), location(activation.selector()));
                }
                if (activation.selector() == null && activation.platform() == null) {
                    var declared = setting(document.items(), ACTIVE);
                    if (declared != null) {
                        fileActive = declared;
                    }
                }
            }
            if (fileActive != null) {
                active = active == null ? fileActive : active.agreeOrUnresolved(fileActive);
            }
        }
        String declared = simpleProfile(active);
        if (isProduction(declared)) {
            profiles.putIfAbsent(declared, location(active));
        }
        return new Candidates(Collections.unmodifiableMap(profiles), declared == null ? active : null);
    }

    static Resolution resolve(String profile, Location evidence, List<Source> files) {
        Map<String, SpringConfigParser.Setting> base = new LinkedHashMap<>();
        Map<String, SpringConfigParser.Setting> overlay = new LinkedHashMap<>();
        for (Source file : files) {
            if (file.profile() != null && !file.profile().equals(profile)) {
                continue;
            }
            if (!file.usable()) {
                return unresolved("A relevant configuration file was unreadable or could not be parsed completely.", file.location());
            }
            Map<String, SpringConfigParser.Setting> fileSettings = new LinkedHashMap<>();
            for (var document : file.result().documents()) {
                var activation = activation(document.items());
                if (activation.selector() != null && activation.profile() == null) {
                    return unresolved("A relevant document has unresolved or unsupported profile activation.", location(activation.selector()));
                }
                if (activation.profile() != null && !activation.profile().equals(profile)) {
                    continue;
                }
                if (activation.platform() != null) {
                    return unresolved("A relevant document has unsupported conditional activation.", location(activation.platform()));
                }
                var loader = loaderDirective(document.items(), file.profile() != null || activation.selector() != null);
                if (loader != null) {
                    return unresolved("An external import or unsupported loading directive could affect these settings.", location(loader));
                }
                // Later applicable documents in one file win; competing files at the same rank must agree.
                fileSettings.putAll(document.items());
            }
            var bucket = file.profile() == null ? base : overlay;
            fileSettings.forEach((name, value) -> bucket.merge(name, value, SpringConfigParser.Setting::agreeOrUnresolved));
        }
        base.putAll(overlay);
        return base.isEmpty()
                ? unresolved("No applicable settings were available for the supplied production profile.", evidence)
                : new Resolution(Collections.unmodifiableMap(base), null, evidence);
    }

    private static Resolution unresolved(String issue, Location evidence) {
        return new Resolution(Map.of(), issue, evidence);
    }

    private static Activation activation(Map<String, SpringConfigParser.Setting> settings) {
        var modern = setting(settings, "spring.config.activate.on-profile");
        var legacy = setting(settings, "spring.profiles");
        var selector = modern != null ? modern : legacy;
        String profile = simpleProfile(selector);
        if (modern != null && legacy != null && (profile == null || !profile.equals(simpleProfile(legacy)))) {
            profile = null;
        }
        return new Activation(profile, selector, setting(settings, "spring.config.activate.on-cloud-platform"));
    }

    private static SpringConfigParser.Setting loaderDirective(Map<String, SpringConfigParser.Setting> settings, boolean profileSpecific) {
        for (var entry : settings.entrySet()) {
            String name = entry.getKey();
            int indexed = name.indexOf('[');
            String base = indexed < 0 ? name : name.substring(0, indexed);
            if (LOADER_KEYS.stream().anyMatch(loader -> base.equals(loader) || base.startsWith(loader + "."))
                    || (profileSpecific && base.equals(key(ACTIVE)))) {
                var value = entry.getValue();
                if (!value.known() || value.values().stream().anyMatch(item -> !item.isBlank())) {
                    return value;
                }
            }
        }
        return null;
    }

    static SpringConfigParser.Setting setting(Map<String, SpringConfigParser.Setting> settings, String name) {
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

    static Location location(SpringConfigParser.Setting setting) {
        return new Location(setting.path(), setting.line());
    }

    private static String simpleProfile(SpringConfigParser.Setting setting) {
        String text = setting == null ? null : setting.text();
        return text != null && SIMPLE_PROFILE.matcher(text.strip()).matches() ? text.strip() : null;
    }

    private record Activation(String profile, SpringConfigParser.Setting selector, SpringConfigParser.Setting platform) { }
}
