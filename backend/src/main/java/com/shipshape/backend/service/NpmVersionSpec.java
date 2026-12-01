package com.shipshape.backend.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Bounded offline comparison of literal npm SemVer versions and common range forms. */
final class NpmVersionSpec {
    private static final int MAX_LENGTH = 256;
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9-]+");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern TAG = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,39}");

    enum Match { MATCH, MISMATCH, UNKNOWN }

    private NpmVersionSpec() {
    }

    static Match compare(String specification, String lockedVersion) {
        Partial locked = partial(lockedVersion);
        List<Range> ranges = ranges(specification);
        if (locked == null || locked.parts != 3 || ranges == null) {
            return Match.UNKNOWN;
        }
        return ranges.stream().anyMatch(range -> range.accepts(locked.version)) ? Match.MATCH : Match.MISMATCH;
    }

    static boolean reproduciblePin(String version) {
        Partial parsed = partial(version);
        return parsed != null && parsed.parts == 3;
    }

    static boolean knownFloating(String specification) {
        if (specification == null || specification.length() > MAX_LENGTH) {
            return false;
        }
        String value = specification.strip();
        if (value.startsWith("=") && reproduciblePin(value.substring(1).strip())) {
            return false;
        }
        return !reproduciblePin(value) && (ranges(value) != null || TAG.matcher(value).matches());
    }

    private static List<Range> ranges(String specification) {
        if (specification == null || specification.length() > MAX_LENGTH) {
            return null;
        }
        String[] branches = specification.strip().split("\\|\\|", -1);
        if (branches.length > 8) {
            return null;
        }
        List<Range> ranges = new ArrayList<>();
        for (String branch : branches) {
            String value = branch.strip();
            if (value.isEmpty() && branches.length > 1) {
                return null;
            }
            Range range = new Range();
            String[] hyphen = value.split("\\s+-\\s+", -1);
            if (hyphen.length == 2) {
                Partial lower = partial(hyphen[0]);
                Partial upper = partial(hyphen[1]);
                if (lower == null || upper == null) {
                    return null;
                }
                range.notePrerelease(lower.version);
                range.notePrerelease(upper.version);
                if (lower.parts > 0) {
                    range.add(Op.GE, lower.version);
                }
                if (upper.parts == 3) {
                    range.add(Op.LE, upper.version);
                } else if (upper.parts > 0) {
                    range.add(Op.LT, upper.nextPrefix());
                }
            } else {
                String[] terms = value.replaceAll("(<=|>=|~>|[<>=~^])\\s+", "$1").split("\\s+");
                if (hyphen.length != 1 || terms.length > 16) {
                    return null;
                }
                for (String term : terms) {
                    if (!term.isEmpty() && !addTerm(range, term)) {
                        return null;
                    }
                }
            }
            ranges.add(range);
        }
        return ranges;
    }

    private static boolean addTerm(Range range, String term) {
        String operator = "";
        for (String prefix : List.of(">=", "<=", "~>", ">", "<", "=", "^", "~")) {
            if (term.startsWith(prefix)) {
                operator = prefix;
                break;
            }
        }
        Partial part = partial(term.substring(operator.length()));
        if (part == null) {
            return false;
        }
        Version value = part.version;
        range.notePrerelease(value);
        if (part.parts == 0) {
            range.empty |= operator.equals("<") || operator.equals(">");
            return true;
        }
        switch (operator) {
            case "^" -> {
                range.add(Op.GE, value);
                Version upper = value.major > 0 || part.parts == 1 ? upper(value.major + 1, 0, 0)
                        : value.minor > 0 || part.parts == 2 ? upper(0, value.minor + 1, 0)
                        : upper(0, 0, value.patch + 1);
                range.add(Op.LT, upper);
            }
            case "~", "~>" -> {
                range.add(Op.GE, value);
                range.add(Op.LT, part.parts == 1 ? upper(value.major + 1, 0, 0) : upper(value.major, value.minor + 1, 0));
            }
            case ">=" -> range.add(Op.GE, value);
            case ">" -> {
                if (part.parts == 3) {
                    range.add(Op.GT, value);
                } else {
                    range.add(Op.GE, part.nextPrefix().release());
                }
            }
            case "<" -> range.add(Op.LT, part.parts == 3 ? value : upper(value.major, value.minor, value.patch));
            case "<=" -> range.add(part.parts == 3 ? Op.LE : Op.LT, part.parts == 3 ? value : part.nextPrefix());
            default -> {
                if (part.parts == 3) {
                    range.add(Op.EQ, value);
                } else {
                    range.add(Op.GE, value);
                    range.add(Op.LT, part.nextPrefix());
                }
            }
        }
        return true;
    }

    private static Partial partial(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_LENGTH) {
            return null;
        }
        String value = raw.strip();
        if (value.startsWith("v")) {
            value = value.substring(1);
        }
        int plus = value.indexOf('+');
        if (plus >= 0) {
            if (identifiers(value.substring(plus + 1), false) == null) {
                return null;
            }
            value = value.substring(0, plus);
        }
        int dash = value.indexOf('-');
        List<String> prerelease = dash < 0 ? List.of() : identifiers(value.substring(dash + 1), true);
        if (prerelease == null) {
            return null;
        }
        String[] components = (dash < 0 ? value : value.substring(0, dash)).split("\\.", -1);
        if (components.length > 3) {
            return null;
        }
        long[] numbers = new long[3];
        int parts = 0;
        boolean wildcard = false;
        for (String component : components) {
            if (component.equals("*") || component.equalsIgnoreCase("x")) {
                wildcard = true;
            } else if (wildcard || !NUMBER.matcher(component).matches()) {
                return null;
            } else {
                numbers[parts++] = Long.parseLong(component);
            }
        }
        if (parts < 3 && (dash >= 0 || plus >= 0)) {
            return null;
        }
        return new Partial(new Version(numbers[0], numbers[1], numbers[2], prerelease), parts);
    }

    private static List<String> identifiers(String text, boolean prerelease) {
        List<String> parts = List.of(text.split("\\.", -1));
        if (parts.size() > 32) {
            return null;
        }
        for (String part : parts) {
            if (!IDENTIFIER.matcher(part).matches() || (prerelease && numeric(part) && part.length() > 1 && part.startsWith("0"))) {
                return null;
            }
        }
        return parts;
    }

    private static boolean numeric(String text) {
        return text.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static Version upper(long major, long minor, long patch) {
        return new Version(major, minor, patch, List.of("0"));
    }

    private record Partial(Version version, int parts) {
        Version nextPrefix() {
            return parts == 1 ? upper(version.major + 1, 0, 0) : upper(version.major, version.minor + 1, 0);
        }
    }

    private record Version(long major, long minor, long patch, List<String> prerelease) implements Comparable<Version> {
        Version release() {
            return new Version(major, minor, patch, List.of());
        }

        @Override
        public int compareTo(Version other) {
            int order = Long.compare(major, other.major);
            if (order == 0) order = Long.compare(minor, other.minor);
            if (order == 0) order = Long.compare(patch, other.patch);
            if (order != 0) return order;
            if (prerelease.isEmpty() || other.prerelease.isEmpty()) {
                return Boolean.compare(prerelease.isEmpty(), other.prerelease.isEmpty());
            }
            for (int index = 0; index < Math.min(prerelease.size(), other.prerelease.size()); index++) {
                String first = prerelease.get(index);
                String second = other.prerelease.get(index);
                boolean firstNumber = numeric(first);
                boolean secondNumber = numeric(second);
                if (firstNumber != secondNumber) {
                    return firstNumber ? -1 : 1;
                }
                order = firstNumber ? Integer.compare(first.length(), second.length()) : 0;
                if (order == 0) order = first.compareTo(second);
                if (order != 0) return order;
            }
            return Integer.compare(prerelease.size(), other.prerelease.size());
        }
    }

    private enum Op { EQ, LT, GT, LE, GE }

    private record Constraint(Op op, Version version) {
        boolean accepts(Version candidate) {
            int order = candidate.compareTo(version);
            return switch (op) {
                case EQ -> order == 0;
                case LT -> order < 0;
                case GT -> order > 0;
                case LE -> order <= 0;
                case GE -> order >= 0;
            };
        }
    }

    private static final class Range {
        private final List<Constraint> constraints = new ArrayList<>();
        private final List<Version> prereleaseCores = new ArrayList<>();
        private boolean empty;

        void add(Op op, Version version) {
            constraints.add(new Constraint(op, version));
        }

        void notePrerelease(Version version) {
            if (!version.prerelease.isEmpty()) {
                prereleaseCores.add(version.release());
            }
        }

        boolean accepts(Version version) {
            return !empty && (version.prerelease.isEmpty() || prereleaseCores.contains(version.release()))
                    && constraints.stream().allMatch(constraint -> constraint.accepts(version));
        }
    }
}
