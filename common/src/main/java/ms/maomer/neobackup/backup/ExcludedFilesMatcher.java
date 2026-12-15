package ms.maomer.neobackup.backup;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Matches files and directories against the configured {@code excludedFiles} patterns.
 *
 * <p>Bare patterns (without {@code /}) are matched against a single file or folder name at any
 * depth. Patterns containing {@code /} are matched against the path relative to the backup root,
 * including component-boundary suffixes of that path and the backup root's own directory name.
 * All matching uses Java glob syntax and is case-sensitive.</p>
 */
final class ExcludedFilesMatcher {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");

    private record Rule(boolean pathPattern, boolean directoriesOnly, PathMatcher matcher) {
    }

    private final Path sourceDir;
    private final String rootName;
    private final List<Rule> rules;

    private ExcludedFilesMatcher(Path sourceDir, String rootName, List<Rule> rules) {
        this.sourceDir = sourceDir;
        this.rootName = rootName;
        this.rules = rules;
    }

    static ExcludedFilesMatcher create(Path sourceDir, List<String> patterns) {
        String rootName = sourceDir != null && sourceDir.getFileName() != null
            ? sourceDir.getFileName().toString().replace('\\', '/')
            : "";
        List<Rule> rules = new ArrayList<>();
        if (patterns != null) {
            for (String rawPattern : patterns) {
                addPattern(rawPattern, rules);
            }
        }
        return new ExcludedFilesMatcher(sourceDir, rootName, List.copyOf(rules));
    }

    private static void addPattern(String rawPattern, List<Rule> rules) {
        if (rawPattern == null || rawPattern.trim().isEmpty()) {
            return;
        }

        String normalized = rawPattern.replace('\\', '/');
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            return;
        }

        List<Rule> compiled = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            addRuleVariants(normalized, false, compiled, seen);
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            LOGGER.warn("[NeoBackup] Invalid excludedFiles pattern '" + rawPattern
                + "', ignoring: " + e.getMessage());
            return;
        }
        rules.addAll(compiled);
    }

    private static void addRuleVariants(String pattern, boolean directoriesOnly,
                                        List<Rule> rules, Set<String> seen) {
        String key = (directoriesOnly ? "D:" : "P:") + pattern;
        if (!seen.add(key)) {
            return;
        }

        boolean pathPattern = pattern.indexOf('/') >= 0;
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        rules.add(new Rule(pathPattern, directoriesOnly, matcher));

        // "**/name" should also match "name" directly under the backup root.
        if (pattern.startsWith("**/") && pattern.length() > 3) {
            addRuleVariants(pattern.substring(3), directoriesOnly, rules, seen);
        }

        // "dir/**" should skip the directory itself (and its whole subtree), not only its contents.
        if (pattern.endsWith("/**") && pattern.length() > 3) {
            addRuleVariants(pattern.substring(0, pattern.length() - 3), true, rules, seen);
        }
    }

    boolean matches(Path file, boolean directory) {
        if (rules.isEmpty() || file == null || sourceDir == null || file.equals(sourceDir)) {
            return false;
        }

        String relativePath;
        try {
            relativePath = sourceDir.relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (relativePath.isEmpty() || relativePath.startsWith("../")) {
            return false;
        }

        Path fileNamePath = file.getFileName();
        String fileName = fileNamePath != null ? fileNamePath.toString() : "";
        if (fileName.isEmpty()) {
            return false;
        }

        List<String> pathCandidates = null;
        for (Rule rule : rules) {
            if (rule.directoriesOnly && !directory) {
                continue;
            }
            if (!rule.pathPattern) {
                if (matchesValue(rule, fileName)) {
                    return true;
                }
            } else {
                if (pathCandidates == null) {
                    pathCandidates = buildPathCandidates(relativePath);
                }
                for (String candidate : pathCandidates) {
                    if (matchesValue(rule, candidate)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private List<String> buildPathCandidates(String relativePath) {
        List<String> candidates = new ArrayList<>();
        if (!rootName.isEmpty()) {
            candidates.add(rootName + "/" + relativePath);
        }
        candidates.add(relativePath);

        int slash = relativePath.indexOf('/');
        while (slash >= 0 && slash + 1 < relativePath.length()) {
            candidates.add(relativePath.substring(slash + 1));
            slash = relativePath.indexOf('/', slash + 1);
        }
        return candidates;
    }

    private static boolean matchesValue(Rule rule, String value) {
        try {
            return rule.matcher.matches(Path.of(value));
        } catch (InvalidPathException e) {
            return false;
        }
    }
}
