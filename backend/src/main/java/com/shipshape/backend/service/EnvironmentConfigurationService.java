package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class EnvironmentConfigurationService {
    private static final int MAX_CONTENT_LENGTH = 512_000;
    private static final int MAX_LINES = 10_000;
    private static final int MAX_LINE_LENGTH = 2_000;
    private static final int MAX_FINDINGS_PER_FILE = 40;
    private static final int MAX_TOTAL_FINDINGS = 200;
    private static final int MAX_ENTRIES_PER_FILE = 4_096;
    private static final int MAX_TOTAL_ENTRIES = 20_000;
    private static final int MAX_NESTING_DEPTH = 20;
    private static final int MAX_ALIASES = 16;

    private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern NAME_AT_START = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern EXPORT_PREFIX = Pattern.compile("^export\\s+(.*)$");
    private static final Pattern DOCKER_DECLARATION = Pattern.compile("(?i)^(ENV|ARG)\\s+(.*)$");
    private static final Pattern SIMPLE_PROFILE = Pattern.compile("[A-Za-z0-9._-]+");
    private static final String SPRING_PROFILE = "spring.config.activate.on-profile";
    private static final String LEGACY_SPRING_PROFILE = "spring.profiles";
    private static final Pattern JAVA_GETENV = Pattern.compile(
            "System\\.getenv\\(\\s*\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*\\)"
    );
    private static final Pattern JS_ENV_DOT = Pattern.compile("process\\.env\\.([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern JS_ENV_BRACKET = Pattern.compile(
            "process\\.env\\[\\s*['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]\\s*\\]"
    );
    private static final Pattern PY_ENV_BRACKET = Pattern.compile(
            "os\\.environ\\[\\s*['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]\\s*\\]"
    );
    private static final Pattern PY_GETENV = Pattern.compile(
            "os\\.getenv\\(\\s*['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]"
    );

    private static final Set<String> ALLOWED_TAGS = Set.of(
            Tag.MAP.getValue(), Tag.SEQ.getValue(), Tag.STR.getValue(), Tag.INT.getValue(),
            Tag.FLOAT.getValue(), Tag.BOOL.getValue(), Tag.NULL.getValue(), Tag.TIMESTAMP.getValue()
    );

    private static final List<String> LIMITATIONS = List.of(
            "Raw environment values, fallback values, and custom error messages are never returned.",
            "Runtime environment variables and external secret stores are not resolved.",
            "Static configuration analysis does not prove that a deployment has valid environment values."
    );

    public EnvironmentAnalysisResult analyze(ProjectContext context) {
        FindingBudget findings = new FindingBudget();
        Map<String, FileAnalysisStatus> fileStatuses = new LinkedHashMap<>();
        List<Declaration> declarations = new ArrayList<>();
        List<Reference> references = new ArrayList<>();
        List<EnvFileReference> envFileReferences = new ArrayList<>();
        Set<String> uploadedPaths = new LinkedHashSet<>();
        Set<String> uploadedTextPaths = new LinkedHashSet<>();
        List<String> examplePaths = new ArrayList<>();
        int supportedFiles = 0;
        int dotenvFiles = 0;
        int composeFiles = 0;
        int entries = 0;

        for (ProjectFile file : context.files()) {
            uploadedPaths.add(file.path());
            if (!file.textContent()) {
                fileStatuses.put(file.path(), FileAnalysisStatus.UNSUPPORTED);
                if (isDotenvFileName(fileName(file.path()))) {
                    findings.add(summaryForFile("ENVIRONMENT.NOT_CHECKED", "Unsupported Environment File",
                            FindingStatus.NOT_CHECKED, FindingSeverity.LOW, "A dotenv upload could not be read as text.",
                            "Upload a UTF-8 text environment file.", file.path()));
                }
                continue;
            }
            uploadedTextPaths.add(file.path());
            if (!supports(file.path(), file.type())) {
                fileStatuses.put(file.path(), FileAnalysisStatus.NOT_ANALYZED);
                continue;
            }

            supportedFiles++;
            if (isDotenvFileName(fileName(file.path()))) {
                dotenvFiles++;
                if (isExampleFileName(file.path())) {
                    examplePaths.add(file.path());
                }
            }
            if (file.type() == ProjectFileType.COMPOSE) {
                composeFiles++;
            }

            try {
                if (entries >= MAX_TOTAL_ENTRIES) {
                    findings.markFileLimited(file.path());
                    fileStatuses.put(file.path(), FileAnalysisStatus.PARSE_ERROR);
                    continue;
                }
                FileScanResult result = scanFile(file);
                result.findings().forEach(findings::add);
                int scanEntries = result.declarations().size() + result.references().size()
                        + result.envFileReferences().size();
                boolean entriesLimited = scanEntries > MAX_ENTRIES_PER_FILE || scanEntries > MAX_TOTAL_ENTRIES - entries;
                if (entriesLimited) {
                    findings.markFileLimited(file.path());
                } else {
                    entries += scanEntries;
                    declarations.addAll(result.declarations());
                    references.addAll(result.references());
                    envFileReferences.addAll(result.envFileReferences());
                }
                fileStatuses.put(file.path(), result.incomplete() || entriesLimited
                        ? FileAnalysisStatus.PARSE_ERROR : FileAnalysisStatus.ANALYZED);
            } catch (RuntimeException ex) {
                findings.add(fileFinding(
                        "ENVIRONMENT.ERROR", "Environment Analyzer", FindingStatus.ERROR,
                        FindingSeverity.HIGH, "The environment analyzer could not complete this file.",
                        "Retry with a smaller, text-based project.", file.path(), null, null
                ));
                fileStatuses.put(file.path(), FileAnalysisStatus.PARSE_ERROR);
            }
        }

        if (supportedFiles == 0) {
            findings.add(summaryFinding(
                    "ENVIRONMENT.NOT_CHECKED", "Environment Analysis Input", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No supported dotenv, Compose, Dockerfile, Spring configuration, or application source file was available.",
                    "Upload a supported text configuration or source file for environment analysis."
            ));
        } else {
            if (dotenvFiles == 0) {
                findings.add(summaryFinding(
                        "ENV-001", "Environment File Structure", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                        "No dotenv file was available for structure validation.",
                        "Upload a .env or .env variant if dotenv configuration is part of this project."
                ));
            }
            boolean complete = !fileStatuses.containsValue(FileAnalysisStatus.PARSE_ERROR)
                    && context.files().stream().noneMatch(file -> !file.textContent() && isDotenvFileName(fileName(file.path())));
            Map<VariableScope, Declaration> declarationIndex = indexDeclarations(declarations);
            addUndeclaredFindings(findings, declarationIndex, references, complete);
            addEmptyRequiredFindings(findings, declarationIndex, references, complete);
            addExampleFindings(findings, declarations, examplePaths, fileStatuses);
            addEnvFileFindings(findings, composeFiles, envFileReferences, uploadedPaths, uploadedTextPaths);
            addExpressionFindings(findings, declarationIndex, references, complete);
        }
        findings.limitedPaths.forEach(path -> fileStatuses.put(path, FileAnalysisStatus.PARSE_ERROR));

        return new EnvironmentAnalysisResult(
                findings.finish(), fileStatuses, declarations, references, envFileReferences,
                supportedFiles,
                dotenvFiles,
                examplePaths.size(),
                composeFiles
        );
    }

    public boolean supports(String path, ProjectFileType type) {
        if (path == null) {
            return false;
        }
        String fileName = fileName(path).toLowerCase(Locale.ROOT);
        if (isDotenvFileName(fileName)) {
            return true;
        }
        if (type == ProjectFileType.COMPOSE || type == ProjectFileType.DOCKERFILE) {
            return true;
        }
        if (type == ProjectFileType.CONFIG && isSpringFile(fileName)
                && (fileName.endsWith(".properties") || fileName.endsWith(".yaml") || fileName.endsWith(".yml"))) {
            return true;
        }
        return type == ProjectFileType.SOURCE && hasSourceExtension(fileName);
    }

    private FileScanResult scanFile(ProjectFile file) {
        String path = file.path();
        String content = file.content() == null ? "" : file.content();
        if (content.length() > MAX_CONTENT_LENGTH) {
            return incompleteResult(path);
        }

        String[] lines = content.split("\\R", -1);
        if (lines.length > MAX_LINES || Arrays.stream(lines).anyMatch(line -> line.length() > MAX_LINE_LENGTH)) {
            return incompleteResult(path);
        }

        String fileName = fileName(path).toLowerCase(Locale.ROOT);
        if (isDotenvFileName(fileName)) {
            return scanDotenv(file, lines);
        }
        if (file.type() == ProjectFileType.COMPOSE) {
            return scanCompose(file);
        }
        if (file.type() == ProjectFileType.DOCKERFILE) {
            return scanDockerfile(file, lines);
        }
        if (isSpringFile(fileName) && fileName.endsWith(".properties")) {
            return scanSpringProperties(file, lines);
        }
        if (isSpringFile(fileName) && (fileName.endsWith(".yaml") || fileName.endsWith(".yml"))) {
            return scanSpringYaml(file);
        }
        return scanSource(file, lines);
    }

    private FileScanResult incompleteResult(String path) {
        return new FileScanResult(List.of(fileLimitFinding(path)), List.of(), List.of(), List.of(), true);
    }

    private Finding fileLimitFinding(String path) {
        return fileFinding("ENVIRONMENT.LIMIT", "Environment Analysis Limit", FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW, "A file exceeded the bounded environment analysis limits.",
                "Split the file into smaller text files and resubmit it.", path, null, null);
    }

    private FileScanResult scanDotenv(ProjectFile file, String[] lines) {
        List<Finding> findings = new ArrayList<>();
        List<Declaration> declarations = new ArrayList<>();
        List<Reference> references = new ArrayList<>();
        boolean[] fileLimit = {false};
        boolean malformed = false;
        boolean invalidName = false;
        boolean duplicate = false;
        boolean example = isExampleFileName(file.path());
        String profile = dotenvProfile(file.path());
        Map<String, Integer> counts = new LinkedHashMap<>();

        for (int index = 0; index < lines.length && !fileLimit[0]; index++) {
            int lineNumber = index + 1;
            String line = lines[index].stripLeading();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }

            Matcher exportMatcher = EXPORT_PREFIX.matcher(line);
            if (exportMatcher.matches()) {
                line = exportMatcher.group(1).trim();
            }

            int separator = line.indexOf('=');
            if (separator < 0) {
                malformed = true;
                addFinding(findings, fileFinding(
                        "ENV-001", "Environment File Structure", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                        "A dotenv line is not a supported assignment.",
                        "Use KEY=value syntax or remove unsupported lines.", file.path(), lineNumber,
                        "environment-line (value withheld)"
                ), fileLimit);
                continue;
            }

            String name = line.substring(0, separator).trim();
            String rawValue = line.substring(separator + 1);
            String trimmedValue = rawValue.trim();
            if (!VALID_NAME.matcher(name).matches()) {
                invalidName = true;
                addFinding(findings, fileFinding(
                        "ENV-008", "Invalid Variable Declaration", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                        "A dotenv assignment uses an unsupported variable name.",
                        "Use names containing letters, digits, and underscores, starting with a letter or underscore.",
                        file.path(), lineNumber, "environment-name (value withheld)"
                ), fileLimit);
                continue;
            }
            if (!isValidDotenvValue(trimmedValue)) {
                malformed = true;
                addFinding(findings, fileFinding(
                        "ENV-001", "Environment File Structure", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                        "A dotenv assignment has an unsupported quoting form.",
                        "Close quoted values or remove unsupported trailing text.", file.path(), lineNumber,
                        "environment-value (value withheld)"
                ), fileLimit);
                continue;
            }

            String value = normalizedDotenvValue(rawValue);
            boolean empty = value.isEmpty();
            declarations.add(new Declaration(
                    name, file.path(), lineNumber, empty, example, profile, null
            ));
            if (!example && !trimmedValue.startsWith("'")) {
                references.addAll(parseExpressions(value, Format.DOTENV, file.path(), lineNumber, profile, null));
            }

            int count = counts.merge(name, 1, Integer::sum);
            if (count == 2) {
                duplicate = true;
                addFinding(findings, fileFinding(
                        "ENV-006", "Duplicate Environment Declaration", FindingStatus.WARNING,
                        FindingSeverity.MEDIUM,
                        "A variable is declared more than once in the same environment file.",
                        "Keep one declaration per file so the effective value is unambiguous.",
                        file.path(), lineNumber, "environment-name (value withheld)"
                ), fileLimit);
            }
        }

        if (!malformed && !invalidName && !fileLimit[0]) {
            addFinding(findings, summaryForFile(
                    "ENV-001", "Environment File Structure",
                    declarations.isEmpty() ? FindingStatus.NOT_CHECKED : FindingStatus.PASS, FindingSeverity.INFO,
                    declarations.isEmpty() ? "No dotenv assignments were available to validate."
                            : "The dotenv file used supported assignment syntax.",
                    declarations.isEmpty() ? "Supply a supported dotenv assignment if applicable."
                            : "No action required for this rule.", file.path()
            ), fileLimit);
        }
        if (!duplicate && !declarations.isEmpty()) {
            addFinding(findings, summaryForFile(
                    "ENV-006", "Duplicate Environment Declaration", FindingStatus.PASS, FindingSeverity.INFO,
                    "No duplicate variable declarations were found in this environment file.",
                    "No action required for this rule.", file.path()
            ), fileLimit);
        }
        if (!invalidName && !declarations.isEmpty()) {
            addFinding(findings, summaryForFile(
                    "ENV-008", "Environment Variable Names", FindingStatus.PASS, FindingSeverity.INFO,
                    "Parsed dotenv declarations used supported variable names.",
                    "No action required for this rule.", file.path()
            ), fileLimit);
        }
        if (fileLimit[0]) {
            findings.set(findings.size() - 1, fileLimitFinding(file.path()));
        }

        return new FileScanResult(findings, declarations, references, List.of(), fileLimit[0]);
    }

    private FileScanResult scanCompose(ProjectFile file) {
        ParsedYaml parsed;
        try {
            parsed = parseYaml(file.content() == null ? "" : file.content());
        } catch (RuntimeException ex) {
            return yamlError(file.path(), "Compose YAML");
        }

        List<Finding> findings = new ArrayList<>();
        List<Declaration> declarations = new ArrayList<>();
        List<Reference> references = new ArrayList<>();
        List<EnvFileReference> envFileReferences = new ArrayList<>();
        Map<String, Object> services = stringKeyedMap(parsed.root() instanceof Map<?, ?> root
                ? root.get("services") : null);

        if (services == null || services.isEmpty()) {
            findings.add(summaryForFile(
                    "ENV-005", "Compose Environment File References", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No Compose services were available for environment file reference analysis.",
                    "Upload a Compose file with a services mapping.", file.path()
            ));
            return new FileScanResult(findings, declarations, references, envFileReferences, false);
        }

        boolean foundEnvFile = false;
        boolean completeServiceInput = true;
        for (Map.Entry<String, Object> entry : services.entrySet()) {
            String rawService = entry.getKey();
            String service = rawService;
            String servicePath = "services." + rawService;
            if (!(entry.getValue() instanceof Map<?, ?> serviceMap)) {
                completeServiceInput = false;
                continue;
            }

            String profile = singleComposeProfile(serviceMap.get("profiles"));
            Object envFile = serviceMap.get("env_file");
            if (serviceMap.containsKey("env_file")) {
                List<EnvFileReference> serviceEnvFiles = parseEnvFileReferences(
                        envFile, file.path(), service, servicePath, parsed.lines()
                );
                foundEnvFile |= !serviceEnvFiles.isEmpty();
                envFileReferences.addAll(serviceEnvFiles);
            }

            Object environment = serviceMap.get("environment");
            String environmentPath = servicePath + ".environment";
            if (environment instanceof Map<?, ?> environmentMap) {
                for (Map.Entry<?, ?> environmentEntry : environmentMap.entrySet()) {
                    String name = text(environmentEntry.getKey());
                    if (name == null) {
                        continue;
                    }
                    String keyPath = environmentPath + "." + name;
                    Object rawValue = environmentEntry.getValue();
                    String valueText = text(rawValue);
                    addComposeEnvironmentValue(
                            declarations, references, file.path(), line(parsed.lines(), keyPath),
                            name, rawValue, valueText, profile, service
                    );
                }
            } else if (environment instanceof List<?> environmentList) {
                for (int index = 0; index < environmentList.size(); index++) {
                    String item = text(environmentList.get(index));
                    if (item == null) {
                        continue;
                    }
                    int separator = item.indexOf('=');
                    String itemPath = environmentPath + "[" + index + "]";
                    String name = (separator < 0 ? item : item.substring(0, separator)).trim();
                    String value = separator < 0 ? null : item.substring(separator + 1);
                    addComposeEnvironmentValue(declarations, references, file.path(), line(parsed.lines(), itemPath),
                            name, value, value, profile, service);
                }
            } else if (environment != null) {
                references.add(unresolvedReference(file.path(), line(parsed.lines(), environmentPath), profile, service));
            }
            if (declarations.size() + references.size() + envFileReferences.size() > MAX_ENTRIES_PER_FILE) {
                return incompleteResult(file.path());
            }
        }

        if (!completeServiceInput) {
            findings.add(summaryForFile("ENV-005", "Compose Environment File References", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW, "At least one Compose service was not a mapping.",
                    "Provide declarative service mappings for environment file analysis.", file.path()));
        } else if (!foundEnvFile) {
            findings.add(summaryForFile(
                    "ENV-005", "Compose Environment File References", FindingStatus.PASS, FindingSeverity.INFO,
                    "No Compose env_file references required resolution.",
                    "No action required for this rule.", file.path()
            ));
        }

        return new FileScanResult(findings, declarations, references, envFileReferences, false);
    }

    private void addComposeEnvironmentValue(List<Declaration> declarations, List<Reference> references,
                                            String path, int line, String name, Object rawValue,
                                            String valueText, String profile, String service) {
        if (!VALID_NAME.matcher(name).matches()) {
            references.addAll(parseExpressions(name, Format.COMPOSE, path, line, profile, service));
            return;
        }
        if (rawValue == null) {
            references.add(new Reference(name, path, line, RefKind.PLAIN, false, profile, service));
            return;
        }
        boolean empty = valueText != null && valueText.isBlank();
        declarations.add(new Declaration(name, path, line, empty, false, profile, service));
        references.addAll(parseExpressions(valueText, Format.COMPOSE, path, line, profile, service));
    }

    private List<EnvFileReference> parseEnvFileReferences(Object raw, String composePath, String service,
                                                          String servicePath, Map<String, Integer> lines) {
        List<EnvFileReference> results = new ArrayList<>();
        List<?> items = raw instanceof List<?> list ? list : Collections.singletonList(raw);
        for (int index = 0; index < items.size(); index++) {
            Object item = items.get(index);
            String value = null;
            boolean required = true;
            boolean dynamic = false;
            if (item instanceof Map<?, ?> map) {
                value = text(map.get("path"));
                Object requiredValue = map.get("required");
                if (requiredValue instanceof Boolean requiredFlag) {
                    required = requiredFlag;
                } else if ("false".equalsIgnoreCase(text(requiredValue))) {
                    required = false;
                } else if (map.containsKey("required") && !"true".equalsIgnoreCase(text(requiredValue))) {
                    dynamic = true;
                }
            } else {
                value = text(item);
            }
            if (value == null || value.isBlank()) {
                dynamic = true;
            }
            if (value != null && value.contains("$")) {
                dynamic = true;
            }

            String resolved = dynamic ? null : resolveRelativePath(composePath, value);
            int line = line(lines, servicePath + ".env_file[" + index + "]");
            if (line == 1) {
                line = line(lines, servicePath + ".env_file");
            }
            results.add(new EnvFileReference(
                    composePath, line, service, required, dynamic, resolved
            ));
            if (results.size() > MAX_ENTRIES_PER_FILE) {
                break;
            }
        }
        return results;
    }

    private FileScanResult scanDockerfile(ProjectFile file, String[] lines) {
        List<Declaration> declarations = new ArrayList<>();
        List<Reference> references = new ArrayList<>();
        for (int index = 0; index < lines.length; index++) {
            int lineNumber = index + 1;
            String line = lines[index].trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher instructionMatcher = DOCKER_DECLARATION.matcher(line);
            if (instructionMatcher.matches()) {
                String instruction = instructionMatcher.group(1).toUpperCase(Locale.ROOT);
                String rest = instructionMatcher.group(2).trim();
                String[] tokens = rest.split("\\s+");
                if ("ENV".equals(instruction) && !tokens[0].contains("=")) {
                    // The legacy form has one name followed by a single, possibly space-containing value.
                    String name = tokens[0];
                    if (VALID_NAME.matcher(name).matches()) {
                        String value = rest.substring(name.length()).trim();
                        declarations.add(new Declaration(name, file.path(), lineNumber,
                                value.isEmpty() || "\"\"".equals(value) || "''".equals(value), false, null, null));
                    }
                    references.addAll(parseExpressions(line, Format.DOCKERFILE, file.path(), lineNumber, null, null));
                    continue;
                }
                for (String token : tokens) {
                    int separator = token.indexOf('=');
                    if (separator > 0) {
                        String name = token.substring(0, separator);
                        String value = token.substring(separator + 1);
                        if (VALID_NAME.matcher(name).matches()) {
                            declarations.add(new Declaration(
                                    name, file.path(), lineNumber,
                                    value.isEmpty() || "\"\"".equals(value) || "''".equals(value), false, null, null
                            ));
                        }
                        continue;
                    }
                    if (!VALID_NAME.matcher(token).matches()) {
                        continue;
                    }
                    if ("ARG".equals(instruction)) {
                        references.add(new Reference(
                                token, file.path(), lineNumber, RefKind.PLAIN, false, null, null
                        ));
                    }
                }
            }
            references.addAll(parseExpressions(line, Format.DOCKERFILE, file.path(), lineNumber, null, null));
        }
        return new FileScanResult(List.of(), declarations, references, List.of(), false);
    }

    private FileScanResult scanSpringProperties(ProjectFile file, String[] lines) {
        List<Reference> references = new ArrayList<>();
        int start = 0;
        for (int end = 0; end <= lines.length; end++) {
            if (end == lines.length || "#---".equals(lines[end]) || "!---".equals(lines[end])) {
                scanPropertiesDocument(file.path(), lines, start, end, references);
                start = end + 1;
            }
        }
        return new FileScanResult(List.of(), List.of(), references, List.of(), false);
    }

    private void scanPropertiesDocument(String path, String[] lines, int start, int end, List<Reference> references) {
        String profile = springFileProfile(path);
        for (int index = start; index < end; index++) {
            String line = lines[index].trim();
            int separator = propertySeparator(line);
            if (separator > 0) {
                String key = line.substring(0, separator).trim();
                if (SPRING_PROFILE.equals(key) || LEGACY_SPRING_PROFILE.equals(key)) {
                    profile = line.substring(separator + 1).trim();
                    if (!SIMPLE_PROFILE.matcher(profile).matches()) {
                        references.add(unresolvedReference(path, index + 1, null, null));
                        return;
                    }
                }
            }
        }
        for (int index = start; index < end; index++) {
            String line = lines[index].trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int separator = propertySeparator(line);
            if (separator >= 0) {
                references.addAll(parseExpressions(line.substring(separator + 1), Format.SPRING_PROPERTIES,
                        path, index + 1, profile, null));
            }
        }
    }

    private FileScanResult scanSpringYaml(ProjectFile file) {
        List<Reference> references = new ArrayList<>();
        int[] aliases = {0};
        try {
            for (Node root : new Yaml(yamlOptions()).composeAll(new StringReader(file.content()))) {
                walkYaml(root, "", null, new IdentityHashMap<>(), aliases, 0);
                Node activation = yamlValue(root, SPRING_PROFILE);
                Node spring = yamlValue(root, "spring");
                if (activation == null) {
                    activation = yamlValue(yamlValue(yamlValue(spring, "config"), "activate"), "on-profile");
                }
                if (activation == null) {
                    activation = yamlValue(root, LEGACY_SPRING_PROFILE);
                }
                if (activation == null) {
                    Node legacy = yamlValue(spring, "profiles");
                    if (legacy instanceof ScalarNode || legacy instanceof SequenceNode) {
                        activation = legacy;
                    }
                }
                String profile = springFileProfile(file.path());
                if (activation != null) {
                    if (activation instanceof ScalarNode scalar && SIMPLE_PROFILE.matcher(scalar.getValue()).matches()) {
                        profile = scalar.getValue();
                    } else {
                        references.add(unresolvedReference(file.path(), yamlLine(activation), null, null));
                        continue;
                    }
                }
                scanSpringYamlValues(root, file.path(), profile, references, new IdentityHashMap<>());
                if (references.size() > MAX_ENTRIES_PER_FILE) {
                    return incompleteResult(file.path());
                }
            }
        } catch (RuntimeException ex) {
            return yamlError(file.path(), "Spring YAML");
        }
        return new FileScanResult(List.of(), List.of(), references, List.of(), false);
    }

    private Node yamlValue(Node node, String key) {
        if (node instanceof MappingNode mapping) {
            for (NodeTuple entry : mapping.getValue()) {
                if (entry.getKeyNode() instanceof ScalarNode scalar && key.equals(scalar.getValue())) {
                    return entry.getValueNode();
                }
            }
        }
        return null;
    }

    private void scanSpringYamlValues(Node node, String path, String profile, List<Reference> references,
                                     IdentityHashMap<Node, Boolean> visited) {
        if (references.size() > MAX_ENTRIES_PER_FILE || visited.put(node, Boolean.TRUE) != null) {
            return;
        }
        if (node instanceof ScalarNode scalar) {
            references.addAll(parseExpressions(scalar.getValue(), Format.SPRING_YAML, path,
                    yamlLine(scalar), profile, null));
        } else if (node instanceof MappingNode mapping) {
            for (NodeTuple entry : mapping.getValue()) {
                scanSpringYamlValues(entry.getValueNode(), path, profile, references, visited);
            }
        } else if (node instanceof SequenceNode sequence) {
            for (Node item : sequence.getValue()) {
                scanSpringYamlValues(item, path, profile, references, visited);
            }
        }
    }

    private FileScanResult scanSource(ProjectFile file, String[] lines) {
        List<Reference> references = new ArrayList<>();
        String name = fileName(file.path()).toLowerCase(Locale.ROOT);
        for (int index = 0; index < lines.length; index++) {
            int lineNumber = index + 1;
            String rawLine = lines[index];
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue;
            }
            if (name.endsWith(".java")) {
                addPatternReferences(JAVA_GETENV, rawLine, file.path(), lineNumber, references);
            } else if (name.endsWith(".py")) {
                addPatternReferences(PY_ENV_BRACKET, rawLine, file.path(), lineNumber, references);
                addPatternReferences(PY_GETENV, rawLine, file.path(), lineNumber, references);
            } else {
                addPatternReferences(JS_ENV_DOT, rawLine, file.path(), lineNumber, references);
                addPatternReferences(JS_ENV_BRACKET, rawLine, file.path(), lineNumber, references);
            }
        }
        return new FileScanResult(List.of(), List.of(), references, List.of(), false);
    }

    private void addPatternReferences(Pattern pattern, String line, String path, int lineNumber,
                                      List<Reference> references) {
        Matcher matcher = pattern.matcher(line);
        while (matcher.find()) {
            references.add(new Reference(
                    matcher.group(1), path, lineNumber, RefKind.PLAIN, false, null, null
            ));
        }
    }

    private List<Reference> parseExpressions(String text, Format format, String path, int line,
                                             String profile, String service) {
        List<Reference> references = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return references;
        }
        boolean spring = format == Format.SPRING_PROPERTIES || format == Format.SPRING_YAML;
        Matcher bareName = NAME_AT_START.matcher(text);
        int index = 0;
        while (index < text.length()) {
            if (!spring && (text.startsWith("$$", index) || text.startsWith("\\$", index))) {
                index += 2;
                continue;
            }
            if (text.startsWith("${", index)) {
                int closing = closingBrace(text, index + 2);
                if (closing < 0) {
                    references.add(unresolvedReference(path, line, profile, service));
                    break;
                }
                references.addAll(parseExpressionBody(
                        text.substring(index + 2, closing), format, path, line, profile, service
                ));
                index = closing + 1;
                continue;
            }
            if (!spring && text.charAt(index) == '$' && index + 1 < text.length()) {
                if (bareName.region(index + 1, text.length()).lookingAt()) {
                    references.add(new Reference(
                            bareName.group(1), path, line, RefKind.PLAIN, false, profile, service
                    ));
                    index = bareName.end();
                    continue;
                }
            }
            index++;
        }
        return references;
    }

    private List<Reference> parseExpressionBody(String body, Format format, String path, int line,
                                                String profile, String service) {
        Matcher matcher = NAME_AT_START.matcher(body);
        if (!matcher.lookingAt()) {
            return List.of(unresolvedReference(path, line, profile, service));
        }
        String name = matcher.group(1);
        String remainder = body.substring(matcher.end());
        RefKind kind;
        if (remainder.isEmpty()) {
            kind = RefKind.PLAIN;
        } else if (remainder.startsWith("?") || remainder.startsWith(":?")) {
            kind = RefKind.REQUIRED;
        } else if (remainder.startsWith(":-") || remainder.startsWith("-")) {
            kind = RefKind.DEFAULT;
        } else if (remainder.startsWith(":")) {
            if (format == Format.SPRING_PROPERTIES || format == Format.SPRING_YAML) {
                kind = RefKind.DEFAULT;
            } else {
                kind = RefKind.UNRESOLVED;
            }
        } else {
            kind = RefKind.UNRESOLVED;
        }
        Reference reference = new Reference(name, path, line, kind, remainder.startsWith(":?"), profile, service);
        // Nested substitutions may affect a fallback, but its content is never reparsed or reported.
        return kind == RefKind.DEFAULT && remainder.contains("${")
                ? List.of(reference, unresolvedReference(path, line, profile, service)) : List.of(reference);
    }

    private Reference unresolvedReference(String path, int line, String profile, String service) {
        return new Reference("", path, line, RefKind.UNRESOLVED, false, profile, service);
    }

    private int closingBrace(String text, int start) {
        int depth = 1;
        for (int index = start; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    private void addUndeclaredFindings(FindingBudget findings, Map<VariableScope, Declaration> declarations,
                                       List<Reference> references, boolean complete) {
        Set<ReferenceLocation> reported = new LinkedHashSet<>();
        for (Reference reference : references) {
            if (reference.kind() == RefKind.UNRESOLVED || reference.kind() == RefKind.DEFAULT
                    || findDeclaration(reference, declarations) != null) {
                continue;
            }
            if (!reported.add(new ReferenceLocation(reference.name(), reference.path(), reference.profile(),
                    reference.serviceIdentifier()))) {
                continue;
            }
            findings.add(fileFinding(
                    "ENV-002", "Undeclared Environment Reference", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "A referenced environment variable is not declared in the relevant uploaded configuration.",
                    "Confirm that the deployment supplies the variable or add a non-sensitive declaration to the appropriate configuration file.",
                    reference.path(), reference.line(), "environment-reference (value withheld)"
            ));
        }
        if (reported.isEmpty()) {
            boolean checked = complete && references.stream().anyMatch(reference -> reference.kind() != RefKind.UNRESOLVED);
            findings.add(summaryFinding("ENV-002", "Undeclared Environment References",
                    checked ? FindingStatus.PASS : FindingStatus.NOT_CHECKED, FindingSeverity.INFO,
                    checked ? "All recognized references without defaults matched a declaration in the uploaded configuration."
                            : "No complete set of recognized environment references was available to compare.",
                    checked ? "No action required for this rule." : "Supply the relevant reference-bearing configuration."));
        }
    }

    private void addEmptyRequiredFindings(FindingBudget findings, Map<VariableScope, Declaration> declarations,
                                         List<Reference> references, boolean complete) {
        Set<Declaration> reported = new LinkedHashSet<>();
        for (Reference reference : references) {
            if (!reference.requiresNonEmpty()) {
                continue;
            }
            Declaration declaration = findDeclaration(reference, declarations);
            if (declaration == null || !declaration.empty() || !reported.add(declaration)) {
                continue;
            }
            findings.add(fileFinding(
                    "ENV-003", "Empty Required Variable", FindingStatus.FAIL, FindingSeverity.HIGH,
                    "A supported reference requires a non-empty value, but its matching declaration is empty.",
                    "Provide a non-empty value through the deployment environment or a supported secret reference.",
                    declaration.path(), declaration.line(), "environment-name (value withheld)"
            ));
        }
        if (reported.isEmpty()) {
            boolean checked = complete && !declarations.isEmpty();
            findings.add(summaryFinding("ENV-003", "Empty Required Variables",
                    checked ? FindingStatus.PASS : FindingStatus.NOT_CHECKED, FindingSeverity.INFO,
                    checked ? "No reference requiring a non-empty value matched an empty declaration."
                            : "No complete set of declarations was available for checking empty required variables.",
                    checked ? "No action required for this rule." : "Supply the relevant environment declarations."));
        }
    }

    private void addExampleFindings(FindingBudget findings, List<Declaration> declarations,
                                    List<String> examplePaths, Map<String, FileAnalysisStatus> fileStatuses) {
        if (examplePaths.isEmpty()) {
            findings.add(summaryFinding(
                    "ENV-004", "Environment Example Consistency", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No environment example file was available for consistency comparison.",
                    "Provide a .env.example file with non-sensitive placeholders if example consistency is expected."
            ));
            return;
        }

        Map<String, Set<String>> namesByPath = new HashMap<>();
        for (Declaration declaration : declarations) {
            if (isNamedDotenvFile(fileName(declaration.path()))) {
                namesByPath.computeIfAbsent(declaration.path(), ignored -> new LinkedHashSet<>()).add(declaration.name());
            }
        }

        for (String examplePath : examplePaths) {
            String actualPath = examplePath.substring(0, examplePath.length() - ".example".length());
            Set<String> exampleNames = namesByPath.getOrDefault(examplePath, Set.of());
            Set<String> actualNames = namesByPath.getOrDefault(actualPath, Set.of());
            if (fileStatuses.get(examplePath) != FileAnalysisStatus.ANALYZED
                    || fileStatuses.get(actualPath) != FileAnalysisStatus.ANALYZED
                    || (exampleNames.isEmpty() && actualNames.isEmpty())) {
                findings.add(summaryForFile("ENV-004", "Environment Example Consistency", FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW, "No usable dotenv example and declaration pair was available.",
                        "Supply the example and its corresponding dotenv file in the same directory.", examplePath));
                continue;
            }
            boolean drift = false;
            for (String name : exampleNames) {
                if (!actualNames.contains(name)) {
                    drift = true;
                    findings.add(fileFinding("ENV-004", "Missing Documented Variable", FindingStatus.WARNING,
                            FindingSeverity.LOW, "The example documents a variable missing from the paired dotenv file.",
                            "Confirm that the deployment supplies the variable or update the example file.",
                            examplePath, null, "environment-name (value withheld)"));
                }
            }
            for (String name : actualNames) {
                if (!exampleNames.contains(name)) {
                    drift = true;
                    findings.add(fileFinding("ENV-004", "Undocumented Declared Variable", FindingStatus.WARNING,
                            FindingSeverity.LOW, "A declared variable is not documented in the paired example file.",
                            "Add a non-sensitive placeholder to the example file if the variable is part of the supported configuration.",
                            examplePath, null, "environment-name (value withheld)"));
                }
            }
            if (!drift) {
                findings.add(summaryForFile("ENV-004", "Environment Example Consistency", FindingStatus.PASS,
                        FindingSeverity.INFO, "The paired dotenv and example files declared the same variable names.",
                        "No action required for this rule.", examplePath));
            }
        }
    }

    private void addEnvFileFindings(FindingBudget findings, int composeFiles,
                                    List<EnvFileReference> envFileReferences, Set<String> uploadedPaths,
                                    Set<String> uploadedTextPaths) {
        if (composeFiles == 0) {
            findings.add(summaryFinding(
                    "ENV-005", "Compose Environment File References", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No Compose file was available for env_file reference analysis.",
                    "Upload a Compose file if Compose environment files are part of this project."
            ));
            return;
        }
        for (EnvFileReference reference : envFileReferences) {
            if (reference.dynamic() || reference.resolvedPath() == null) {
                findings.add(fileFinding(
                        "ENV-005", "Environment File Reference", FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW,
                        "A Compose env_file reference is dynamic or cannot be resolved within the uploaded project.",
                        "Replace dynamic or unsafe paths with a relative path to an uploaded text file.",
                        reference.path(), reference.line(), "env_file-reference (path withheld)"
                ));
            } else if (uploadedTextPaths.contains(reference.resolvedPath())) {
                findings.add(fileFinding(
                        "ENV-005", "Environment File Reference", FindingStatus.PASS, FindingSeverity.INFO,
                        "A Compose env_file reference resolved to an uploaded text file.",
                        "No action required for this rule.",
                        reference.path(), reference.line(), "env_file-reference (path withheld)"
                ));
            } else if (uploadedPaths.contains(reference.resolvedPath())) {
                findings.add(fileFinding("ENV-005", "Unsupported Environment File", FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW, "A Compose env_file reference points to an upload that cannot be read as text.",
                        "Upload a UTF-8 text environment file.", reference.path(), reference.line(),
                        "env_file-reference (path withheld)"));
            } else if (reference.required()) {
                findings.add(fileFinding(
                        "ENV-005", "Missing Required Environment File", FindingStatus.FAIL, FindingSeverity.HIGH,
                        "A required Compose env_file reference did not resolve to an uploaded project file.",
                        "Upload the referenced environment file or remove the required reference.",
                        reference.path(), reference.line(), "env_file-reference (path withheld)"
                ));
            } else {
                findings.add(fileFinding(
                        "ENV-005", "Optional Environment File", FindingStatus.PASS, FindingSeverity.INFO,
                        "An optional Compose env_file reference was absent, which is allowed by the configuration.",
                        "No action required for this rule.",
                        reference.path(), reference.line(), "env_file-reference (path withheld)"
                ));
            }
        }
    }

    private void addExpressionFindings(FindingBudget findings, Map<VariableScope, Declaration> declarations,
                                       List<Reference> references, boolean complete) {
        boolean unresolved = references.stream().anyMatch(reference -> reference.kind() == RefKind.UNRESOLVED);
        boolean required = references.stream().anyMatch(reference -> reference.kind() == RefKind.REQUIRED);
        boolean plainUndeclared = references.stream()
                .filter(reference -> reference.kind() == RefKind.PLAIN)
                .anyMatch(reference -> findDeclaration(reference, declarations) == null);
        boolean defaults = references.stream().anyMatch(reference -> reference.kind() == RefKind.DEFAULT);

        if (unresolved) {
            findings.add(summaryFinding(
                    "ENV-007", "Unresolved Environment Reference", FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "At least one environment expression could not be classified safely.",
                    "Use a supported expression syntax so the reference can be evaluated statically.",
                    "environment-reference (value withheld)"
            ));
        }
        if (required || plainUndeclared) {
            findings.add(summaryFinding(
                    "ENV-007", "Required Environment Reference", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "At least one required or externally supplied environment reference cannot be resolved by static analysis.",
                    "Confirm that the deployment environment supplies each referenced value before relying on this scan.",
                    "environment-reference (value withheld)"
            ));
        }
        if (defaults) {
            findings.add(summaryFinding(
                    "ENV-007", "Default Environment Reference", FindingStatus.PASS, FindingSeverity.INFO,
                    "Optional environment references with default values were recognized without exposing defaults.",
                    "No action required for this rule.",
                    "environment-reference (value withheld)"
            ));
        }
        if (!unresolved && !required && !plainUndeclared && !defaults) {
            findings.add(summaryFinding("ENV-007", "Required, Optional, and Default References",
                    complete ? FindingStatus.PASS : FindingStatus.NOT_CHECKED, FindingSeverity.INFO,
                    complete ? "No unresolved supported environment expressions were detected."
                            : "References could not be fully classified with the available input.",
                    complete ? "No action required for this rule." : "Resubmit supported configuration and source files."));
        }
    }

    private Map<VariableScope, Declaration> indexDeclarations(List<Declaration> declarations) {
        Map<VariableScope, Declaration> index = new HashMap<>();
        for (Declaration declaration : declarations) {
            // Compose container values are outputs, not inputs to Compose interpolation or host lookups.
            if (declaration.example() || declaration.serviceIdentifier() != null) {
                continue;
            }
            String directory = parentPath(declaration.path());
            String scope = ".env".equalsIgnoreCase(fileName(declaration.path())) || declaration.profile() != null
                    ? directoryScope(directory) : declaration.path();
            index.put(new VariableScope(scope, declaration.name(), declaration.profile()), declaration);
        }
        return index;
    }

    private Declaration findDeclaration(Reference reference, Map<VariableScope, Declaration> declarations) {
        if (reference.serviceIdentifier() == null) {
            Declaration local = declarations.get(new VariableScope(reference.path(), reference.name(), reference.profile()));
            if (local != null) {
                return local;
            }
        }
        String directory = parentPath(reference.path());
        while (true) {
            String scope = directoryScope(directory);
            if (reference.profile() != null) {
                Declaration profiled = declarations.get(new VariableScope(scope, reference.name(), reference.profile()));
                if (profiled != null) {
                    return profiled;
                }
            }
            Declaration common = declarations.get(new VariableScope(scope, reference.name(), null));
            if (common != null || directory.isEmpty()) {
                return common;
            }
            directory = parentPath(directory);
        }
    }

    private String directoryScope(String directory) {
        return directory.isEmpty() ? "" : directory + "/";
    }

    private FileScanResult yamlError(String path, String format) {
        return new FileScanResult(List.of(fileFinding(
                "ENVIRONMENT.PARSE_ERROR", "Environment YAML Parse Error", FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW, format + " could not be safely parsed for environment analysis.",
                "Upload valid YAML without unsupported tags or aliases.", path, null, null
        )), List.of(), List.of(), List.of(), true);
    }

    private LoaderOptions yamlOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(MAX_ALIASES);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setCodePointLimit(MAX_CONTENT_LENGTH);
        options.setTagInspector(tag -> ALLOWED_TAGS.contains(tag.getValue()));
        return options;
    }

    private ParsedYaml parseYaml(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException();
        }
        LoaderOptions options = yamlOptions();

        Yaml nodeYaml = new Yaml(options);
        List<Node> nodes = new ArrayList<>();
        for (Node node : nodeYaml.composeAll(new StringReader(content))) {
            nodes.add(node);
            if (nodes.size() > 1) {
                throw new IllegalArgumentException();
            }
        }
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException();
        }

        Map<String, Integer> lines = new HashMap<>();
        IdentityHashMap<Node, Boolean> visited = new IdentityHashMap<>();
        int[] aliases = {0};
        walkYaml(nodes.get(0), "", lines, visited, aliases, 0);
        Object root = new Yaml(new SafeConstructor(options)).load(content);
        return new ParsedYaml(root, lines);
    }

    private void walkYaml(Node node, String path, Map<String, Integer> lines,
                          IdentityHashMap<Node, Boolean> visited, int[] aliases, int depth) {
        if (node == null || depth > MAX_NESTING_DEPTH || node.isTwoStepsConstruction()
                || !ALLOWED_TAGS.contains(node.getTag().getValue())) {
            throw new IllegalArgumentException();
        }
        if (visited.put(node, Boolean.TRUE) != null) {
            aliases[0]++;
            if (aliases[0] > MAX_ALIASES) {
                throw new IllegalArgumentException();
            }
            return;
        }
        if (lines != null) {
            lines.putIfAbsent(path, yamlLine(node));
        }
        if (node instanceof MappingNode mappingNode) {
            Set<String> keys = new LinkedHashSet<>();
            for (NodeTuple tuple : mappingNode.getValue()) {
                if (!(tuple.getKeyNode() instanceof ScalarNode scalar) || !keys.add(scalar.getValue())
                        || !ALLOWED_TAGS.contains(scalar.getTag().getValue())) {
                    throw new IllegalArgumentException();
                }
                String key = scalar.getValue();
                String childPath = lines == null ? "" : path.isEmpty() ? key : path + "." + key;
                if (lines != null) {
                    lines.putIfAbsent(childPath, yamlLine(scalar));
                }
                walkYaml(tuple.getValueNode(), childPath, lines, visited, aliases, depth + 1);
            }
        } else if (node instanceof SequenceNode sequenceNode) {
            for (int index = 0; index < sequenceNode.getValue().size(); index++) {
                walkYaml(sequenceNode.getValue().get(index), lines == null ? "" : path + "[" + index + "]", lines,
                        visited, aliases, depth + 1);
            }
        }
    }

    private int yamlLine(Node node) {
        return node.getStartMark() == null ? 1 : node.getStartMark().getLine() + 1;
    }

    private Map<String, Object> stringKeyedMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                return null;
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private String singleComposeProfile(Object value) {
        String profile = value instanceof List<?> list && list.size() == 1 ? text(list.get(0)) : text(value);
        return profile != null && SIMPLE_PROFILE.matcher(profile).matches() ? profile : null;
    }

    private String resolveRelativePath(String composePath, String rawPath) {
        String path = rawPath.trim().replace('\\', '/');
        if (path.isEmpty() || path.startsWith("/") || path.matches("^[A-Za-z]:.*")) {
            return null;
        }
        String base = parentPath(composePath);
        List<String> parts = new ArrayList<>();
        if (!base.isEmpty()) {
            Collections.addAll(parts, base.split("/"));
        }
        for (String part : path.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (parts.isEmpty()) {
                    return null;
                }
                parts.remove(parts.size() - 1);
                continue;
            }
            if (part.isBlank() || part.chars().anyMatch(Character::isISOControl) || part.contains(":") || part.contains("*")
                    || part.contains("?") || part.contains("<") || part.contains(">") || part.contains("|")) {
                return null;
            }
            parts.add(part);
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    private String parentPath(String path) {
        int separator = path.lastIndexOf('/');
        return separator < 0 ? "" : path.substring(0, separator);
    }

    private String fileName(String path) {
        int separator = path.lastIndexOf('/');
        return separator < 0 ? path : path.substring(separator + 1);
    }

    private boolean isDotenvFileName(String fileName) {
        return isNamedDotenvFile(fileName) || fileName.toLowerCase(Locale.ROOT).endsWith(".env");
    }

    private boolean isNamedDotenvFile(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return ".env".equals(lower) || lower.startsWith(".env.");
    }

    private boolean isExampleFileName(String path) {
        String fileName = fileName(path).toLowerCase(Locale.ROOT);
        return fileName.startsWith(".env.") && fileName.endsWith(".example");
    }

    private String dotenvProfile(String path) {
        String fileName = fileName(path);
        if (!fileName.toLowerCase(Locale.ROOT).startsWith(".env.") || isExampleFileName(path)) {
            return null;
        }
        String suffix = fileName.substring(5);
        return SIMPLE_PROFILE.matcher(suffix).matches() ? suffix : null;
    }

    private boolean isSpringFile(String fileName) {
        return fileName.startsWith("application.") || fileName.startsWith("application-");
    }

    private String springFileProfile(String path) {
        String fileName = fileName(path);
        if (fileName.toLowerCase(Locale.ROOT).startsWith("application-")) {
            return fileName.substring("application-".length(), fileName.lastIndexOf('.'));
        }
        return null;
    }

    private boolean hasSourceExtension(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".java") || lower.endsWith(".js") || lower.endsWith(".jsx")
                || lower.endsWith(".ts") || lower.endsWith(".tsx") || lower.endsWith(".py");
    }

    private int propertySeparator(String line) {
        int equals = line.indexOf('=');
        int colon = line.indexOf(':');
        if (equals < 0) {
            return colon;
        }
        if (colon < 0) {
            return equals;
        }
        return Math.min(equals, colon);
    }

    private int line(Map<String, Integer> lines, String path) {
        return lines.getOrDefault(path, 1);
    }

    private String text(Object value) {
        return value instanceof String string ? string : null;
    }

    private boolean isValidDotenvValue(String rawValue) {
        if (rawValue.isEmpty()) {
            return true;
        }
        char first = rawValue.charAt(0);
        if (first != '\'' && first != '"') {
            return true;
        }
        int closing = closingQuote(rawValue, first);
        if (closing < 0 || closing + 1 == rawValue.length()) {
            return closing >= 0;
        }
        String tail = rawValue.substring(closing + 1);
        return Character.isWhitespace(tail.charAt(0)) && tail.stripLeading().startsWith("#");
    }

    private int closingQuote(String value, char quote) {
        for (int index = 1; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\\' && quote == '"' && index + 1 < value.length()) {
                index++;
                continue;
            }
            if (current == quote) {
                return index;
            }
        }
        return -1;
    }

    private String normalizedDotenvValue(String rawValue) {
        String trimmed = rawValue.trim();
        if (trimmed.isEmpty() || (trimmed.startsWith("#") && Character.isWhitespace(rawValue.charAt(0)))) {
            return "";
        }
        char first = trimmed.charAt(0);
        if (first == '\'' || first == '"') {
            int closing = closingQuote(trimmed, first);
            return closing < 0 ? "" : trimmed.substring(1, closing);
        }
        for (int index = 1; index < rawValue.length(); index++) {
            if (rawValue.charAt(index) == '#' && Character.isWhitespace(rawValue.charAt(index - 1))) {
                return rawValue.substring(0, index).trim();
            }
        }
        return rawValue.trim();
    }

    private void addFinding(List<Finding> findings, Finding finding, boolean[] limitReached) {
        if (limitReached[0]) {
            return;
        }
        if (findings.size() >= MAX_FINDINGS_PER_FILE) {
            limitReached[0] = true;
            return;
        }
        findings.add(finding);
    }

    private final class FindingBudget {
        private final List<Finding> findings = new ArrayList<>();
        private final Map<String, Integer> fileCounts = new HashMap<>();
        private final Map<String, Integer> lastFileIndex = new HashMap<>();
        private final Set<String> limitedPaths = new LinkedHashSet<>();
        private boolean projectLimited;

        private void add(Finding finding) {
            String path = finding.getFilePath();
            if (path == null) {
                append(finding);
            } else if ("ENVIRONMENT.LIMIT".equals(finding.getRuleId())
                    || fileCounts.getOrDefault(path, 0) >= MAX_FINDINGS_PER_FILE) {
                markFileLimited(path);
            } else if (!limitedPaths.contains(path)) {
                append(finding);
            }
        }

        private void markFileLimited(String path) {
            if (!limitedPaths.add(path)) {
                return;
            }
            Finding notice = fileLimitFinding(path);
            if (fileCounts.getOrDefault(path, 0) >= MAX_FINDINGS_PER_FILE) {
                findings.set(lastFileIndex.get(path), notice);
            } else {
                append(notice);
            }
        }

        private void append(Finding finding) {
            if (findings.size() >= MAX_TOTAL_FINDINGS) {
                projectLimited = true;
                return;
            }
            if (finding.getFilePath() != null) {
                fileCounts.merge(finding.getFilePath(), 1, Integer::sum);
                lastFileIndex.put(finding.getFilePath(), findings.size());
            }
            findings.add(finding);
        }

        private List<Finding> finish() {
            if (projectLimited) {
                findings.set(findings.size() - 1, summaryFinding(
                        "ENVIRONMENT.LIMIT", "Environment Analysis Limit", FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW, "The project exceeded the environment finding limit; coverage is incomplete.",
                        "Resubmit a smaller group of project files to see the remaining findings."
                ));
            }
            return findings;
        }
    }

    private Finding fileFinding(String ruleId, String name, String status, String severity,
                                String explanation, String action, String path, Integer line,
                                String evidence) {
        Finding finding = summaryFinding(ruleId, name, status, severity, explanation, action, evidence);
        finding.setFilePath(path);
        finding.setLineNumber(line);
        return finding;
    }

    private Finding summaryForFile(String ruleId, String name, String status, String severity,
                                   String explanation, String action, String path) {
        Finding finding = summaryFinding(ruleId, name, status, severity, explanation, action);
        finding.setFilePath(path);
        return finding;
    }

    private Finding summaryFinding(String ruleId, String name, String status, String severity,
                                   String explanation, String action) {
        return summaryFinding(ruleId, name, status, severity, explanation, action, null);
    }

    private Finding summaryFinding(String ruleId, String name, String status, String severity,
                                   String explanation, String action, String evidence) {
        return new Finding(
                ruleId,
                "ENVIRONMENT",
                name,
                status,
                severity,
                explanation,
                action,
                action,
                null,
                null,
                evidence,
                LIMITATIONS
        );
    }

    private enum Format {
        DOTENV, COMPOSE, SPRING_PROPERTIES, SPRING_YAML, DOCKERFILE
    }

    public enum RefKind {
        PLAIN, DEFAULT, REQUIRED, UNRESOLVED
    }

    public record EnvironmentAnalysisResult(
            List<Finding> findings,
            Map<String, FileAnalysisStatus> fileStatuses,
            List<Declaration> declarations,
            List<Reference> references,
            List<EnvFileReference> envFileReferences,
            int supportedFiles,
            int dotenvFiles,
            int exampleFiles,
            int composeFiles
    ) {
        public EnvironmentAnalysisResult {
            findings = List.copyOf(findings);
            fileStatuses = Collections.unmodifiableMap(new LinkedHashMap<>(fileStatuses));
            declarations = List.copyOf(declarations);
            references = List.copyOf(references);
            envFileReferences = List.copyOf(envFileReferences);
        }
    }

    public record Declaration(
            String name,
            String path,
            int line,
            boolean empty,
            boolean example,
            String profile,
            String serviceIdentifier
    ) {
    }

    public record Reference(
            String name,
            String path,
            int line,
            RefKind kind,
            boolean requiresNonEmpty,
            String profile,
            String serviceIdentifier
    ) {
    }

    public record EnvFileReference(
            String path,
            int line,
            String serviceIdentifier,
            boolean required,
            boolean dynamic,
            String resolvedPath
    ) {
    }

    private record FileScanResult(
            List<Finding> findings,
            List<Declaration> declarations,
            List<Reference> references,
            List<EnvFileReference> envFileReferences,
            boolean incomplete
    ) {
    }

    private record ParsedYaml(Object root, Map<String, Integer> lines) {
    }

    private record VariableScope(String scope, String name, String profile) {
    }

    private record ReferenceLocation(String name, String path, String profile, String service) {
    }
}
