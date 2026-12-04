package com.shipshape.backend.service;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Secure bounded parsers for uploaded text only. Internal values are not response DTOs. */
final class DependencyManifestParser {
    static final int MAX_CHARS = 512_000;
    static final int MAX_DEPTH = 32;
    static final int MAX_JSON_TOKENS = 40_000;
    static final int MAX_XML_ELEMENTS = 12_000;
    static final int MAX_DECLARATIONS = 512;
    static final int MAX_LOCK_ENTRIES = 2_000;
    static final int MAX_VALUE = 8_192;
    static final List<String> GROUPS = List.of("dependencies", "devDependencies", "optionalDependencies", "peerDependencies");
    private static final String MAVEN_NS = "http://maven.apache.org/POM/4.0.0";
    private static final Pattern NPM_NAME = Pattern.compile("(?:@[A-Za-z0-9][A-Za-z0-9._-]*/)?[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxDocumentLength(MAX_CHARS).maxNestingDepth(MAX_DEPTH)
                    .maxTokenCount(MAX_JSON_TOKENS).maxNameLength(512).maxStringLength(MAX_VALUE).maxNumberLength(64)
                    .build()).build()).build();

    static Format format(String path) {
        String name = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
        return switch (name) {
            case "pom.xml" -> Format.MAVEN;
            case "package.json" -> Format.NPM;
            case "package-lock.json", "npm-shrinkwrap.json" -> Format.LOCK;
            default -> null;
        };
    }

    Result parse(Format format, String content) {
        if (content == null || content.isBlank()) {
            return new Result(null, Problem.INVALID, null);
        }
        if (content.length() > MAX_CHARS) {
            return new Result(null, Problem.LIMIT, null);
        }
        try {
            Data data = switch (format) {
                case MAVEN -> maven(xml(content));
                case NPM -> npm(json(content));
                case LOCK -> lock(json(content));
            };
            return new Result(data, null, null);
        } catch (Rejection ex) {
            return new Result(null, ex.problem, ex.line);
        } catch (StreamConstraintsException ex) {
            return new Result(null, Problem.LIMIT, null);
        } catch (JacksonException ex) {
            var location = ex.getLocation();
            return new Result(null, Problem.INVALID, location == null ? null : positive(location.getLineNr()));
        } catch (SAXParseException ex) {
            return new Result(null, Problem.INVALID, positive(ex.getLineNumber()));
        } catch (ParserConfigurationException | SAXException | IOException ex) {
            // A parser without all required controls is not retried with permissive settings.
            return new Result(null, Problem.UNSUPPORTED, null);
        }
    }

    private Xml xml(String content) throws ParserConfigurationException, SAXException, IOException {
        SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        var reader = factory.newSAXParser().getXMLReader();
        reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        reader.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        XmlReader handler = new XmlReader();
        reader.setContentHandler(handler);
        reader.setErrorHandler(handler);
        reader.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entities are disabled."); });
        reader.parse(new InputSource(new StringReader(content)));
        return handler.root;
    }

    private Maven maven(Xml root) {
        if (root == null || !"project".equals(root.name) || !(root.namespace.isEmpty() || MAVEN_NS.equals(root.namespace))) {
            throw reject(Problem.INVALID, root == null ? null : root.line);
        }
        String model = root.text("modelVersion");
        if (model != null && !"4.0.0".equals(model)) {
            throw reject(Problem.UNSUPPORTED, root.element("modelVersion").line);
        }
        Map<String, String> properties = new LinkedHashMap<>();
        Xml propertyBlock = root.element("properties");
        if (propertyBlock != null) {
            for (Xml entry : propertyBlock.children) {
                if (!root.namespace.equals(entry.namespace) || !entry.children.isEmpty()) {
                    throw reject(Problem.UNSUPPORTED, entry.line);
                }
                if (properties.size() >= MAX_DECLARATIONS && !properties.containsKey(entry.name)) {
                    throw reject(Problem.LIMIT, entry.line);
                }
                properties.merge(entry.name, entry.text, (a, b) -> a.equals(b) ? a : "");
            }
        }
        for (String key : List.of("groupId", "artifactId", "version")) {
            String value = root.text(key);
            if (value != null) {
                properties.put("project." + key, value);
                properties.put("pom." + key, value);
            }
        }
        Xml management = root.element("dependencyManagement");
        List<Artifact> direct = artifacts(root.element("dependencies"));
        List<Artifact> managed = artifacts(management == null ? null : management.element("dependencies"));
        if (direct.size() + managed.size() > MAX_DECLARATIONS) {
            throw reject(Problem.LIMIT, root.line);
        }
        Xml profiles = root.element("profiles");
        boolean conditional = profiles != null && profiles.elements("profile").stream().anyMatch(profile ->
                profile.element("dependencies") != null || profile.element("dependencyManagement") != null
                        || profile.element("properties") != null);
        return new Maven(direct, managed, Collections.unmodifiableMap(properties), root.element("parent") != null, conditional);
    }

    private List<Artifact> artifacts(Xml container) {
        if (container == null) {
            return List.of();
        }
        List<Artifact> declarations = new ArrayList<>();
        for (Xml dependency : container.children) {
            if (!"dependency".equals(dependency.name) || !container.namespace.equals(dependency.namespace)) {
                throw reject(Problem.UNSUPPORTED, dependency.line);
            }
            if (declarations.size() == MAX_DECLARATIONS) {
                throw reject(Problem.LIMIT, dependency.line);
            }
            String group = dependency.text("groupId");
            String name = dependency.text("artifactId");
            if (group == null || group.isBlank() || name == null || name.isBlank()) {
                throw reject(Problem.INVALID, dependency.line);
            }
            declarations.add(new Artifact(group, name, defaultValue(dependency.text("type"), "jar"),
                    defaultValue(dependency.text("classifier"), ""), dependency.text("version"),
                    defaultValue(dependency.text("scope"), "compile"), defaultValue(dependency.text("optional"), "false"),
                    dependency.line));
        }
        return List.copyOf(declarations);
    }

    private static String defaultValue(String value, String fallback) {
        return value == null ? fallback : value;
    }

    private Json json(String content) {
        try (JsonParser parser = JSON.createParser(content)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw reject(Problem.INVALID, jsonLine(parser));
            }
            Json root = jsonValue(parser, null);
            if (parser.nextToken() != null) {
                throw reject(Problem.INVALID, jsonLine(parser));
            }
            return root;
        }
    }

    private Json jsonValue(JsonParser parser, String owner) {
        Integer line = jsonLine(parser);
        return switch (parser.currentToken()) {
            case START_OBJECT -> {
                Map<String, Json> values = new LinkedHashMap<>();
                JsonToken token;
                while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                    if (token != JsonToken.PROPERTY_NAME) {
                        throw reject(Problem.INVALID, jsonLine(parser));
                    }
                    String key = parser.currentName();
                    if (values.containsKey(key)) {
                        throw reject(owner != null && GROUPS.contains(owner) ? Problem.DUPLICATE_DEPENDENCY : Problem.INVALID, jsonLine(parser));
                    }
                    if (parser.nextToken() == null) {
                        throw reject(Problem.INVALID, jsonLine(parser));
                    }
                    values.put(key, jsonValue(parser, key));
                }
                yield new Json(values, null, true, line);
            }
            case START_ARRAY -> {
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() == null) {
                        throw reject(Problem.INVALID, jsonLine(parser));
                    }
                    jsonValue(parser, ""); // Validate the complete document, but arrays are not needed by these rules.
                }
                yield new Json(null, null, false, line);
            }
            case VALUE_STRING -> new Json(null, parser.getString(), true, line);
            case VALUE_NUMBER_INT, VALUE_TRUE, VALUE_FALSE -> new Json(null, parser.getText(), false, line);
            case VALUE_NULL, VALUE_NUMBER_FLOAT -> new Json(null, null, false, line);
            default -> throw reject(Problem.INVALID, line);
        };
    }

    private static Integer jsonLine(JsonParser parser) {
        var location = parser.currentTokenLocation();
        return location == null ? null : positive(location.getLineNr());
    }

    private Npm npm(Json manifest) {
        Map<String, Map<String, Declaration>> groups = new LinkedHashMap<>();
        int count = 0;
        for (String group : GROUPS) {
            Json section = manifest.object.get(group);
            Map<String, Declaration> entries = new LinkedHashMap<>();
            if (section != null) {
                if (section.object == null) {
                    throw reject(Problem.INVALID, section.line);
                }
                for (var entry : section.object.entrySet()) {
                    if (!validName(entry.getKey()) || entry.getValue().string() == null) {
                        throw reject(Problem.INVALID, entry.getValue().line);
                    }
                    if (++count > MAX_DECLARATIONS) {
                        throw reject(Problem.LIMIT, entry.getValue().line);
                    }
                    entries.put(entry.getKey(), new Declaration(entry.getValue().string().strip(), entry.getValue().line));
                }
            }
            groups.put(group, Collections.unmodifiableMap(entries));
        }
        boolean unsupported = manifest.object.containsKey("overrides") || manifest.object.containsKey("bundledDependencies")
                || manifest.object.containsKey("bundleDependencies");
        return new Npm(manifest.optionalString("name"), manifest.optionalString("version"),
                Collections.unmodifiableMap(groups), count, manifest.object.containsKey("workspaces"), unsupported);
    }

    private Lock lock(Json root) {
        Json version = root.object.get("lockfileVersion");
        if (version == null || version.isString || version.text == null || !version.text.matches("[1-9][0-9]*")) {
            throw reject(Problem.INVALID, version == null ? root.line : version.line);
        }
        int format = switch (version.text) {
            case "1" -> 1;
            case "2" -> 2;
            case "3" -> 3;
            default -> throw reject(Problem.UNSUPPORTED, version.line);
        };
        Map<String, Locked> entries = new LinkedHashMap<>();
        Npm manifest = null;
        boolean workspace = root.object.containsKey("workspaces");
        if (format == 1) {
            Json dependencies = root.object.get("dependencies");
            if (dependencies != null) {
                if (dependencies.object == null) {
                    throw reject(Problem.INVALID, dependencies.line);
                }
                for (var entry : dependencies.object.entrySet()) {
                    addLocked(entries, entry.getKey(), entry.getValue());
                }
            }
        } else {
            Json packages = root.object.get("packages");
            if (packages == null || packages.object == null) {
                throw reject(Problem.UNSUPPORTED, packages == null ? root.line : packages.line);
            }
            Json own = packages.object.get("");
            if (own == null || own.object == null) {
                throw reject(Problem.UNSUPPORTED, packages.line);
            }
            manifest = npm(own);
            workspace |= manifest.workspace;
            for (var entry : packages.object.entrySet()) {
                String key = entry.getKey();
                if (!key.startsWith("node_modules/")) {
                    continue;
                }
                String name = key.substring("node_modules/".length());
                if (validName(name)) {
                    addLocked(entries, name, entry.getValue());
                } else if (!key.contains("/node_modules/")) {
                    throw reject(Problem.INVALID, entry.getValue().line);
                }
            }
        }
        return new Lock(format, manifest, root.optionalString("name"), root.optionalString("version"),
                Collections.unmodifiableMap(entries), workspace);
    }

    private void addLocked(Map<String, Locked> out, String name, Json value) {
        if (!validName(name) || value.object == null) {
            throw reject(Problem.INVALID, value.line);
        }
        if (out.size() == MAX_LOCK_ENTRIES) {
            throw reject(Problem.LIMIT, value.line);
        }
        Json link = value.object.get("link");
        if (link != null && (link.isString || !("true".equals(link.text) || "false".equals(link.text)))) {
            throw reject(Problem.INVALID, link.line);
        }
        out.put(name, new Locked(value.optionalString("name"), value.optionalString("version"),
                link != null && "true".equals(link.text), value.line));
    }

    private static boolean validName(String name) {
        return name.length() <= 214 && NPM_NAME.matcher(name).matches();
    }

    private static Integer positive(int line) { return line > 0 ? line : null; }

    private static Rejection reject(Problem problem, Integer line) { return new Rejection(problem, line); }

    enum Format { MAVEN, NPM, LOCK }
    enum Problem { INVALID, DUPLICATE_DEPENDENCY, UNSUPPORTED, LIMIT }

    record Result(Data data, Problem problem, Integer line) {
        boolean usable() { return problem == null; }
    }

    sealed interface Data permits Maven, Npm, Lock { int entries(); }

    record Maven(List<Artifact> direct, List<Artifact> managed, Map<String, String> properties, boolean parent,
                 boolean conditional) implements Data {
        @Override public int entries() { return direct.size() + managed.size() + properties.size(); }
    }

    record Artifact(String group, String artifact, String type, String classifier, String version, String scope,
                    String optional, Integer line) { }

    record Npm(String name, String version, Map<String, Map<String, Declaration>> groups, int entries, boolean workspace,
               boolean unsupported) implements Data { }

    record Declaration(String spec, Integer line) { }

    record Lock(int format, Npm root, String name, String version, Map<String, Locked> packages,
                boolean workspace) implements Data {
        @Override public int entries() { return packages.size() + (root == null ? 0 : root.entries()); }
    }

    record Locked(String name, String version, boolean link, Integer line) { }

    private record Json(Map<String, Json> object, String text, boolean isString, Integer line) {
        String string() { return isString && object == null ? text : null; }

        String optionalString(String field) {
            Json value = object.get(field);
            if (value == null) {
                return null;
            }
            if (value.string() == null) {
                throw reject(Problem.INVALID, value.line);
            }
            return value.string().strip();
        }
    }

    private record Xml(String namespace, String name, String text, Integer line, List<Xml> children) {
        List<Xml> elements(String wanted) {
            List<Xml> result = new ArrayList<>();
            for (Xml child : children) {
                if (wanted.equals(child.name)) {
                    if (!namespace.equals(child.namespace)) {
                        throw reject(Problem.UNSUPPORTED, child.line);
                    }
                    result.add(child);
                }
            }
            return result;
        }

        Xml element(String wanted) {
            List<Xml> result = elements(wanted);
            if (result.size() > 1) {
                throw reject(Problem.INVALID, result.get(1).line);
            }
            return result.isEmpty() ? null : result.get(0);
        }

        String text(String wanted) {
            Xml element = element(wanted);
            if (element != null && !element.children.isEmpty()) {
                throw reject(Problem.UNSUPPORTED, element.line);
            }
            return element == null ? null : element.text;
        }
    }

    private static final class XmlReader extends DefaultHandler {
        private final Deque<Frame> stack = new ArrayDeque<>();
        private Locator locator;
        private Xml root;
        private int elements;

        @Override public void setDocumentLocator(Locator locator) { this.locator = locator; }

        @Override public void startElement(String namespace, String name, String qName, Attributes attributes) {
            Integer line = locator == null ? null : positive(locator.getLineNumber());
            if (stack.size() >= MAX_DEPTH || ++elements > MAX_XML_ELEMENTS) {
                throw reject(Problem.LIMIT, line);
            }
            stack.push(new Frame(namespace, name, line));
        }

        @Override public void characters(char[] chars, int start, int length) {
            Frame frame = stack.peek();
            if (frame != null) {
                if (frame.text.length() + length > MAX_VALUE) {
                    throw reject(Problem.LIMIT, frame.line);
                }
                frame.text.append(chars, start, length);
            }
        }

        @Override public void endElement(String namespace, String name, String qName) {
            Frame frame = stack.pop();
            Xml element = new Xml(frame.namespace, frame.name, frame.text.toString().strip(), frame.line, frame.children);
            if (stack.isEmpty()) {
                root = element;
            } else {
                stack.peek().children.add(element);
            }
        }

        @Override public void error(SAXParseException ex) throws SAXException { throw ex; }
        @Override public void fatalError(SAXParseException ex) throws SAXException { throw ex; }
    }

    private static final class Frame {
        private final String namespace;
        private final String name;
        private final Integer line;
        private final StringBuilder text = new StringBuilder();
        private final List<Xml> children = new ArrayList<>();

        private Frame(String namespace, String name, Integer line) {
            this.namespace = namespace;
            this.name = name;
            this.line = line;
        }
    }

    private static final class Rejection extends RuntimeException {
        private final Problem problem;
        private final Integer line;
        private Rejection(Problem problem, Integer line) { this.problem = problem; this.line = line; }
    }
}
