package com.shipshape.backend.service;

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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads the bounded literal subset shared by GitHub Actions and GitLab CI. */
final class PipelineYaml {
    static final int MAX_CHARS = 100_000;
    private static final int MAX_DEPTH = 16;
    private static final int MAX_NODES = 4_000;
    private static final Set<Tag> TAGS = Set.of(Tag.MAP, Tag.SEQ, Tag.STR, Tag.BOOL, Tag.INT, Tag.FLOAT, Tag.NULL);

    private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    static Value read(String content) {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(MAX_DEPTH);
        options.setCodePointLimit(MAX_CHARS);
        options.setTagInspector(TAGS::contains);
        try {
            Node root = new Yaml(options).compose(new StringReader(content));
            if (!(root instanceof MappingNode)) {
                throw new Rejected(false, line(root));
            }
            return new PipelineYaml().visit(root, 0);
        } catch (MarkedYAMLException error) {
            throw new Rejected(false, error.getProblemMark() == null ? null : error.getProblemMark().getLine() + 1);
        } catch (YAMLException error) {
            throw new Rejected(false, null);
        }
    }

    private Value visit(Node node, int depth) {
        if (!TAGS.contains(node.getTag()) || node.isTwoStepsConstruction() || !seen.add(node)) {
            throw new Rejected(false, line(node));
        }
        if (depth > MAX_DEPTH || seen.size() > MAX_NODES) {
            throw new Rejected(true, line(node));
        }
        if (node instanceof ScalarNode scalar) {
            String text = Tag.NULL.equals(node.getTag()) ? null : scalar.getValue();
            return new Value(text, null, null, line(node));
        }
        if (node instanceof SequenceNode sequence) {
            List<Value> items = new ArrayList<>();
            for (Node child : sequence.getValue()) {
                items.add(visit(child, depth + 1));
            }
            return new Value(null, null, List.copyOf(items), line(node));
        }
        var mapping = (MappingNode) node;
        Map<String, Value> fields = new LinkedHashMap<>();
        for (var item : mapping.getValue()) {
            var key = visit(item.getKeyNode(), depth + 1);
            // Use scalar spelling, including YAML 1.1's boolean-tagged `on` key.
            if (key.text() == null || key.text().isBlank() || fields.containsKey(key.text())) {
                throw new Rejected(false, key.line());
            }
            fields.put(key.text(), visit(item.getValueNode(), depth + 1));
        }
        return new Value(null, Collections.unmodifiableMap(fields), null, line(node));
    }

    private static Integer line(Node node) {
        return node == null || node.getStartMark() == null ? null : node.getStartMark().getLine() + 1;
    }

    record Value(String text, Map<String, Value> mapping, List<Value> sequence, Integer line) {
        Value field(String name) { return mapping == null ? null : mapping.get(name); }
        boolean has(String name) { return field(name) != null; }
        List<Value> items() { return sequence == null ? List.of() : sequence; }
    }

    static final class Rejected extends RuntimeException {
        final boolean limited;
        final Integer line;

        Rejected(boolean limited, Integer line) {
            super(null, null, false, false);
            this.limited = limited;
            this.line = line;
        }
    }
}
