package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class SecretDetectionService {
    private static final Pattern CHECKOUT_TOGGLE = Pattern.compile("\\h*persist-credentials\\h*:\\h*(?:false|true)\\h*(?:#.*)?");
    public static final int MAX_CONTENT_LENGTH = 512_000;
    public static final int MAX_LINES = 10_000;
    public static final int MAX_LINE_LENGTH = 2_000;
    public static final int MAX_FINDINGS_PER_FILE = 40;

    private static final Pattern AWS_ACCESS_KEY_ID = Pattern.compile(
            "(?<![A-Za-z0-9])(?:AKIA|ASIA)[A-Z0-9]{16}(?![A-Za-z0-9])"
    );
    private static final Pattern GITHUB_PAT = Pattern.compile(
            "(?<![A-Za-z0-9_])(?:gh[pousr]_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{40,80})(?![A-Za-z0-9_])"
    );
    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"
    );
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(?:jdbc:[a-z0-9]+:)?"
                    + "(?:postgres(?:ql)?|mysql|mariadb|mongodb(?:\\+srv)?|redis|rediss|amqp|amqps|https?|ftp)"
                     + "://[^\\s/@:]*:[^\\s/@]+@"
    );
    private static final Pattern FALLBACK_EXPRESSION = Pattern.compile(
            "\\$\\{([A-Za-z_][A-Za-z0-9_.-]{1,80})(?::-|:|-)([^}]{0,200})\\}"
    );
    private static final Pattern DOCKERFILE_DIRECTIVE = Pattern.compile("(?i)^(ENV|ARG|RUN)\\s+(.*)$");
    private static final Pattern VARIABLE_EXPRESSION = Pattern.compile(
            "\\$\\{[^}]{1,200}\\}|\\$\\([^)]{1,200}\\)"
    );
    private static final Pattern STANDALONE_SHELL_VARIABLE = Pattern.compile(
            "(?<![A-Za-z0-9_])\\$[A-Za-z_][A-Za-z0-9_]*"
    );
    private static final Pattern ANY_SHELL_VARIABLE = Pattern.compile(
            "\\$[A-Za-z_][A-Za-z0-9_]*"
    );
    private static final Pattern SECRET_STORE_REFERENCE = Pattern.compile(
            "(?i)(?:secrets\\.[A-Za-z_][A-Za-z0-9_.-]*|System\\.getenv|process\\.env|os\\.environ)"
    );
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)^(?:changeme|change_me|change-me|example|sample|placeholder|dummy|redacted|"
                    + "xxx+|<[^>]{0,80}>|\\$\\{.*\\}|\\{\\{.*\\}\\}|"
                    + "\\$[A-Za-z_][A-Za-z0-9_]*|os\\.environ.*|process\\.env.*|System\\.getenv.*)$"
    );
    private static final Pattern EXPLICIT_PLACEHOLDER_HINT = Pattern.compile(
            "(?i)^(?:your|test)[_-]?(?:password|passwd|pwd|secret|token|api[_-]?key|key)"
                    + "[_-]?(?:here|value|placeholder|goes)$"
    );
    private static final Pattern EXAMPLE_PLACEHOLDER_HINT = Pattern.compile(
            "(?i)^(?:your|test)[_-]?(?:password|passwd|pwd|secret|token|api[_-]?key|key)$"
    );
    private static final Pattern EXAMPLE_FILE = Pattern.compile(
            "(?i)(?:^|/)(?:examples?|samples?|templates?)/|\\.(?:example|sample|template)(?:\\.[^/]*)?$"
                    + "|(?:^|/)(?:example|sample|template)[.-]"
    );
    private static final Pattern PASSWORD_KEY = Pattern.compile(
            "(?i)(password|passwd|pwd|passphrase|client[._-]?secret|credentials?|secret)"
    );
    private static final Pattern API_TOKEN_KEY = Pattern.compile(
            "(?i)(api[._-]?key|apikey|access[._-]?token|auth[._-]?token|bearer[._-]?token|refresh[._-]?token|private[._-]?token|token)"
    );
    private static final Pattern AWS_SECRET_KEY = Pattern.compile(
            "(?i)(aws[._-]?secret[._-]?(?:access[._-]?)?key|secret[._-]?access[._-]?key)"
    );
    private static final Pattern AWS_ACCESS_KEY_KEY = Pattern.compile(
            "(?i)(aws[._-]?access[._-]?key[._-]?id|access[._-]?key[._-]?id)"
    );

    private static final List<String> LIMITATIONS = List.of(
            "Raw credential values are never returned.",
            "Static pattern detection does not prove that a credential is valid or active.",
            "References to external secret stores are not resolved and are reported as not checked.",
            "Structured documents are scanned line by line with a bounded assignment parser rather than fully parsed.",
            "Quoted keys and multiple assignments on one line are scanned where they can be separated reliably.",
            "Supported formats include .env variants, application.properties, YAML and JSON configuration, Dockerfile variants, Compose files, GitHub Actions workflows, and common Java, JavaScript, TypeScript, Python, and shell sources.",
            "Binary, unsupported, and non-text files are not scanned.",
            "A successful scan does not imply that the project is production-ready."
    );

    public ScanResult scan(String path, ProjectFileType type, String content) {
        List<Finding> findings = new ArrayList<>();
        boolean supported = supports(path, type);
        if (!supported) {
            return new ScanResult(false, false, false, false, findings);
        }

        String source = content == null ? "" : content;
        boolean truncated = source.length() > MAX_CONTENT_LENGTH;
        if (truncated) {
            source = source.substring(0, MAX_CONTENT_LENGTH);
        }
        source = source.replace("\r\n", "\n").replace('\r', '\n');

        String[] lines = source.split("\n", -1);
        int lineLimit = Math.min(lines.length, MAX_LINES);
        truncated = truncated || lines.length > MAX_LINES;
        boolean referencesSeen = false;
        boolean[] findingLimitReached = {false};

        for (int index = 0; index < lineLimit; index++) {
            String line = lines[index];
            if (line.length() > MAX_LINE_LENGTH) {
                line = line.substring(0, MAX_LINE_LENGTH);
                truncated = true;
            }
            int lineNumber = index + 1;
            if (isComment(line) || line.isBlank()) {
                continue;
            }

            Matcher pem = PEM_PRIVATE_KEY.matcher(line);
            if (pem.find()) {
                addFinding(findings, ruleFinding("SECRET-005", "PEM Private Key Material", FindingStatus.FAIL,
                        FindingSeverity.HIGH, "A PEM private key marker was found in a supported text file.",
                        "Remove embedded key material and inject the key from a secret manager at runtime.",
                        path, lineNumber, "private-key-material"), findingLimitReached);
                continue;
            }

            Matcher github = GITHUB_PAT.matcher(line);
            if (github.find()) {
                addFinding(findings, ruleFinding("SECRET-004", "GitHub Personal Access Token", FindingStatus.FAIL,
                        FindingSeverity.HIGH, "A recognizable GitHub personal access token pattern was found.",
                        "Revoke the token, remove it from source control, and use a scoped secret reference.",
                        path, lineNumber, "github-token"), findingLimitReached);
                continue;
            }

            Matcher aws = AWS_ACCESS_KEY_ID.matcher(line);
            if (aws.find()) {
                addFinding(findings, ruleFinding("SECRET-002", "AWS Access Key Identifier", FindingStatus.FAIL,
                        FindingSeverity.HIGH, "A recognizable AWS access key identifier was found.",
                        "Rotate the key, remove it from source control, and use a managed credential source.",
                        path, lineNumber, "aws-access-key-id"), findingLimitReached);
                continue;
            }

            Matcher url = URL_CREDENTIALS.matcher(line);
            if (url.find()) {
                String userinfo = userinfo(url.group());
                if (containsAnyVariableExpression(userinfo)) {
                    referencesSeen = true;
                } else if (!isPlaceholder(credentialPart(userinfo), path)) {
                    addFinding(findings, ruleFinding("SECRET-006", "Credentials In Connection URL", FindingStatus.FAIL,
                            FindingSeverity.HIGH, "A connection URL contains literal user credentials.",
                            "Move credentials to runtime secret references and rotate exposed values.",
                            path, lineNumber, "connection-url"), findingLimitReached);
                }
            }

            Matcher fallback = FALLBACK_EXPRESSION.matcher(line);
            while (fallback.find()) {
                String key = fallback.group(1);
                String value = literalValue(fallback.group(2));
                if (isSensitiveKey(key) && isLiteral(value, path)) {
                    if (!isCoveredComposeAssignment(type, line, key)) {
                        addFinding(findings, ruleFinding("SECRET-007", "Sensitive Environment Fallback", FindingStatus.FAIL,
                                FindingSeverity.HIGH, "A sensitive environment expression contains a literal fallback value.",
                                "Remove the literal fallback and inject the value from a secret manager at runtime.",
                                path, lineNumber, "environment-fallback"), findingLimitReached);
                    }
                } else if (isSensitiveKey(key) || containsAnyVariableExpression(value)) {
                    referencesSeen = true;
                }
            }

            if (containsReference(line) && isSensitiveLine(line)) {
                referencesSeen = true;
            }

            for (Assignment assignment : assignments(line, type)) {
                String key = assignment.key();
                String value = assignment.value();
                // A GitHub Actions checkout boolean controls persistence; it is not the credential itself.
                if (type == ProjectFileType.CI_CONFIG && ("/" + path).contains("/.github/workflows/")
                        && "persist-credentials".equals(key) && CHECKOUT_TOGGLE.matcher(line).matches()) {
                    continue;
                }
                if (value.isEmpty()) {
                    continue;
                }
                if (!isLiteral(value, path)) {
                    if (isSensitiveKey(key) && containsAnyVariableExpression(value)) {
                        referencesSeen = true;
                    }
                    continue;
                }
                if (isCoveredComposeAssignment(type, line, key)) {
                    continue;
                }

                if (isDockerfileType(type)) {
                    addFinding(findings, ruleFinding("SECRET-008", "Dockerfile Hardcoded Secret", FindingStatus.FAIL,
                            FindingSeverity.HIGH, "A Dockerfile ENV, ARG, or RUN instruction assigns a literal sensitive value.",
                            "Remove the literal value, pass runtime secrets at run time, and use BuildKit secret mounts for build-time secrets instead of sensitive build arguments.",
                            path, lineNumber, "dockerfile-instruction"), findingLimitReached);
                } else if (AWS_SECRET_KEY.matcher(key).find() || AWS_ACCESS_KEY_KEY.matcher(key).find()) {
                    addFinding(findings, ruleFinding("SECRET-002", "AWS Credential Assignment", FindingStatus.FAIL,
                            FindingSeverity.HIGH, "An AWS credential key is assigned a literal value.",
                            "Rotate the credential and inject it from an AWS credential provider.",
                            path, lineNumber, "aws-credential"), findingLimitReached);
                } else if (PASSWORD_KEY.matcher(key).find()) {
                    addFinding(findings, ruleFinding("SECRET-001", "Hardcoded Password Or Secret", FindingStatus.FAIL,
                            FindingSeverity.HIGH, "A password-like configuration key is assigned a literal value.",
                            "Remove the literal value and inject it from a secret manager at runtime.",
                            path, lineNumber, "password-or-secret"), findingLimitReached);
                } else if (API_TOKEN_KEY.matcher(key).find()) {
                    addFinding(findings, ruleFinding("SECRET-003", "Hardcoded API Key Or Token", FindingStatus.FAIL,
                            FindingSeverity.HIGH, "An API key or token key is assigned a literal value.",
                            "Revoke the credential and inject a new value from a secret manager at runtime.",
                            path, lineNumber, "api-key-or-token"), findingLimitReached);
                }
            }
        }

        return new ScanResult(true, referencesSeen, truncated, findingLimitReached[0], findings);
    }

    public boolean supports(String path, ProjectFileType type) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String normalized = path.toLowerCase(Locale.ROOT);
        String fileName = normalized.contains("/")
                ? normalized.substring(normalized.lastIndexOf('/') + 1)
                : normalized;
        if (fileName.equals(".env") || fileName.startsWith(".env.")) {
            return true;
        }
        if (type == ProjectFileType.DOCKERFILE || type == ProjectFileType.COMPOSE
                || type == ProjectFileType.CONFIG || type == ProjectFileType.SOURCE
                || type == ProjectFileType.CI_CONFIG) {
            return true;
        }
        return normalized.endsWith(".json") || normalized.endsWith(".yaml")
                || normalized.endsWith(".yml") || normalized.endsWith(".properties")
                || normalized.endsWith(".sh") || normalized.endsWith(".bash")
                || normalized.endsWith(".zsh");
    }

    private void addFinding(List<Finding> findings, Finding finding, boolean[] limitReached) {
        if (findings.size() >= MAX_FINDINGS_PER_FILE) {
            limitReached[0] = true;
            return;
        }
        findings.add(finding);
    }

    private Finding ruleFinding(String ruleId, String name, String status, String severity,
                                String explanation, String remediation, String path,
                                int lineNumber, String category) {
        return new Finding(
                ruleId,
                "SECRETS",
                name,
                status,
                severity,
                explanation,
                remediation,
                remediation,
                path,
                lineNumber,
                category + " (value withheld)",
                LIMITATIONS
        );
    }

    private List<Assignment> assignments(String line, ProjectFileType type) {
        List<Assignment> result = new ArrayList<>();
        if (line == null || line.isBlank()) {
            return result;
        }
        if (!isDockerfileType(type)) {
            return parseGenericAssignments(line);
        }
        Matcher directive = DOCKERFILE_DIRECTIVE.matcher(line.stripLeading());
        if (!directive.matches()) {
            return result;
        }
        String instruction = directive.group(1).toUpperCase(Locale.ROOT);
        String remainder = directive.group(2);
        if ("RUN".equals(instruction)) {
            return parseGenericAssignments(remainder);
        }
        return parseDockerAssignments(remainder);
    }

    private List<Assignment> parseDockerAssignments(String text) {
        List<Assignment> result = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            index = skipDockerSeparators(text, index);
            if (index >= text.length()) {
                break;
            }
            int keyStart = index;
            while (index < text.length() && isKeyPart(text.charAt(index)) && text.charAt(index) != '=') {
                index++;
            }
            String key = text.substring(keyStart, index);
            if (!isLikelyKey(key)) {
                index++;
                continue;
            }
            if (index < text.length() && text.charAt(index) == '=') {
                index++;
            }
            ValueToken valueToken = readValue(text, index);
            if (!valueToken.value().isEmpty()) {
                result.add(new Assignment(key, valueToken.value()));
            }
            index = valueToken.next();
        }
        return result;
    }

    private List<Assignment> parseGenericAssignments(String text) {
        List<Assignment> result = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (current == '$') {
                if (index + 1 < text.length() && (text.charAt(index + 1) == '{' || text.charAt(index + 1) == '(')) {
                    char open = text.charAt(index + 1);
                    index = readExpression(text, index, open, open == '{' ? '}' : ')').next();
                } else {
                    index++;
                    while (index < text.length() && isKeyPart(text.charAt(index))) {
                        index++;
                    }
                }
                continue;
            }
            if (isQuote(current)) {
                ValueToken keyToken = readQuoted(text, index);
                String key = keyToken.value();
                index = keyToken.next();
                int separator = skipWhitespace(text, index);
                if (separator >= text.length() || (text.charAt(separator) != ':' && text.charAt(separator) != '=')) {
                    continue;
                }
                ValueToken valueToken = readValue(text, separator + 1);
                if (isLikelyKey(key) && !valueToken.value().isEmpty()) {
                    result.add(new Assignment(key, valueToken.value()));
                }
                index = valueToken.next();
                continue;
            }
            if (Character.isLetter(current) && (index == 0 || !isKeyPart(text.charAt(index - 1)))) {
                int keyStart = index;
                while (index < text.length() && isKeyPart(text.charAt(index))) {
                    index++;
                }
                String key = text.substring(keyStart, index);
                int separator = skipWhitespace(text, index);
                if (separator < text.length() && (text.charAt(separator) == ':' || text.charAt(separator) == '=')) {
                    ValueToken valueToken = readValue(text, separator + 1);
                    if (isLikelyKey(key) && !valueToken.value().isEmpty()) {
                        result.add(new Assignment(key, valueToken.value()));
                    }
                    index = valueToken.next();
                    continue;
                }
                continue;
            }
            index++;
        }
        return result;
    }

    private ValueToken readValue(String text, int start) {
        int index = skipWhitespace(text, start);
        if (index >= text.length()) {
            return new ValueToken("", index);
        }
        char first = text.charAt(index);
        if (isQuote(first)) {
            return readQuoted(text, index);
        }
        if (first == '$' && index + 1 < text.length()) {
            char next = text.charAt(index + 1);
            if (next == '{' || next == '(') {
                return readExpression(text, index, next, next == '{' ? '}' : ')');
            }
        }
        int valueStart = index;
        while (index < text.length() && !Character.isWhitespace(text.charAt(index))
                && text.charAt(index) != ',' && text.charAt(index) != ';'
                && text.charAt(index) != '}' && text.charAt(index) != ']') {
            index++;
        }
        return new ValueToken(text.substring(valueStart, index), index);
    }

    private ValueToken readQuoted(String text, int start) {
        char quote = text.charAt(start);
        StringBuilder value = new StringBuilder();
        int index = start + 1;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (current == '\\' && index + 1 < text.length()) {
                value.append(text.charAt(index + 1));
                index += 2;
                continue;
            }
            if (current == quote) {
                index++;
                break;
            }
            value.append(current);
            index++;
        }
        return new ValueToken(value.toString(), index);
    }

    private ValueToken readExpression(String text, int start, char open, char close) {
        int depth = 0;
        int index = start;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (current == open) {
                depth++;
            } else if (current == close) {
                depth--;
                if (depth == 0) {
                    index++;
                    break;
                }
            }
            index++;
        }
        return new ValueToken(text.substring(start, index), index);
    }

    private int skipWhitespace(String text, int index) {
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private int skipDockerSeparators(String text, int index) {
        while (index < text.length() && (Character.isWhitespace(text.charAt(index)) || text.charAt(index) == ',')) {
            index++;
        }
        return index;
    }

    private boolean isQuote(char value) {
        return value == '"' || value == '\'' || value == '`';
    }

    private boolean isKeyPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '.' || value == '-';
    }

    private boolean isLikelyKey(String key) {
        return key != null && key.length() >= 2 && Character.isLetter(key.charAt(0));
    }

    private String literalValue(String raw) {
        String value = raw == null ? "" : raw.strip();
        int inlineComment = value.indexOf(" #");
        if (inlineComment >= 0) {
            value = value.substring(0, inlineComment).stripTrailing();
        }
        if (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).stripTrailing();
        }
        if (value.length() >= 2 && isQuote(value.charAt(0)) && value.charAt(value.length() - 1) == value.charAt(0)) {
            value = value.substring(1, value.length() - 1);
        }
        return value.strip();
    }

    private boolean isLiteral(String value, String path) {
        return value != null && !value.isEmpty() && !containsReference(value) && !isPlaceholder(value, path);
    }

    private boolean isPlaceholder(String value, String path) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        if (PLACEHOLDER.matcher(value).matches() || EXPLICIT_PLACEHOLDER_HINT.matcher(value).matches()) {
            return true;
        }
        return EXAMPLE_PLACEHOLDER_HINT.matcher(value).matches() && isExampleFile(path);
    }

    private boolean isExampleFile(String path) {
        return path != null && EXAMPLE_FILE.matcher(path.toLowerCase(Locale.ROOT)).find();
    }

    private boolean containsReference(String value) {
        if (value == null) {
            return false;
        }
        return VARIABLE_EXPRESSION.matcher(value).find()
                || STANDALONE_SHELL_VARIABLE.matcher(value).find()
                || SECRET_STORE_REFERENCE.matcher(value).find();
    }

    private boolean containsAnyVariableExpression(String value) {
        if (value == null) {
            return false;
        }
        return VARIABLE_EXPRESSION.matcher(value).find()
                || ANY_SHELL_VARIABLE.matcher(value).find()
                || SECRET_STORE_REFERENCE.matcher(value).find();
    }

    private boolean isSensitiveLine(String line) {
        for (Assignment assignment : assignments(line, ProjectFileType.OTHER)) {
            if (isSensitiveKey(assignment.key())) {
                return true;
            }
        }
        Matcher fallback = FALLBACK_EXPRESSION.matcher(line);
        while (fallback.find()) {
            if (isSensitiveKey(fallback.group(1))) {
                return true;
            }
        }
        return false;
    }

    private boolean isSensitiveKey(String key) {
        return PASSWORD_KEY.matcher(key).find()
                || API_TOKEN_KEY.matcher(key).find()
                || AWS_SECRET_KEY.matcher(key).find()
                || AWS_ACCESS_KEY_KEY.matcher(key).find();
    }

    private boolean isDockerfileType(ProjectFileType type) {
        return type == ProjectFileType.DOCKERFILE;
    }

    private boolean isComposeType(ProjectFileType type) {
        return type == ProjectFileType.COMPOSE;
    }

    private boolean isCoveredComposeAssignment(ProjectFileType type, String line, String key) {
        if (!isComposeType(type) || !isSensitiveKey(key)) {
            return false;
        }
        for (Assignment assignment : assignments(line, type)) {
            if (key.equalsIgnoreCase(assignment.key())) {
                return true;
            }
        }
        return false;
    }

    private String userinfo(String matchedUrl) {
        int scheme = matchedUrl.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        String remainder = matchedUrl.substring(scheme + 3);
        int at = remainder.indexOf('@');
        return at < 0 ? remainder : remainder.substring(0, at);
    }

    private String credentialPart(String userinfo) {
        int colon = userinfo.indexOf(':');
        return colon < 0 ? "" : userinfo.substring(colon + 1);
    }

    private boolean isComment(String line) {
        String stripped = line.stripLeading();
        return stripped.startsWith("#") || stripped.startsWith("//") || stripped.startsWith("/*")
                || stripped.startsWith("*") || stripped.startsWith("-- ") || stripped.startsWith(";");
    }

    private record Assignment(String key, String value) {
    }

    private record ValueToken(String value, int next) {
    }

    public record ScanResult(
            boolean supported,
            boolean referencesSeen,
            boolean truncated,
            boolean findingLimitReached,
            List<Finding> findings
    ) {
        public ScanResult {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }
}
