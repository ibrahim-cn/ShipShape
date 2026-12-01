package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;

import static com.shipshape.backend.service.IgnorePatternMatcher.Dialect.DOCKER;
import static com.shipshape.backend.service.IgnorePatternMatcher.Dialect.GIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IgnorePatternMatcherTest {
    @Test
    void gitBasenamesMatchAtAnyDepthButLeadingOrEmbeddedSlashesAnchor() {
        var policy = parse("cache\n/root.txt\nconfig/local.txt\n", GIT);
        assertEquals(1, git(policy, "app/deep/cache", false).line());
        assertEquals(2, git(policy, "root.txt", false).line());
        assertNull(git(policy, "app/root.txt", false));
        assertEquals(3, git(policy, "config/local.txt", false).line());
        assertNull(git(policy, "app/config/local.txt", false));
    }

    @Test
    void gitTrailingSlashRestrictsDirectoriesWhileDockerCleansSlashesAndChecksParents() {
        var gitPolicy = parse("cache/\n", GIT);
        assertNull(git(gitPolicy, "cache", false));
        assertEquals(1, git(gitPolicy, "app/cache", true).line());
        var dockerPolicy = parse(" /a/../cache// \n", DOCKER);
        assertEquals(1, docker(dockerPolicy, "cache").line());
        assertEquals(1, docker(dockerPolicy, "cache/file.txt").line());
        assertNull(docker(dockerPolicy, "app/cache/file.txt"));
    }

    @Test
    void dockerChildExceptionsTakeEffectAndLastRuleWins() {
        var policy = parse("data\n!data/sample.txt\ndata/sample.txt\n!data/public.txt\n", DOCKER);
        assertFalse(docker(policy, "data/sample.txt").negated());
        assertEquals(3, docker(policy, "data/sample.txt").line());
        assertTrue(docker(policy, "data/public.txt").negated());
        assertFalse(docker(policy, "data/nested/file").negated());
    }

    @Test
    void gitEscapesCommentAndExceptionMarkersAndTrailingSpaces() {
        var policy = parse("\uFEFF# comment\r\n\\#literal\r\n\\!literal\r\nname\\ \r\nother   \r\n leading\r\n", GIT);
        assertEquals(2, git(policy, "#literal", false).line());
        assertFalse(git(policy, "!literal", false).negated());
        assertEquals(4, git(policy, "name ", false).line());
        assertNull(git(policy, "name", false));
        assertEquals(5, git(policy, "other", false).line());
        assertEquals(6, git(policy, " leading", false).line());
        assertNull(git(policy, "leading", false));
    }

    @Test
    void globstarMatchesZeroOrMoreDirectoriesExceptTrailingDescendantForm() {
        for (var dialect : IgnorePatternMatcher.Dialect.values()) {
            var policy = parse("**/one.txt\na/**/two.txt\nb/**\n", dialect);
            assertEquals(1, match(policy, "one.txt").line());
            assertEquals(1, match(policy, "foo/bar/one.txt").line());
            assertEquals(2, match(policy, "a/two.txt").line());
            assertEquals(2, match(policy, "a/deep/two.txt").line());
            assertNull(match(policy, "b"));
            assertEquals(3, match(policy, "b/inner").line());
        }
    }

    @Test
    void wildcardAndBracketMatchingUseDialectSpecificNegation() {
        var gitPolicy = parse("a[!0-3]?.txt\n", GIT);
        assertEquals(1, git(gitPolicy, "nested/a9x.txt", false).line());
        assertNull(git(gitPolicy, "a2x.txt", false));
        assertNull(git(gitPolicy, "a9.txt", false));
        var dockerPolicy = parse("a[!0-3]?.txt\nb[^0-3]?.txt\n", DOCKER);
        assertEquals(1, docker(dockerPolicy, "a2x.txt").line());
        assertEquals(1, docker(dockerPolicy, "a!x.txt").line());
        assertNull(docker(dockerPolicy, "a9x.txt"));
        assertEquals(2, docker(dockerPolicy, "b9x.txt").line());
        assertNull(docker(dockerPolicy, "b2x.txt"));
    }

    @Test
    void malformedOrUnsupportedPatternsNeverLeaveAPartiallyUsablePolicy() {
        var malformed = IgnorePatternMatcher.parse(".env\n[broken\n", GIT, 100);
        assertEquals(IgnorePatternMatcher.Problem.SYNTAX, malformed.problem());
        assertEquals(2, malformed.problemLine());
        assertTrue(malformed.rules().isEmpty());
        assertFalse(IgnorePatternMatcher.parse("foo**bar\n", DOCKER, 100).usable());
        assertFalse(IgnorePatternMatcher.parse("../outside\n", DOCKER, 100).usable());
        assertFalse(IgnorePatternMatcher.parse("[[:alpha:]]\n", GIT, 100).usable());
    }

    @Test
    void boundsContentLinesPatternLengthCompiledRulesAndMatchingWork() {
        assertEquals(IgnorePatternMatcher.Problem.LIMIT,
                IgnorePatternMatcher.parse("a".repeat(IgnorePatternMatcher.MAX_CHARS + 1), GIT, 100).problem());
        assertEquals(IgnorePatternMatcher.Problem.LIMIT,
                IgnorePatternMatcher.parse("\n".repeat(IgnorePatternMatcher.MAX_LINES + 1), GIT, 100).problem());
        assertEquals(IgnorePatternMatcher.Problem.LIMIT,
                IgnorePatternMatcher.parse("a".repeat(IgnorePatternMatcher.MAX_PATTERN_LENGTH + 1), GIT, 100).problem());
        var policy = IgnorePatternMatcher.parse("one\ntwo\n", GIT, 1);
        assertEquals(IgnorePatternMatcher.Problem.LIMIT, policy.problem());
        assertEquals(2, policy.problemLine());
        assertThrows(IgnorePatternMatcher.MatchLimit.class, () -> IgnorePatternMatcher.lastDockerMatch(
                parse("**/many/*?*?test\n", DOCKER), "x/many/synthetic.txt", new IgnorePatternMatcher.Budget(40)));
    }

    private IgnorePatternMatcher.Policy parse(String text, IgnorePatternMatcher.Dialect dialect) {
        var policy = IgnorePatternMatcher.parse(text, dialect, IgnorePatternMatcher.MAX_PATTERNS);
        assertTrue(policy.usable());
        return policy;
    }

    private IgnorePatternMatcher.Rule match(IgnorePatternMatcher.Policy policy, String path) {
        return policy.dialect() == GIT ? git(policy, path, false) : docker(policy, path);
    }

    private IgnorePatternMatcher.Rule git(IgnorePatternMatcher.Policy policy, String path, boolean directory) {
        return IgnorePatternMatcher.lastGitMatch(policy, path, directory, new IgnorePatternMatcher.Budget(10_000));
    }

    private IgnorePatternMatcher.Rule docker(IgnorePatternMatcher.Policy policy, String path) {
        return IgnorePatternMatcher.lastDockerMatch(policy, path, new IgnorePatternMatcher.Budget(10_000));
    }
}
