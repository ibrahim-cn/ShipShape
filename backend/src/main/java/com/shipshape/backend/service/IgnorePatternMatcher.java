package com.shipshape.backend.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Bounded, path-only matching. The two dialects intentionally do not share scope or negation semantics. */
final class IgnorePatternMatcher {
    static final int MAX_CHARS = 100_000;
    static final int MAX_LINES = 3_000;
    static final int MAX_PATTERN_LENGTH = 512;
    static final int MAX_PATTERNS = 1_000;

    enum Dialect { GIT, DOCKER }

    enum Problem { SYNTAX, LIMIT }

    record Policy(Dialect dialect, List<Rule> rules, Problem problem, Integer problemLine) {
        boolean usable() {
            return problem == null;
        }
    }

    record Rule(int line, boolean negated, boolean directoryOnly, boolean basenameOnly, List<Segment> segments) {
    }

    static Policy parse(String content, Dialect dialect, int remainingPatterns) {
        if (content == null) {
            return new Policy(dialect, List.of(), Problem.SYNTAX, null);
        }
        if (content.length() > MAX_CHARS) {
            return new Policy(dialect, List.of(), Problem.LIMIT, null);
        }
        String[] lines = content.split("\n", -1);
        int lineCount = lines.length - (content.endsWith("\n") ? 1 : 0);
        if (lineCount > MAX_LINES) {
            return new Policy(dialect, List.of(), Problem.LIMIT, null);
        }
        List<Rule> rules = new ArrayList<>();
        for (int index = 0; index < lineCount; index++) {
            String line = lines[index];
            if (index == 0 && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.length() > MAX_PATTERN_LENGTH) {
                return new Policy(dialect, List.of(), Problem.LIMIT, index + 1);
            }
            if (line.startsWith("#")) {
                continue;
            }
            line = dialect == Dialect.GIT ? trimGitTrailingSpaces(line) : line.strip();
            if (line.isEmpty()) {
                continue;
            }
            try {
                Rule rule = parseRule(line, dialect, index + 1);
                if (rule != null) {
                    if (rules.size() >= Math.min(MAX_PATTERNS, remainingPatterns)) {
                        return new Policy(dialect, List.of(), Problem.LIMIT, index + 1);
                    }
                    rules.add(rule);
                }
            } catch (UnsupportedPattern ex) {
                // A skipped later pattern could reverse earlier matches; do not use a partial policy.
                return new Policy(dialect, List.of(), Problem.SYNTAX, index + 1);
            }
        }
        return new Policy(dialect, List.copyOf(rules), null, null);
    }

    private static Rule parseRule(String text, Dialect dialect, int line) {
        boolean negated = text.startsWith("!");
        if (negated) {
            text = text.substring(1);
            if (dialect == Dialect.DOCKER) {
                text = text.strip();
            }
        }
        if (text.isEmpty() || text.chars().anyMatch(value -> Character.isISOControl(value) && value != '\t')) {
            throw new UnsupportedPattern();
        }
        boolean directoryOnly = false;
        boolean basenameOnly = false;
        if (dialect == Dialect.GIT) {
            if ("/".equals(text)) {
                return null;
            }
            directoryOnly = text.endsWith("/");
            if (directoryOnly) {
                text = text.substring(0, text.length() - 1);
            }
            basenameOnly = !text.contains("/");
            if (text.startsWith("/")) {
                text = text.substring(1);
            }
        } else {
            text = cleanDockerPattern(text);
            if (text.isEmpty()) {
                return null; // Docker ignores the historic '.' pattern.
            }
        }
        List<Segment> segments = new ArrayList<>();
        for (String segment : text.split("/", -1)) {
            if (segment.isEmpty()) {
                throw new UnsupportedPattern();
            }
            segments.add(parseSegment(segment, dialect));
        }
        return new Rule(line, negated, directoryOnly, basenameOnly, List.copyOf(segments));
    }

    private static String trimGitTrailingSpaces(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ' ') {
            int escape = end - 2;
            while (escape >= 0 && text.charAt(escape) == '\\') {
                escape--;
            }
            if ((end - 2 - escape) % 2 == 1) {
                break;
            }
            end--;
        }
        return text.substring(0, end);
    }

    private static String cleanDockerPattern(String text) {
        List<String> components = new ArrayList<>();
        for (String part : text.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (components.isEmpty()) {
                    throw new UnsupportedPattern();
                }
                components.remove(components.size() - 1);
            } else {
                components.add(part);
            }
        }
        return String.join("/", components);
    }

    private static Segment parseSegment(String text, Dialect dialect) {
        if ("**".equals(text)) {
            return new Segment(true, List.of());
        }
        int[] pattern = units(text, dialect);
        List<Token> tokens = new ArrayList<>();
        for (int index = 0; index < pattern.length; index++) {
            int character = pattern[index];
            switch (character) {
                case '*' -> {
                    if (index + 1 < pattern.length && pattern[index + 1] == '*' && dialect == Dialect.DOCKER) {
                        throw new UnsupportedPattern(); // Cross-directory ** is supported as a whole segment.
                    }
                    if (tokens.isEmpty() || tokens.get(tokens.size() - 1).kind() != Kind.STAR) {
                        tokens.add(new Token(Kind.STAR, 0, null));
                    }
                }
                case '?' -> tokens.add(new Token(Kind.QUESTION, 0, null));
                case '[' -> {
                    CharacterSet set = parseSet(pattern, index + 1, dialect);
                    tokens.add(new Token(Kind.SET, 0, set));
                    index = set.end();
                }
                case '\\' -> {
                    if (++index == pattern.length) {
                        throw new UnsupportedPattern();
                    }
                    tokens.add(new Token(Kind.LITERAL, pattern[index], null));
                }
                default -> tokens.add(new Token(Kind.LITERAL, character, null));
            }
        }
        return new Segment(false, List.copyOf(tokens));
    }

    private static CharacterSet parseSet(int[] pattern, int start, Dialect dialect) {
        boolean negated = start < pattern.length && (pattern[start] == '^'
                || (pattern[start] == '!' && dialect == Dialect.GIT));
        int index = start + (negated ? 1 : 0);
        List<Range> ranges = new ArrayList<>();
        if (index < pattern.length && pattern[index] == ']' && dialect == Dialect.GIT) {
            ranges.add(new Range(']', ']'));
            index++;
        }
        while (index < pattern.length && pattern[index] != ']') {
            Atom first = readSetAtom(pattern, index, dialect);
            index = first.next();
            int last = first.value();
            if (index + 1 < pattern.length && pattern[index] == '-' && pattern[index + 1] != ']') {
                Atom end = readSetAtom(pattern, index + 1, dialect);
                index = end.next();
                last = end.value();
                if (last < first.value()) {
                    throw new UnsupportedPattern();
                }
            }
            ranges.add(new Range(first.value(), last));
        }
        if (ranges.isEmpty() || index == pattern.length) {
            throw new UnsupportedPattern();
        }
        return new CharacterSet(negated, List.copyOf(ranges), index);
    }

    private static Atom readSetAtom(int[] pattern, int index, Dialect dialect) {
        int value = pattern[index++];
        if (value == '\\') {
            if (index == pattern.length) {
                throw new UnsupportedPattern();
            }
            value = pattern[index++];
        } else if ((value == '[' && index < pattern.length && pattern[index] == ':')
                || (value == '-' && dialect == Dialect.DOCKER)) {
            throw new UnsupportedPattern();
        }
        return new Atom(value, index);
    }

    /** Git checks one path entry; the caller walks parents before ever consulting child policies. */
    static Rule lastGitMatch(Policy policy, String relativePath, boolean directory, Budget budget) {
        return lastMatch(policy, relativePath, directory, budget);
    }

    /** Docker applies each pattern to the path and its parents, including exception patterns. */
    static Rule lastDockerMatch(Policy policy, String relativePath, Budget budget) {
        return lastMatch(policy, relativePath, false, budget);
    }

    private static Rule lastMatch(Policy policy, String relativePath, boolean directory, Budget budget) {
        if (policy.rules().isEmpty()) {
            budget.spend(1);
            return null;
        }
        budget.spend(1 + relativePath.length());
        int[][] path = Arrays.stream(relativePath.split("/", -1))
                .map(segment -> units(segment, policy.dialect())).toArray(int[][]::new);
        // Since every applicable rule is order-sensitive, the last matching rule decides inclusion.
        for (int index = policy.rules().size() - 1; index >= 0; index--) {
            Rule rule = policy.rules().get(index);
            budget.spend(1);
            if (rule.directoryOnly() && !directory) {
                continue;
            }
            if (rule.basenameOnly() ? matchesSegment(rule.segments().get(0), path[path.length - 1], budget)
                    : matchesPath(rule.segments(), path, policy.dialect() == Dialect.DOCKER, budget)) {
                return rule;
            }
        }
        return null;
    }

    private static boolean matchesPath(List<Segment> pattern, int[][] path, boolean parentMatches, Budget budget) {
        budget.spend((long) pattern.size() * (path.length + 1));
        boolean[] previous = new boolean[path.length + 1];
        boolean[] next = new boolean[path.length + 1];
        previous[0] = true;
        for (int row = 0; row < pattern.size(); row++) {
            Segment segment = pattern.get(row);
            next[0] = segment.globstar() && row < pattern.size() - 1 && previous[0];
            for (int column = 1; column <= path.length; column++) {
                if (segment.globstar()) {
                    // A trailing '/**' matches descendants, but not the directory itself.
                    next[column] = (row < pattern.size() - 1 ? previous[column] : previous[column - 1]) || next[column - 1];
                } else {
                    next[column] = previous[column - 1] && matchesSegment(segment, path[column - 1], budget);
                }
            }
            boolean[] swap = previous;
            previous = next;
            next = swap;
        }
        if (parentMatches) {
            for (int column = 1; column < path.length; column++) {
                if (previous[column]) {
                    return true;
                }
            }
        }
        return previous[path.length];
    }

    private static boolean matchesSegment(Segment segment, int[] path, Budget budget) {
        if (segment.globstar()) {
            return true;
        }
        budget.spend((long) segment.tokens().size() * (path.length + 1));
        boolean[] previous = new boolean[path.length + 1];
        boolean[] next = new boolean[path.length + 1];
        previous[0] = true;
        for (Token token : segment.tokens()) {
            next[0] = token.kind() == Kind.STAR && previous[0];
            for (int column = 1; column <= path.length; column++) {
                next[column] = token.kind() == Kind.STAR ? previous[column] || next[column - 1]
                        : previous[column - 1] && token.accepts(path[column - 1], budget);
            }
            boolean[] swap = previous;
            previous = next;
            next = swap;
        }
        return previous[path.length];
    }

    private static int[] units(String text, Dialect dialect) {
        if (dialect == Dialect.DOCKER) {
            return text.codePoints().toArray();
        }
        byte[] encoded = text.getBytes(StandardCharsets.UTF_8);
        int[] result = new int[encoded.length];
        for (int index = 0; index < encoded.length; index++) {
            result[index] = encoded[index] & 0xff;
        }
        return result;
    }

    static final class Budget {
        private long remaining;

        Budget(long remaining) {
            this.remaining = remaining;
        }

        void spend(long amount) {
            if (amount > remaining) {
                throw new MatchLimit();
            }
            remaining -= amount;
        }
    }

    static final class MatchLimit extends RuntimeException {
    }

    private static final class UnsupportedPattern extends RuntimeException {
    }

    private enum Kind { STAR, QUESTION, LITERAL, SET }

    private record Segment(boolean globstar, List<Token> tokens) {
    }

    private record Token(Kind kind, int literal, CharacterSet set) {
        boolean accepts(int value, Budget budget) {
            return switch (kind) {
                case LITERAL -> value == literal;
                case SET -> set.accepts(value, budget);
                case QUESTION, STAR -> true;
            };
        }
    }

    private record CharacterSet(boolean negated, List<Range> ranges, int end) {
        boolean accepts(int value, Budget budget) {
            budget.spend(ranges.size());
            for (Range range : ranges) {
                if (value >= range.first() && value <= range.last()) {
                    return !negated;
                }
            }
            return negated;
        }
    }

    private record Atom(int value, int next) {
    }

    private record Range(int first, int last) {
    }
}
