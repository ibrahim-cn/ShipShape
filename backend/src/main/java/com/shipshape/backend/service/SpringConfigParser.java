package com.shipshape.backend.service;

import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses uploaded configuration as data. Internal settings are never serialized. */
final class SpringConfigParser {
    static final int MAX_CHARS = 200_000;
    static final int MAX_LINES = 5_000;
    static final int MAX_LINE_LENGTH = 2_000;
    static final int MAX_DOCUMENTS = 16;
    static final int MAX_SETTINGS = 1_500;
    static final int MAX_DEPTH = 20;
    static final int MAX_NODES = 8_000;
    static final int MAX_LOGICAL_LENGTH = 4_096;
    static final int MAX_KEY_LENGTH = 240;
    private static final Pattern FILENAME = Pattern.compile("application(?:-([A-Za-z0-9][A-Za-z0-9._-]{0,99}))?\\.(properties|yml|yaml)");
    private static final Set<Tag> ALLOWED_TAGS = Set.of(Tag.MAP, Tag.SEQ, Tag.STR, Tag.BOOL, Tag.NULL,
            Tag.INT, Tag.FLOAT, Tag.TIMESTAMP);

    static boolean supports(String path) {
        if (path == null || path.startsWith("src/test/") || path.contains("/src/test/")) {
            return false;
        }
        return filenameMatcher(path).matches();
    }

    static boolean supports(ProjectFile file) {
        return supports(file.path()) && (!file.textContent() || file.type() == ProjectFileType.CONFIG);
    }

    static String filenameProfile(String path) {
        Matcher matcher = filenameMatcher(path);
        return matcher.matches() ? matcher.group(1) : null;
    }

    private static Matcher filenameMatcher(String path) {
        return FILENAME.matcher(path.substring(path.lastIndexOf('/') + 1));
    }

    static String key(String literal) {
        return literal.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    Result parse(String path, String content) {
        if (content == null || content.indexOf('\0') >= 0) {
            return rejected(Problem.SYNTAX, null);
        }
        if (content.length() > MAX_CHARS) {
            return rejected(Problem.LIMIT, null);
        }
        String[] lines = content.split("\\r\\n|\\n|\\r", -1);
        int lineCount = lines.length - (content.endsWith("\n") || content.endsWith("\r") ? 1 : 0);
        if (lineCount > MAX_LINES) {
            return rejected(Problem.LIMIT, null);
        }
        for (int index = 0; index < lineCount; index++) {
            if (lines[index].length() > MAX_LINE_LENGTH) {
                return rejected(Problem.LIMIT, index + 1);
            }
        }
        Budget budget = new Budget();
        try {
            List<Document> documents = path.endsWith(".properties")
                    ? properties(path, lines, lineCount, budget) : yaml(path, content, budget);
            return new Result(List.copyOf(documents), null, null, budget.settings);
        } catch (Rejected ex) {
            return rejected(ex.problem, ex.line);
        } catch (MarkedYAMLException ex) {
            // The exception's message can contain uploaded configuration values.
            return rejected(Problem.SYNTAX, ex.getProblemMark() == null ? null : ex.getProblemMark().getLine() + 1);
        } catch (YAMLException ex) {
            return rejected(Problem.SYNTAX, null);
        }
    }

    private static Result rejected(Problem problem, Integer line) {
        return new Result(List.of(), problem, line, 0);
    }

    private List<Document> properties(String path, String[] lines, int count, Budget budget) {
        if (count > 0 && lines[0].startsWith("\uFEFF")) {
            lines[0] = lines[0].substring(1);
        }
        List<Document> documents = new ArrayList<>();
        Map<String, Setting> settings = new LinkedHashMap<>();
        int documentLine = 1;
        StringBuilder logical = null;
        int settingLine = 1;
        for (int index = 0; index < count; index++) {
            if (logical == null && separator(lines, count, index)) {
                addDocument(documents, documentLine, settings);
                settings = new LinkedHashMap<>();
                documentLine = index + 2;
                continue;
            }
            String text = lines[index].substring(skipPropertySpace(lines[index], 0));
            if (logical == null) {
                if (text.isEmpty() || text.startsWith("#") || text.startsWith("!")) {
                    continue;
                }
                logical = new StringBuilder();
                settingLine = index + 1;
            }
            int suffix = text.length();
            while (suffix > 0 && text.charAt(suffix - 1) == '\\') {
                suffix--;
            }
            boolean continued = (text.length() - suffix) % 2 != 0;
            logical.append(text, 0, text.length() - (continued ? 1 : 0));
            if (logical.length() > MAX_LOGICAL_LENGTH) {
                throw new Rejected(Problem.LIMIT, settingLine);
            }
            if (!continued) {
                property(path, logical.toString(), settingLine, settings, budget);
                logical = null;
            }
        }
        if (logical != null) {
            throw new Rejected(Problem.SYNTAX, settingLine);
        }
        addDocument(documents, documentLine, settings);
        return documents;
    }

    private static boolean separator(String[] lines, int count, int index) {
        String line = lines[index];
        if (!line.equals("#---") && !line.equals("!---")) {
            return false;
        }
        String comment = line.substring(0, 1);
        return (index == 0 || !lines[index - 1].stripLeading().startsWith(comment))
                && (index + 1 == count || !lines[index + 1].stripLeading().startsWith(comment));
    }

    private void property(String path, String text, int line, Map<String, Setting> settings, Budget budget) {
        int end = 0;
        while (end < text.length()) {
            char value = text.charAt(end);
            if (value == '=' || value == ':' || isPropertySpace(value)) {
                break;
            }
            end += value == '\\' && end + 1 < text.length() ? 2 : 1;
        }
        int start = skipPropertySpace(text, end);
        if (start < text.length() && (text.charAt(start) == '=' || text.charAt(start) == ':')) {
            start = skipPropertySpace(text, start + 1);
        }
        String key = unescape(text.substring(0, end), line);
        addSetting(settings, key, List.of(unescape(text.substring(start), line)), true, path, line, budget);
    }

    private static boolean isPropertySpace(char value) {
        return value == ' ' || value == '\t' || value == '\f';
    }

    private static int skipPropertySpace(String value, int start) {
        while (start < value.length() && isPropertySpace(value.charAt(start))) {
            start++;
        }
        return start;
    }

    private static String unescape(String text, int line) {
        StringBuilder value = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current != '\\') {
                value.append(current);
                continue;
            }
            if (++index == text.length()) {
                throw new Rejected(Problem.SYNTAX, line);
            }
            current = text.charAt(index);
            switch (current) {
                case 't' -> value.append('\t');
                case 'r' -> value.append('\r');
                case 'n' -> value.append('\n');
                case 'f' -> value.append('\f');
                case 'u' -> {
                    if (index + 4 >= text.length()) {
                        throw new Rejected(Problem.SYNTAX, line);
                    }
                    int code = 0;
                    for (int digits = 0; digits < 4; digits++) {
                        char next = text.charAt(++index);
                        int digit = next <= 127 ? Character.digit(next, 16) : -1;
                        if (digit < 0) {
                            throw new Rejected(Problem.SYNTAX, line);
                        }
                        code = (code << 4) | digit;
                    }
                    value.append((char) code);
                }
                default -> value.append(current);
            }
        }
        return value.toString();
    }

    private List<Document> yaml(String path, String content, Budget budget) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(MAX_DEPTH);
        options.setCodePointLimit(MAX_CHARS);
        options.setTagInspector(tag -> ALLOWED_TAGS.contains(tag));
        List<Document> documents = new ArrayList<>();
        for (Node root : new Yaml(options).composeAll(new StringReader(content))) {
            if (documents.size() == MAX_DOCUMENTS) {
                throw new Rejected(Problem.LIMIT, line(root));
            }
            Map<String, Setting> settings = new LinkedHashMap<>();
            if (root instanceof MappingNode || root instanceof ScalarNode && Tag.NULL.equals(root.getTag())) {
                visitYaml(root, path, "", settings, new IdentityHashMap<>(), 0, budget);
            } else {
                throw new Rejected(Problem.UNSUPPORTED, line(root));
            }
            addDocument(documents, line(root), settings);
        }
        return documents;
    }

    private void visitYaml(Node node, String path, String prefix, Map<String, Setting> settings,
                           IdentityHashMap<Node, Boolean> visited, int depth, Budget budget) {
        validateNode(node, visited, depth, budget);
        if (prefix.length() > MAX_KEY_LENGTH) {
            throw new Rejected(Problem.LIMIT, line(node));
        }
        if (node instanceof MappingNode mapping) {
            Set<String> keys = new HashSet<>();
            for (var entry : mapping.getValue()) {
                Node keyNode = entry.getKeyNode();
                validateNode(keyNode, visited, depth + 1, budget);
                if (!(keyNode instanceof ScalarNode scalar) || !Tag.STR.equals(keyNode.getTag()) || scalar.getValue().isBlank()) {
                    throw new Rejected(Problem.UNSUPPORTED, line(keyNode));
                }
                if (!keys.add(scalar.getValue())) {
                    throw new Rejected(Problem.SYNTAX, line(keyNode));
                }
                String child = prefix.isEmpty() ? scalar.getValue() : prefix + "." + scalar.getValue();
                visitYaml(entry.getValueNode(), path, child, settings, visited, depth + 1, budget);
            }
        } else if (node instanceof SequenceNode sequence) {
            boolean scalars = true;
            int length = 0;
            List<String> values = new ArrayList<>();
            for (Node child : sequence.getValue()) {
                visitYaml(child, path, prefix, null, visited, depth + 1, budget);
                if (child instanceof ScalarNode scalar && !Tag.NULL.equals(child.getTag())) {
                    length += scalar.getValue().length() + 1;
                    if (length > MAX_LOGICAL_LENGTH || values.size() >= 128) {
                        throw new Rejected(Problem.LIMIT, line(child));
                    }
                    values.add(scalar.getValue());
                } else {
                    scalars = false;
                }
            }
            if (settings != null) {
                addSetting(settings, prefix, scalars ? values : null, false, path, line(node), budget);
            }
        } else if (node instanceof ScalarNode scalar && settings != null && !prefix.isEmpty()) {
            addSetting(settings, prefix, Tag.NULL.equals(node.getTag()) ? null : List.of(scalar.getValue()),
                    true, path, line(node), budget);
        }
    }

    private void validateNode(Node node, IdentityHashMap<Node, Boolean> visited, int depth, Budget budget) {
        if (depth > MAX_DEPTH || ++budget.nodes > MAX_NODES) {
            throw new Rejected(Problem.LIMIT, line(node));
        }
        if (!ALLOWED_TAGS.contains(node.getTag()) || node.isTwoStepsConstruction() || visited.put(node, Boolean.TRUE) != null) {
            throw new Rejected(Problem.UNSUPPORTED, line(node));
        }
        if (node instanceof ScalarNode scalar && scalar.getValue().length() > MAX_LOGICAL_LENGTH) {
            throw new Rejected(Problem.LIMIT, line(node));
        }
    }

    private static int line(Node node) {
        return node.getStartMark() == null ? 1 : node.getStartMark().getLine() + 1;
    }

    private static void addDocument(List<Document> documents, int line, Map<String, Setting> settings) {
        if (documents.size() == MAX_DOCUMENTS) {
            throw new Rejected(Problem.LIMIT, line);
        }
        documents.add(new Document(Collections.unmodifiableMap(settings), line));
    }

    private static void addSetting(Map<String, Setting> settings, String rawKey, List<String> values, boolean scalar,
                                   String path, int line, Budget budget) {
        if (rawKey.length() > MAX_KEY_LENGTH || ++budget.settings > MAX_SETTINGS) {
            throw new Rejected(Problem.LIMIT, line);
        }
        if (rawKey.isBlank() || rawKey.chars().anyMatch(Character::isISOControl)) {
            throw new Rejected(Problem.SYNTAX, line);
        }
        boolean known = values != null && values.stream().noneMatch(value -> value.contains("${") || value.contains("#{")
                || value.chars().anyMatch(character -> character == 0));
        Setting setting = new Setting(known ? List.copyOf(values) : List.of(), scalar, known, path, line);
        settings.merge(key(rawKey), setting, Setting::agreeOrUnresolved);
    }

    enum Problem { SYNTAX, UNSUPPORTED, LIMIT }

    record Result(List<Document> documents, Problem problem, Integer line, int settings) {
        boolean usable() {
            return problem == null;
        }
    }

    record Document(Map<String, Setting> items, int line) { }

    record Setting(List<String> values, boolean scalar, boolean known, String path, int line) {
        String text() {
            return known && scalar ? values.get(0) : null;
        }

        Setting agreeOrUnresolved(Setting other) {
            if (known && other.known && scalar == other.scalar && values.equals(other.values)) {
                return other;
            }
            return unresolvedAt(other.path, other.line);
        }

        static Setting unresolvedAt(String path, int line) {
            return new Setting(List.of(), false, false, path, line);
        }
    }

    private static final class Budget {
        private int nodes;
        private int settings;
    }

    private static final class Rejected extends RuntimeException {
        private final Problem problem;
        private final int line;

        Rejected(Problem problem, int line) {
            this.problem = problem;
            this.line = line;
        }
    }
}
