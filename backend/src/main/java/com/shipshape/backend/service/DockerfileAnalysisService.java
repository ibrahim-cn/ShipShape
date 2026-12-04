package com.shipshape.backend.service;

import com.shipshape.backend.dto.DockerfileAnalysisResponse;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.exception.BadRequestException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class DockerfileAnalysisService {

    static final int MAX_CONTENT_LENGTH = 100_000;
    private static final int MAX_HEALTHCHECK_CHARS = 4_096;
    private static final int MAX_HEALTHCHECK_TOKENS = 128;
    private static final Set<String> HEALTHCHECK_FLAGS = Set.of("interval", "timeout", "start-period", "start-interval", "retries");
    private static final String CATEGORY = "DOCKERFILE";
    private static final String BASE_LIMITATION =
            "Dockerfile instructions are parsed as text; no image build, container execution, shell command, or network lookup is performed.";

    private static final Set<String> KNOWN_KEYWORDS = Set.of(
            "ADD", "ARG", "CMD", "COPY", "ENTRYPOINT", "ENV", "EXPOSE", "FROM", "HEALTHCHECK",
            "LABEL", "MAINTAINER", "ONBUILD", "RUN", "SHELL", "STOPSIGNAL", "USER", "VOLUME", "WORKDIR"
    );

    private static final Pattern REMOTE_SOURCE = Pattern.compile("https?://|git@", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARCHIVE_SOURCE = Pattern.compile(
            "\\.(tar|tar\\.gz|tgz|tar\\.bz2|tbz2|zip)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BROAD_MODE = Pattern.compile("0*[0-7]?777|(?:a|ugo)?[+=]rwx");
    private static final Pattern ASSIGNMENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*=");
    private static final Set<String> COMMAND_PREFIXES = Set.of(
            "then", "do", "else", "elif", "if", "while", "until", "!", "{", "time", "exec", "command", "builtin", "env");
    private static final Pattern PORTABLE_COPY_SOURCE = Pattern.compile("[A-Za-z0-9._/-]+");

    public DockerfileAnalysisResponse analyze(String content) {
        return analyze(null, content, false);
    }

    public DockerfileAnalysisResponse analyze(String filePath, String content) {
        return analyze(filePath, content, false);
    }

    public DockerfileAnalysisResponse analyze(String filePath, String content, boolean dockerIgnoreAvailable) {
        validateContent(content);

        List<Instruction> instructions = parseInstructions(content);
        List<Stage> stages = parseStages(instructions);
        List<Finding> findings = new ArrayList<>();

        findings.add(checkFromInstruction(stages, filePath));
        findings.add(checkBaseImageVersion(stages, filePath));
        findings.add(checkContainerUser(stages, filePath));
        findings.add(checkWorkingDirectory(stages, filePath));
        findings.add(checkStartupCommand(stages, filePath));
        findings.add(checkCopyAndAdd(instructions, dockerIgnoreAvailable, filePath));
        findings.add(checkDangerousPermissions(instructions, filePath));
        findings.add(checkHealthcheck(stages, filePath));

        Finding unsupportedSyntaxFinding = checkUnsupportedSyntax(instructions, filePath);
        if (unsupportedSyntaxFinding != null) {
            findings.add(unsupportedSyntaxFinding);
        }

        return new DockerfileAnalysisResponse(FindingStatus.aggregate(findings), findings);
    }

    /** Literal project inputs only. Never evaluates build arguments or cross-stage/remote sources. */
    CopyInputs readCopyInputs(String content) {
        if (content == null || content.isBlank() || content.length() > MAX_CONTENT_LENGTH) {
            return new CopyInputs(List.of(), true);
        }
        List<String> sources = new ArrayList<>();
        boolean incomplete = false;
        for (Instruction instruction : parseInstructions(content)) {
            if (!"COPY".equals(instruction.keyword()) && !"ADD".equals(instruction.keyword())) {
                continue;
            }
            String args = instruction.arguments();
            if (args.length() > 4_096) {
                incomplete = true;
                continue;
            }
            boolean otherStage = false;
            boolean unsupportedFlag = false;
            for (int flags = 0; args.startsWith("--"); flags++) {
                if (flags == 8) {
                    unsupportedFlag = true;
                    break;
                }
                int end = 0;
                while (end < args.length() && !Character.isWhitespace(args.charAt(end))) {
                    end++;
                }
                String flag = args.substring(0, end);
                if (flag.startsWith("--from=") && flag.length() > "--from=".length()) {
                    otherStage = true;
                } else if (!(flag.startsWith("--chown=") || flag.startsWith("--chmod=") || "--link".equals(flag))) {
                    unsupportedFlag = true;
                }
                args = args.substring(end).stripLeading();
            }
            if (otherStage) {
                continue;
            }
            if (unsupportedFlag) {
                incomplete = true;
                continue;
            }
            boolean json = args.startsWith("[") && args.endsWith("]");
            String[] operands = json ? args.substring(1, args.length() - 1).split(",", -1) : args.split("\\s+");
            if (operands.length < 2 || operands.length > 65) {
                incomplete = true;
                continue;
            }
            // Do not infer a local source from malformed JSON or shell-quoted/escaped arguments.
            List<String> literalInputs = new ArrayList<>();
            boolean valid = true;
            for (int index = 0; index < operands.length; index++) {
                String operand = operands[index].strip();
                if (json && operand.length() >= 2 && operand.startsWith("\"") && operand.endsWith("\"")) {
                    operand = operand.substring(1, operand.length() - 1);
                } else if (json) {
                    operand = "";
                }
                if (operand.isEmpty() || operand.indexOf('"') >= 0 || operand.indexOf('\'') >= 0 || operand.indexOf('\\') >= 0) {
                    valid = false;
                    break;
                }
                if (index == operands.length - 1) {
                    break; // destination
                }
                if (!PORTABLE_COPY_SOURCE.matcher(operand).matches()) {
                    incomplete = true;
                } else if (!".".equals(operand) && !"./".equals(operand) && !"/".equals(operand)) {
                    literalInputs.add(operand);
                }
            }
            if (!valid) {
                incomplete = true;
            } else {
                if (sources.size() + literalInputs.size() > 64) {
                    return new CopyInputs(List.copyOf(sources), true);
                }
                sources.addAll(literalInputs);
            }
        }
        return new CopyInputs(List.copyOf(sources), incomplete);
    }

    record CopyInputs(List<String> sources, boolean incomplete) {
    }

    HealthcheckOptions readHealthcheckOptions(String content) {
        if (content == null || content.isBlank()) {
            return new HealthcheckOptions(false, false, false, false, false, null, Map.of());
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            return new HealthcheckOptions(false, true, false, false, false, null, Map.of());
        }
        try {
            List<Stage> chain = stageChain(parseStages(parseInstructions(content)));
            if (chain.isEmpty()) {
                return new HealthcheckOptions(true, false, false, false, false, null, Map.of());
            }
            Instruction healthcheck = findLastInstruction(chain, "HEALTHCHECK");
            if (healthcheck == null) {
                return new HealthcheckOptions(true, false, false, false, false, null, Map.of());
            }
            String arguments = healthcheck.arguments().trim();
            if (arguments.isEmpty()) {
                return new HealthcheckOptions(true, false, true, false, false, healthcheck.lineNumber(), Map.of());
            }
            if ("NONE".equalsIgnoreCase(arguments)) {
                return new HealthcheckOptions(true, false, true, true, false, healthcheck.lineNumber(), Map.of());
            }
            if (arguments.length() > MAX_HEALTHCHECK_CHARS) {
                return new HealthcheckOptions(false, true, true, false, false, healthcheck.lineNumber(), Map.of());
            }
            String[] tokens = arguments.split("\\s+", MAX_HEALTHCHECK_TOKENS + 1);
            if (tokens.length > MAX_HEALTHCHECK_TOKENS) {
                return new HealthcheckOptions(false, true, true, false, false, healthcheck.lineNumber(), Map.of());
            }
            Map<String, String> options = new java.util.LinkedHashMap<>();
            int index = 0;
            while (index < tokens.length && tokens[index].startsWith("--")) {
                int separator = tokens[index].indexOf('=');
                if (separator <= 2 || separator == tokens[index].length() - 1) {
                    return new HealthcheckOptions(false, false, false, false, false,
                            healthcheck.lineNumber(), Map.of());
                }
                String name = tokens[index].substring(2, separator).toLowerCase(Locale.ROOT);
                String value = tokens[index].substring(separator + 1);
                if (!HEALTHCHECK_FLAGS.contains(name)) {
                    return new HealthcheckOptions(false, false, false, false, false,
                            healthcheck.lineNumber(), Map.of());
                }
                if (value.length() > 128) {
                    return new HealthcheckOptions(false, true, true, false, false, healthcheck.lineNumber(), Map.of());
                }
                options.put(name.replace('-', '_'), value);
                index++;
            }
            return new HealthcheckOptions(true, false, true, false, hasHealthcheckCommand(arguments, leadingFlags(arguments).end()),
                    healthcheck.lineNumber(), Map.copyOf(options));
        } catch (RuntimeException ex) {
            return new HealthcheckOptions(false, false, false, false, false, null, Map.of());
        }
    }

    record HealthcheckOptions(boolean readable, boolean limited, boolean declared, boolean disabled,
                              boolean hasTest, Integer line, Map<String, String> options) {
    }

    private boolean hasHealthcheckCommand(String arguments, int start) {
        int end = start;
        while (end < arguments.length() && !Character.isWhitespace(arguments.charAt(end))) {
            end++;
        }
        if (!"CMD".equalsIgnoreCase(arguments.substring(start, end))) {
            return false;
        }
        String command = arguments.substring(end).strip();
        if (command.isEmpty()) {
            return false;
        }
        if (command.startsWith("[")) {
            var array = parseJsonOperands(command);
            if (array != null) {
                return !array.isEmpty() && !array.get(0).isBlank();
            }
            // Keep the shell test form with separate '[' and ']' tokens.
            return command.length() > 3 && Character.isWhitespace(command.charAt(1))
                    && command.endsWith("]") && Character.isWhitespace(command.charAt(command.length() - 2));
        }
        return true;
    }

    private void validateContent(String content) {
        if (content == null || content.isBlank()) {
            throw new BadRequestException("Dockerfile content is required");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new BadRequestException("Dockerfile content is too large");
        }
    }

    private Finding checkFromInstruction(List<Stage> stages, String filePath) {
        if (stages.isEmpty()) {
            return finding(
                    "DOCKER-001", "FROM Instruction", FindingStatus.FAIL, FindingSeverity.HIGH,
                    "No FROM instruction was found. A Dockerfile must define a base image.",
                    "Add a FROM instruction with a base image.",
                    filePath, null, null,
                    "This is a limited structural check, not complete Dockerfile syntax validation."
            );
        }

        Instruction malformedFrom = null;
        for (Stage stage : stages) {
            if (stage.base().image() == null || stage.base().malformed()) {
                malformedFrom = stage.from();
                break;
            }
        }

        if (malformedFrom != null) {
            return finding(
                    "DOCKER-001", "FROM Instruction", FindingStatus.FAIL, FindingSeverity.HIGH,
                    "A FROM instruction does not name a statically readable base image.",
                    "Provide a base image for every FROM instruction.",
                    filePath, malformedFrom, null,
                    "This check does not validate every Dockerfile syntax rule."
            );
        }

        String explanation = stages.size() == 1
                ? "A FROM instruction with a readable base reference was found."
                : "Multiple FROM instructions with readable base references were found, so multi-stage builds are supported.";

        return finding(
                "DOCKER-001", "FROM Instruction", FindingStatus.PASS, FindingSeverity.INFO,
                explanation,
                "No action required for this structural rule.",
                filePath, stages.get(0).from(), null,
                "This is a limited structural check, not complete Dockerfile syntax validation."
        );
    }

    private Finding checkBaseImageVersion(List<Stage> stages, String filePath) {
        if (stages.isEmpty()) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "The base image version could not be evaluated because no FROM instruction was found.",
                    "Add a FROM instruction with a pinned base image reference.",
                    filePath, null, null
            );
        }

        Set<String> allAliases = new HashSet<>();
        for (Stage stage : stages) {
            if (stage.alias() != null) {
                allAliases.add(stage.alias().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> seenAliases = new HashSet<>();

        Instruction latest = null;
        Instruction missingTag = null;
        Instruction variable = null;
        Instruction aliasReference = null;
        Instruction forwardAliasReference = null;
        Instruction digest = null;
        Instruction versionTag = null;
        Instruction scratch = null;

        for (Stage stage : stages) {
            BaseReference base = stage.base();
            if (base.image() == null) {
                continue;
            }

            String image = base.image();
            String normalizedImage = image.toLowerCase(Locale.ROOT);

            if (base.variable()) {
                variable = firstNonNull(variable, stage.from());
            } else if (seenAliases.contains(normalizedImage)) {
                aliasReference = firstNonNull(aliasReference, stage.from());
            } else if (allAliases.contains(normalizedImage)) {
                forwardAliasReference = firstNonNull(forwardAliasReference, stage.from());
            } else if ("scratch".equals(normalizedImage)) {
                scratch = firstNonNull(scratch, stage.from());
            } else if (image.contains("@")) {
                digest = firstNonNull(digest, stage.from());
            } else {
                String tag = extractTag(image);
                if (tag == null) {
                    missingTag = firstNonNull(missingTag, stage.from());
                } else if ("latest".equals(tag.toLowerCase(Locale.ROOT))) {
                    latest = firstNonNull(latest, stage.from());
                } else {
                    versionTag = firstNonNull(versionTag, stage.from());
                }
            }
            if (stage.alias() != null) {
                seenAliases.add(stage.alias().toLowerCase(Locale.ROOT));
            }
        }

        if (latest != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "At least one FROM instruction explicitly uses the :latest tag.",
                    "Pin a specific version or digest instead of :latest for reproducible builds.",
                    filePath, latest, null,
                    "No registry lookup was performed; a tag does not guarantee an immutable image."
            );
        }

        if (missingTag != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "At least one base image has no explicit tag.",
                    "Specify an explicit version tag or digest for the base image.",
                    filePath, missingTag, null,
                    "A missing tag may resolve differently over time; no registry metadata was checked.",
                    "A version tag is mutable unless the image is pinned by digest."
            );
        }

        if (variable != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "At least one base image reference contains a build variable and could not be resolved statically.",
                    "Resolve the variable before relying on this rule for production readiness.",
                    filePath, variable, null,
                    "Variable-based image references are not resolved from ARG or ENV values."
            );
        }

        if (forwardAliasReference != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "A FROM instruction references a build-stage alias defined later in the file.",
                    "Move the referenced stage before the referring stage or use a concrete base image.",
                    filePath, forwardAliasReference, null,
                    "Forward build-stage references are not treated as resolvable inheritance."
            );
        }

        if (digest != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.PASS, FindingSeverity.INFO,
                    "At least one base image is pinned by digest.",
                    "No action required for this rule.",
                    filePath, digest, null,
                    "Digest pinning improves reproducibility, but registry integrity and signature state were not verified."
            );
        }

        if (versionTag != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.PASS, FindingSeverity.INFO,
                    "An explicit non-latest base image tag was found.",
                    "Consider digest pinning for stronger immutability.",
                    filePath, versionTag, null,
                    "An explicit tag does not guarantee that the image is immutable."
            );
        }

        if (scratch != null) {
            return finding(
                    "DOCKER-002", "Base Image Tag", FindingStatus.PASS, FindingSeverity.INFO,
                    "The base image is scratch, which has no tag to pin.",
                    "No action required for this rule.",
                    filePath, scratch, null,
                    "scratch contains no runtime libraries or user definitions."
            );
        }

        return finding(
                "DOCKER-002", "Base Image Tag", FindingStatus.PASS, FindingSeverity.INFO,
                "The base image references an earlier build stage whose version is handled by that stage.",
                "No action required for this rule.",
                filePath, aliasReference, null,
                "The referenced stage is evaluated separately in the same Dockerfile."
        );
    }

    private Finding checkContainerUser(List<Stage> stages, String filePath) {
        List<Stage> chain = stageChain(stages);
        if (chain.isEmpty()) {
            return finding(
                    "DOCKER-003", "Final Stage User", FindingStatus.NOT_CHECKED, FindingSeverity.MEDIUM,
                    "The effective container user could not be determined because no FROM instruction was found.",
                    "Add a FROM instruction and explicitly set a non-root user where appropriate.",
                    filePath, null, null
            );
        }

        Instruction userInstruction = findLastInstruction(chain, "USER");
        Instruction anchor = chain.get(0).from();

        if (userInstruction == null) {
            return finding(
                    "DOCKER-003", "Final Stage User", FindingStatus.NOT_CHECKED, FindingSeverity.MEDIUM,
                    "No explicit USER instruction was found in the final stage chain, so the effective runtime user is unknown.",
                    "Set an explicit non-root USER when the base image user is not guaranteed.",
                    filePath, null, anchor.lineNumber(),
                    "The base image user cannot be determined from the submitted Dockerfile.",
                    "Missing USER is not reported as a definite root execution."
            );
        }

        String usernameToken = extractFirstToken(userInstruction.arguments());
        if (usernameToken == null || hasVariableReference(usernameToken)) {
            return finding(
                    "DOCKER-003", "Final Stage User", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "A USER instruction was found, but its value could not be resolved statically.",
                    "Use a literal non-root user when possible.",
                    filePath, userInstruction, null,
                    "Variable-based USER values are not resolved."
            );
        }

        String username = usernameToken.split(":", 2)[0];
        if (isRootUser(username)) {
            return finding(
                    "DOCKER-003", "Final Stage User", FindingStatus.WARNING, FindingSeverity.HIGH,
                    "The final stage chain explicitly configures root as the container user.",
                    "Create and use a non-root user where the application allows it.",
                    filePath, userInstruction, null,
                    "This rule does not claim that every root container is exploitable."
            );
        }

        return finding(
                "DOCKER-003", "Final Stage User", FindingStatus.PASS, FindingSeverity.INFO,
                "The final stage chain explicitly configures a non-root user.",
                "No action required for this rule.",
                filePath, userInstruction, null
        );
    }

    private Finding checkWorkingDirectory(List<Stage> stages, String filePath) {
        List<Stage> chain = stageChain(stages);
        if (chain.isEmpty()) {
            return finding(
                    "DOCKER-004", "Working Directory", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "The working directory could not be evaluated because no FROM instruction was found.",
                    "Add a FROM instruction and an explicit WORKDIR if relative paths matter.",
                    filePath, null, null
            );
        }

        Instruction workdir = findLastInstruction(chain, "WORKDIR");
        if (workdir != null && workdir.arguments().isBlank()) {
            return finding(
                    "DOCKER-004", "Working Directory", FindingStatus.WARNING, FindingSeverity.LOW,
                    "A WORKDIR instruction was found without a path.",
                    "Provide a literal working directory path.",
                    filePath, workdir, null,
                    "An empty WORKDIR is not treated as a valid explicit working directory."
            );
        }
        if (workdir != null) {
            return finding(
                    "DOCKER-004", "Working Directory", FindingStatus.PASS, FindingSeverity.INFO,
                    "An explicit WORKDIR was found in the final stage chain.",
                    "No action required for this rule.",
                    filePath, workdir, null
            );
        }

        return finding(
                "DOCKER-004", "Working Directory", FindingStatus.WARNING, FindingSeverity.LOW,
                "No explicit WORKDIR was found in the final stage chain.",
                "Set an explicit WORKDIR so relative paths are predictable.",
                filePath, null, chain.get(0).from().lineNumber(),
                "The working directory inherited from the base image cannot be determined from the submitted Dockerfile."
        );
    }

    private Finding checkStartupCommand(List<Stage> stages, String filePath) {
        List<Stage> chain = stageChain(stages);
        if (chain.isEmpty()) {
            return finding(
                    "DOCKER-005", "Startup Command", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "The startup command could not be evaluated because no FROM instruction was found.",
                    "Add a FROM instruction and an explicit CMD or ENTRYPOINT when appropriate.",
                    filePath, null, null
            );
        }

        Instruction startupInstruction = findLastInstruction(chain, "CMD", "ENTRYPOINT");
        String arguments = startupInstruction == null ? "" : startupInstruction.arguments().strip();
        List<String> exec = arguments.startsWith("[") ? parseJsonOperands(arguments) : null;
        if (startupInstruction != null && (arguments.isEmpty() || exec != null && exec.isEmpty())) {
            return finding(
                    "DOCKER-005", "Startup Command", FindingStatus.WARNING, FindingSeverity.LOW,
                    "A CMD or ENTRYPOINT instruction was found without a command.",
                    "Provide an explicit startup command or remove the empty instruction.",
                    filePath, startupInstruction, null,
                    "An empty startup instruction is not treated as a valid explicit command."
            );
        }
        if (startupInstruction != null) {
            return finding(
                    "DOCKER-005", "Startup Command", FindingStatus.PASS, FindingSeverity.INFO,
                    "An explicit CMD or ENTRYPOINT was found in the final stage chain.",
                    "No action required for this rule.",
                    filePath, startupInstruction, null
            );
        }

        return finding(
                "DOCKER-005", "Startup Command", FindingStatus.WARNING, FindingSeverity.LOW,
                "No explicit CMD or ENTRYPOINT was found in the final stage chain.",
                "Define a startup command when the base image does not provide a suitable one.",
                filePath, null, chain.get(0).from().lineNumber(),
                "A missing explicit command does not prove that the container cannot start; the base image may define CMD or ENTRYPOINT."
        );
    }

    private Finding checkCopyAndAdd(List<Instruction> instructions, boolean dockerIgnoreAvailable, String filePath) {
        Instruction remoteAdd = null;
        Instruction archiveAdd = null;
        Instruction anyAdd = null;
        Instruction broadCopy = null;
        Instruction anyCopy = null;

        for (Instruction instruction : instructions) {
            String arguments = instruction.arguments();
            if ("ADD".equals(instruction.keyword())) {
                anyAdd = firstNonNull(anyAdd, instruction);
                if (REMOTE_SOURCE.matcher(arguments).find()) {
                    remoteAdd = firstNonNull(remoteAdd, instruction);
                }
                if (ARCHIVE_SOURCE.matcher(arguments.trim()).find()) {
                    archiveAdd = firstNonNull(archiveAdd, instruction);
                }
            } else if ("COPY".equals(instruction.keyword())) {
                anyCopy = firstNonNull(anyCopy, instruction);
                if (isBroadCopy(arguments)) {
                    broadCopy = firstNonNull(broadCopy, instruction);
                }
            }
        }

        if (remoteAdd != null) {
            return finding(
                    "DOCKER-006", "COPY and ADD Usage", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "ADD with a remote source was found.",
                    "Download build inputs explicitly only when required, or use COPY for local files.",
                    filePath, remoteAdd, null,
                    "Remote source values are never included in evidence.",
                    "Remote fetches were not performed."
            );
        }

        if (broadCopy != null && !dockerIgnoreAvailable) {
            return finding(
                    "DOCKER-006", "COPY and ADD Usage", FindingStatus.WARNING, FindingSeverity.LOW,
                    "A broad build-context copy was found and no .dockerignore file was supplied.",
                    "Consider adding a .dockerignore file or copying only the required paths.",
                    filePath, broadCopy, null,
                    "Build-context exclusions could not be verified because .dockerignore was not available.",
                    "COPY . . is not treated as insecure by itself."
            );
        }

        if (archiveAdd != null || anyAdd != null) {
            return finding(
                    "DOCKER-006", "COPY and ADD Usage", FindingStatus.WARNING, FindingSeverity.LOW,
                    "ADD was found and may fetch remote sources or extract archives automatically.",
                    "Prefer COPY unless ADD behavior is required.",
                    filePath, firstNonNull(archiveAdd, anyAdd), null,
                    "Source and destination values are never included in evidence."
            );
        }

        if (broadCopy != null) {
            return finding(
                    "DOCKER-006", "COPY and ADD Usage", FindingStatus.PASS, FindingSeverity.INFO,
                    "A broad build-context copy was found and a .dockerignore file was supplied.",
                    "Review the IGNORE module results for effective build-context exclusions.",
                    filePath, broadCopy, null,
                    "The presence of .dockerignore was detected, but its rules were not evaluated."
            );
        }

        if (anyCopy != null) {
            return finding(
                    "DOCKER-006", "COPY and ADD Usage", FindingStatus.PASS, FindingSeverity.INFO,
                    "COPY is used for file transfer and no risky ADD pattern was found.",
                    "No action required for this rule.",
                    filePath, anyCopy, null
            );
        }

        return finding(
                "DOCKER-006", "COPY and ADD Usage", FindingStatus.PASS, FindingSeverity.INFO,
                "No COPY or ADD instruction was found to review.",
                "No action required for this rule.",
                filePath, null, null
        );
    }

    private Finding checkDangerousPermissions(List<Instruction> instructions, String filePath) {
        Instruction match = null;
        for (Instruction instruction : instructions) {
            if (hasDangerousPermission(instruction)) {
                match = firstNonNull(match, instruction);
            }
        }

        if (match != null) {
            return finding(
                    "DOCKER-007", "Dangerous Permissions", FindingStatus.WARNING, FindingSeverity.HIGH,
                    "An explicit broad permission pattern was found.",
                    "Use the narrowest permissions that allow the application to run.",
                    filePath, match, null,
                    "Only explicit chmod and COPY --chmod patterns are detected; arbitrary shell scripts are not interpreted.",
                    "A broad permission setting is not claimed to be exploitable in every context."
            );
        }

        return finding(
                "DOCKER-007", "Dangerous Permissions", FindingStatus.PASS, FindingSeverity.INFO,
                "No explicit broad permission pattern was detected.",
                "No action required for this rule.",
                filePath, null, null,
                "Arbitrary shell scripts and external scripts are not interpreted."
        );
    }

    private boolean hasDangerousPermission(Instruction instruction) {
        if ("RUN".equals(instruction.keyword())) {
            return hasDangerousRunPermission(instruction.arguments());
        }
        if ("COPY".equals(instruction.keyword()) || "ADD".equals(instruction.keyword())) {
            return leadingFlags(instruction.arguments()).broadMode();
        }
        return false;
    }

    private boolean hasDangerousRunPermission(String arguments) {
        String command = arguments.substring(leadingFlags(arguments).end());
        for (String segment : shellSegments(command)) {
            List<String> words = splitShellTokens(segment);
            if (words == null) {
                continue;
            }
            for (int i = 0; i < words.size();) {
                String word = words.get(i++);
                if (COMMAND_PREFIXES.contains(word) || ASSIGNMENT.matcher(word).lookingAt()) {
                    continue;
                }
                boolean sudo = "sudo".equals(word);
                if (!sudo && !"chmod".equals(word) && !word.endsWith("/chmod")) {
                    break;
                }
                while (i < words.size() && words.get(i).startsWith("-")) {
                    i++;
                }
                if (!sudo) {
                    if (i < words.size() && BROAD_MODE.matcher(words.get(i)).matches()) {
                        return true;
                    }
                    break;
                }
            }
        }
        return false;
    }

    private List<String> shellSegments(String command) {
        List<String> segments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        boolean escaped = false;
        for (int index = 0; index < command.length(); index++) {
            char character = command.charAt(index);
            if (escaped) {
                current.append(character);
                escaped = false;
            } else if (character == '\\' && quote != '\'') {
                current.append(character);
                escaped = true;
            } else if (quote != 0) {
                current.append(character);
                if (character == quote) {
                    quote = 0;
                }
            } else if (character == '\'' || character == '"') {
                quote = character;
                current.append(character);
            } else if (character == '#' && isShellCommentStart(command, index)) {
                break;
            } else if (character == '&' && index + 1 < command.length() && command.charAt(index + 1) == '&') {
                segments.add(current.toString());
                current.setLength(0);
                index++;
            } else if (character == '|' && index + 1 < command.length() && command.charAt(index + 1) == '|') {
                segments.add(current.toString());
                current.setLength(0);
                index++;
            } else if (character == '&' || character == ';' || character == '|' || character == '(') {
                segments.add(current.toString());
                current.setLength(0);
            } else {
                current.append(character);
            }
        }
        segments.add(current.toString());
        return segments;
    }

    private Finding checkHealthcheck(List<Stage> stages, String filePath) {
        List<Stage> chain = stageChain(stages);
        if (chain.isEmpty()) {
            return finding(
                    "DOCKER-008", "Health Check", FindingStatus.NOT_CHECKED, FindingSeverity.LOW,
                    "The health check could not be evaluated because no FROM instruction was found.",
                    "Add a FROM instruction and define a HEALTHCHECK where appropriate.",
                    filePath, null, null
            );
        }

        Instruction healthcheck = findLastInstruction(chain, "HEALTHCHECK");
        if (healthcheck == null) {
            return finding(
                    "DOCKER-008", "Health Check", FindingStatus.WARNING, FindingSeverity.LOW,
                    "No explicit HEALTHCHECK was found in the final stage chain.",
                    "Define a HEALTHCHECK CMD if the deployment platform should evaluate container health.",
                    filePath, null, chain.get(0).from().lineNumber(),
                    "An effective runtime health check may be inherited from the base image and was not verified."
            );
        }

        String arguments = healthcheck.arguments().trim();
        if (arguments.isEmpty()) {
            return finding(
                    "DOCKER-008", "Health Check", FindingStatus.WARNING, FindingSeverity.LOW,
                    "A HEALTHCHECK instruction was found without arguments.",
                    "Use HEALTHCHECK CMD ... or HEALTHCHECK NONE with valid arguments.",
                    filePath, healthcheck, null,
                    "An empty HEALTHCHECK is not treated as an effective health check."
            );
        }
        if ("NONE".equalsIgnoreCase(arguments)) {
            return finding(
                    "DOCKER-008", "Health Check", FindingStatus.WARNING, FindingSeverity.MEDIUM,
                    "The final stage chain explicitly disables health checking with HEALTHCHECK NONE.",
                    "Enable a HEALTHCHECK CMD unless disabling health checks is intentional.",
                    filePath, healthcheck, null,
                    "Platform-level health probes are not evaluated."
            );
        }

        if (hasHealthcheckCommand(arguments, leadingFlags(arguments).end())) {
            return finding(
                    "DOCKER-008", "Health Check", FindingStatus.PASS, FindingSeverity.INFO,
                    "An explicit HEALTHCHECK CMD was found in the final stage chain.",
                    "No action required for this rule.",
                    filePath, healthcheck, null,
                    "An explicitly defined health check is not proof of an effective runtime health check."
            );
        }

        return finding(
                "DOCKER-008", "Health Check", FindingStatus.WARNING, FindingSeverity.LOW,
                "The HEALTHCHECK instruction has an empty test command or an unrecognized form.",
                "Use HEALTHCHECK CMD ... or HEALTHCHECK NONE.",
                filePath, healthcheck, null,
                "Health command arguments are not returned in evidence."
        );
    }

    private Finding checkUnsupportedSyntax(List<Instruction> instructions, String filePath) {
        for (Instruction instruction : instructions) {
            if (!KNOWN_KEYWORDS.contains(instruction.keyword())) {
                boolean heredoc = "HEREDOC".equals(instruction.keyword());
                return finding(
                        "DOCKER.SYNTAX",
                        "Unsupported Syntax",
                        FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW,
                        heredoc
                                ? "Heredoc syntax is outside the supported static subset, so the heredoc body was not interpreted."
                                : "An instruction keyword outside the supported static subset was found.",
                        heredoc
                                ? "Review the heredoc body manually because the analyzer does not interpret it."
                                : "Review this instruction manually because the analyzer does not interpret it.",
                        filePath, instruction, null,
                        heredoc
                                ? "The detected heredoc was skipped; its contents were not analyzed."
                                : "Unsupported Dockerfile syntax is reported rather than silently treated as valid."
                );
            }
        }
        return null;
    }

    private Finding finding(String ruleId, String name, String status, String severity, String explanation,
                            String recommendation, String filePath, Instruction instruction, Integer anchorLine,
                            String... extraLimitations) {
        Integer lineNumber = instruction != null ? Integer.valueOf(instruction.lineNumber()) : anchorLine;
        String evidence = instruction == null ? null : safeEvidence(instruction);

        List<String> limitations = new ArrayList<>();
        limitations.add(BASE_LIMITATION);
        if (extraLimitations != null) {
            for (String limitation : extraLimitations) {
                if (limitation != null && !limitations.contains(limitation)) {
                    limitations.add(limitation);
                }
            }
        }

        return new Finding(
                ruleId,
                CATEGORY,
                name,
                status,
                severity,
                explanation,
                recommendation,
                recommendation,
                filePath,
                lineNumber,
                evidence,
                limitations
        );
    }

    private String safeEvidence(Instruction instruction) {
        return instruction.keyword() + " [line " + instruction.lineNumber() + "]";
    }

    private List<Stage> parseStages(List<Instruction> instructions) {
        List<Stage> stages = new ArrayList<>();
        Stage current = null;

        for (Instruction instruction : instructions) {
            if ("FROM".equals(instruction.keyword())) {
                if (current != null) {
                    stages.add(current);
                }
                BaseReference base = parseFrom(instruction.arguments());
                current = new Stage(instruction, base.alias(), base, new ArrayList<>());
            } else if (current != null) {
                current.instructions().add(instruction);
            }
        }

        if (current != null) {
            stages.add(current);
        }
        return stages;
    }

    private BaseReference parseFrom(String arguments) {
        String[] tokens = arguments.trim().isEmpty() ? new String[0] : arguments.trim().split("\\s+");
        int index = 0;
        while (index < tokens.length && tokens[index].startsWith("--")) {
            index++;
        }

        String image = index < tokens.length ? tokens[index++] : null;
        if (image == null || "AS".equalsIgnoreCase(image)) {
            return new BaseReference(null, null, false, true);
        }

        String alias = null;
        boolean malformedAlias = false;
        if (index < tokens.length && "AS".equalsIgnoreCase(tokens[index])) {
            if (index + 1 < tokens.length) {
                alias = tokens[index + 1];
            } else {
                malformedAlias = true;
            }
        }

        return new BaseReference(image, alias, hasVariableReference(image), malformedAlias);
    }

    private List<Stage> stageChain(List<Stage> stages) {
        List<Stage> chain = new ArrayList<>();
        if (stages.isEmpty()) {
            return chain;
        }

        int currentIndex = stages.size() - 1;
        while (currentIndex >= 0) {
            Stage current = stages.get(currentIndex);
            chain.add(current);
            String base = current.base().image();
            if (base == null) {
                break;
            }

            int parentIndex = -1;
            for (int index = currentIndex - 1; index >= 0; index--) {
                Stage candidate = stages.get(index);
                if (candidate.alias() != null && candidate.alias().equalsIgnoreCase(base)) {
                    parentIndex = index;
                    break;
                }
            }
            if (parentIndex < 0) {
                break;
            }
            currentIndex = parentIndex;
        }
        return chain;
    }

    private Instruction findLastInstruction(List<Stage> chain, String... keywords) {
        Set<String> wanted = Set.of(keywords);
        for (Stage stage : chain) {
            for (int i = stage.instructions().size() - 1; i >= 0; i--) {
                Instruction instruction = stage.instructions().get(i);
                if (wanted.contains(instruction.keyword())) {
                    return instruction;
                }
            }
        }
        return null;
    }

    private String extractTag(String image) {
        String imageWithoutDigest = image;
        int digestIndex = imageWithoutDigest.indexOf('@');
        if (digestIndex >= 0) {
            imageWithoutDigest = imageWithoutDigest.substring(0, digestIndex);
        }

        int lastSlashIndex = imageWithoutDigest.lastIndexOf('/');
        String lastSegment = imageWithoutDigest.substring(lastSlashIndex + 1);
        int tagSeparatorIndex = lastSegment.lastIndexOf(':');

        if (tagSeparatorIndex >= 0 && tagSeparatorIndex < lastSegment.length() - 1) {
            return lastSegment.substring(tagSeparatorIndex + 1);
        }
        return null;
    }

    private String extractFirstToken(String arguments) {
        String trimmed = arguments == null ? "" : arguments.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.split("\\s+")[0];
    }

    private boolean hasVariableReference(String value) {
        if (value == null) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == '\\') {
                index++;
                continue;
            }
            if (character != '$' || index + 1 >= value.length()) {
                continue;
            }
            char next = value.charAt(index + 1);
            if (next == '{' || next == '_' || Character.isLetter(next)) {
                return true;
            }
        }
        return false;
    }

    private boolean isRootUser(String username) {
        return "root".equalsIgnoreCase(username) || username.matches("0+");
    }

    private boolean isBroadCopy(String arguments) {
        CopyOperands operands = parseCopyOperands(arguments);
        if (operands == null || operands.otherStage()) {
            return false;
        }
        return operands.sources().stream()
                .anyMatch(source -> ".".equals(source) || "./".equals(source));
    }

    private CopyOperands parseCopyOperands(String arguments) {
        LeadingFlags flags = leadingFlags(arguments);
        String remaining = arguments.substring(flags.end());
        if (remaining.isEmpty()) {
            return null;
        }

        List<String> operands;
        if (remaining.startsWith("[")) {
            operands = parseJsonOperands(remaining);
        } else {
            operands = splitShellTokens(remaining);
        }
        if (operands == null || operands.size() < 2) {
            return null;
        }
        return new CopyOperands(List.copyOf(operands.subList(0, operands.size() - 1)), flags.otherStage());
    }

    private record LeadingFlags(int end, boolean otherStage, boolean broadMode) { }

    private LeadingFlags leadingFlags(String arguments) {
        int end = 0;
        boolean otherStage = false;
        boolean broadMode = false;
        while (arguments.startsWith("--", end)) {
            int start = end;
            while (end < arguments.length() && !Character.isWhitespace(arguments.charAt(end))) {
                end++;
            }
            String flag = arguments.substring(start, end);
            otherStage |= flag.equals("--from") || flag.startsWith("--from=");
            broadMode |= flag.startsWith("--chmod=") && BROAD_MODE.matcher(flag.substring(8)).matches();
            while (end < arguments.length() && Character.isWhitespace(arguments.charAt(end))) {
                end++;
            }
        }
        return new LeadingFlags(end, otherStage, broadMode);
    }

    private List<String> parseJsonOperands(String value) {
        if (!value.endsWith("]")) {
            return null;
        }
        String inner = value.substring(1, value.length() - 1);
        if (inner.isBlank()) {
            return List.of();
        }
        List<String> operands = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean escaped = false;
        for (int index = 0; index < inner.length(); index++) {
            char character = inner.charAt(index);
            if (escaped) {
                current.append(character);
                escaped = false;
            } else if (quoted && character == '\\') {
                current.append(character);
                escaped = true;
            } else if (character == '"') {
                quoted = !quoted;
                current.append(character);
            } else if (character == ',' && !quoted) {
                String operand = unquoteJsonOperand(current.toString().strip());
                if (operand == null) {
                    return null;
                }
                operands.add(operand);
                current.setLength(0);
            } else {
                current.append(character);
            }
        }
        if (quoted || escaped) {
            return null;
        }
        String operand = unquoteJsonOperand(current.toString().strip());
        if (operand == null) {
            return null;
        }
        operands.add(operand);
        return operands;
    }

    private String unquoteJsonOperand(String value) {
        if (value.length() < 2 || !value.startsWith("\"") || !value.endsWith("\"")) {
            return null;
        }
        String inner = value.substring(1, value.length() - 1);
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < inner.length(); index++) {
            char character = inner.charAt(index);
            if (character == '\\') {
                if (index + 1 >= inner.length()) {
                    return null;
                }
                char escaped = inner.charAt(++index);
                switch (escaped) {
                    case '"':
                    case '\\':
                    case '/':
                        result.append(escaped);
                        break;
                    case 'b':
                        result.append('\b');
                        break;
                    case 'f':
                        result.append('\f');
                        break;
                    case 'n':
                        result.append('\n');
                        break;
                    case 'r':
                        result.append('\r');
                        break;
                    case 't':
                        result.append('\t');
                        break;
                    case 'u':
                        if (index + 4 >= inner.length()) {
                            return null;
                        }
                        String hex = inner.substring(index + 1, index + 5);
                        try {
                            result.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException exception) {
                            return null;
                        }
                        index += 4;
                        break;
                    default:
                        return null;
                }
            } else if (character == '"') {
                return null;
            } else {
                result.append(character);
            }
        }
        return result.toString();
    }

    private List<String> splitShellTokens(String value) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        boolean escaped = false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (escaped) {
                current.append(character);
                escaped = false;
            } else if (character == '\\' && quote != '\'') {
                escaped = true;
            } else if (quote != 0) {
                if (character == quote) {
                    quote = 0;
                } else {
                    current.append(character);
                }
            } else if (character == '\'' || character == '"') {
                quote = character;
            } else if (Character.isWhitespace(character)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(character);
            }
        }
        if (quote != 0 || escaped) {
            return null;
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private Instruction firstNonNull(Instruction current, Instruction candidate) {
        return current == null ? candidate : current;
    }

    private List<Instruction> parseInstructions(String content) {
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        List<Instruction> instructions = new ArrayList<>();

        int lineIndex = 0;
        while (lineIndex < lines.length) {
            int physicalLineNumber = lineIndex + 1;
            String trimmedLine = lines[lineIndex++].trim();
            if (trimmedLine.isEmpty() || trimmedLine.startsWith("#")) {
                continue;
            }

            StringBuilder logicalLine = new StringBuilder(trimmedLine);
            while (hasContinuation(logicalLine)) {
                removeContinuation(logicalLine);
                boolean appended = false;
                while (lineIndex < lines.length) {
                    String nextPart = lines[lineIndex++].trim();
                    if (nextPart.isEmpty() || nextPart.startsWith("#")) {
                        continue;
                    }
                    if (logicalLine.length() > 0) {
                        logicalLine.append(' ');
                    }
                    logicalLine.append(nextPart);
                    appended = true;
                    break;
                }
                if (!appended) {
                    break;
                }
            }

            Instruction instruction = parseInstruction(logicalLine.toString(), physicalLineNumber);
            if (instruction == null) {
                continue;
            }
            if (!Set.of("RUN", "COPY", "ADD", "ONBUILD").contains(instruction.keyword())) {
                instructions.add(instruction);
                continue;
            }
            HeredocScan heredocScan = scanHeredocs(instruction.arguments());
            if (heredocScan.malformed() || !heredocScan.delimiters().isEmpty()) {
                instructions.add(new Instruction("HEREDOC", "", physicalLineNumber));
                if (heredocScan.malformed()) {
                    lineIndex = lines.length;
                } else {
                    for (Heredoc heredoc : heredocScan.delimiters()) {
                        while (lineIndex < lines.length) {
                            String candidate = lines[lineIndex++];
                            if (isHeredocTerminator(candidate, heredoc)) {
                                break;
                            }
                        }
                    }
                }
                continue;
            }

            instructions.add(instruction);
        }

        return instructions;
    }

    private HeredocScan scanHeredocs(String line) {
        List<Heredoc> delimiters = new ArrayList<>();
        char quote = 0;
        boolean escaped = false;
        int arithmeticDepth = 0;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (character == '\\' && quote != '\'') {
                escaped = true;
                continue;
            }
            if (quote != 0) {
                if (character == quote) {
                    quote = 0;
                }
                continue;
            }
            if (character == '\'' || character == '"') {
                quote = character;
                continue;
            }
            if (arithmeticDepth > 0) {
                if (character == ')' && index + 1 < line.length() && line.charAt(index + 1) == ')') {
                    arithmeticDepth--;
                    index++;
                }
                continue;
            }
            if (character == '$' && index + 2 < line.length()
                    && line.charAt(index + 1) == '(' && line.charAt(index + 2) == '(') {
                arithmeticDepth++;
                index += 2;
                continue;
            }
            if (character == '#' && isShellCommentStart(line, index)) {
                break;
            }
            if (character != '<' || index + 1 >= line.length() || line.charAt(index + 1) != '<') {
                continue;
            }
            if (index + 2 < line.length() && line.charAt(index + 2) == '<') {
                index += 2;
                continue;
            }

            int cursor = index + 2;
            boolean stripTabs = cursor < line.length() && line.charAt(cursor) == '-';
            if (stripTabs) {
                cursor++;
            }
            while (cursor < line.length() && (line.charAt(cursor) == ' ' || line.charAt(cursor) == '\t')) {
                cursor++;
            }
            if (cursor >= line.length()) {
                continue;
            }

            StringBuilder delimiter = new StringBuilder();
            char delimiterQuote = 0;
            boolean delimiterEscaped = false;
            while (cursor < line.length()) {
                char candidate = line.charAt(cursor);
                if (delimiterEscaped) {
                    delimiter.append(candidate);
                    delimiterEscaped = false;
                    cursor++;
                } else if (candidate == '\\' && delimiterQuote != '\'') {
                    delimiterEscaped = true;
                    cursor++;
                } else if (delimiterQuote != 0) {
                    if (candidate == delimiterQuote) {
                        delimiterQuote = 0;
                    } else {
                        delimiter.append(candidate);
                    }
                    cursor++;
                } else if (candidate == '\'' || candidate == '"') {
                    delimiterQuote = candidate;
                    cursor++;
                } else if (Character.isWhitespace(candidate) || candidate == ';' || candidate == '|'
                        || candidate == '&' || candidate == '(' || candidate == ')'
                        || candidate == '<' || candidate == '>') {
                    break;
                } else {
                    delimiter.append(candidate);
                    cursor++;
                }
            }
            if (delimiterEscaped || delimiterQuote != 0 || delimiter.length() == 0) {
                return new HeredocScan(List.of(), true);
            }
            delimiters.add(new Heredoc(delimiter.toString(), stripTabs));
            index = cursor - 1;
        }
        return new HeredocScan(List.copyOf(delimiters), false);
    }

    private boolean isShellCommentStart(String line, int index) {
        if (index == 0) {
            return true;
        }
        char previous = line.charAt(index - 1);
        return Character.isWhitespace(previous)
                || previous == ';' || previous == '|' || previous == '&'
                || previous == '(' || previous == ')';
    }

    private boolean isHeredocTerminator(String line, Heredoc heredoc) {
        String candidate = heredoc.stripTabs() ? line.replaceFirst("^\\t+", "") : line;
        return candidate.equals(heredoc.delimiter());
    }

    private boolean hasContinuation(CharSequence line) {
        int index = line.length() - 1;
        while (index >= 0 && Character.isWhitespace(line.charAt(index))) {
            index--;
        }
        return index >= 0 && line.charAt(index) == '\\';
    }

    private void removeContinuation(StringBuilder line) {
        int index = line.length() - 1;
        while (index >= 0 && Character.isWhitespace(line.charAt(index))) {
            index--;
        }
        if (index >= 0 && line.charAt(index) == '\\') {
            line.setLength(index);
        }
    }

    private Instruction parseInstruction(String logicalLine, int lineNumber) {
        String trimmed = logicalLine.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        int splitIndex = 0;
        while (splitIndex < trimmed.length() && !Character.isWhitespace(trimmed.charAt(splitIndex))) {
            splitIndex++;
        }

        String keyword = trimmed.substring(0, splitIndex).toUpperCase(Locale.ROOT);
        String arguments = splitIndex < trimmed.length() ? trimmed.substring(splitIndex + 1).trim() : "";
        return new Instruction(keyword, arguments, lineNumber);
    }

    private record CopyOperands(List<String> sources, boolean otherStage) {
    }

    private record Heredoc(String delimiter, boolean stripTabs) {
    }

    private record HeredocScan(List<Heredoc> delimiters, boolean malformed) {
    }

    private record Instruction(String keyword, String arguments, int lineNumber) {
    }

    private record BaseReference(String image, String alias, boolean variable, boolean malformed) {
    }

    private record Stage(Instruction from, String alias, BaseReference base, List<Instruction> instructions) {
    }
}
