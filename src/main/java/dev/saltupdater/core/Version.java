package dev.saltupdater.core;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tolerant semantic-version comparison for GitHub tags and plugin manifests.
 * Accepts v1.2.3, 1.2.3, 1.2.3.4, 1.2.3-beta.1 and release/1.2.3 style tags.
 */
public final class Version implements Comparable<Version> {
    private static final Pattern EMBEDDED = Pattern.compile(
            "(?i)(?:^|[^0-9A-Za-z])v?(\\d{1,4}(?:\\.\\d{1,4}){1,3}"
                    + "(?:-[0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*)?)(?![0-9A-Za-z.])");
    private final BigInteger[] core;
    private final List<String> pre;
    private final String source;

    private Version(BigInteger[] core, List<String> pre, String source) {
        this.core = core;
        this.pre = pre;
        this.source = source;
    }

    public boolean isPrerelease() {
        return !pre.isEmpty();
    }

    public String source() {
        return source;
    }

    public String display() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < core.length; i++) {
            if (i > 0) {
                out.append('.');
            }
            out.append(core[i]);
        }
        if (!pre.isEmpty()) {
            out.append('-').append(String.join(".", pre));
        }
        return out.toString();
    }

    public static Version parse(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 200) {
            return null;
        }
        value = stripPrefix(value);
        int plus = value.indexOf('+');
        if (plus >= 0) {
            value = value.substring(0, plus);
        }
        String corePart = value;
        List<String> pre = new ArrayList<>();
        int dash = value.indexOf('-');
        if (dash >= 0) {
            corePart = value.substring(0, dash);
            String prePart = value.substring(dash + 1);
            if (prePart.isEmpty()) {
                return null;
            }
            for (String identifier : prePart.split("\\.", -1)) {
                if (identifier.isEmpty() || !identifier.matches("[0-9A-Za-z-]+")) {
                    return null;
                }
                pre.add(identifier);
            }
        }
        String[] pieces = corePart.split("\\.", -1);
        if (pieces.length < 1 || pieces.length > 6) {
            return null;
        }
        List<BigInteger> numbers = new ArrayList<>();
        for (String piece : pieces) {
            if (piece.isEmpty() || !piece.matches("[0-9]+")) {
                return null;
            }
            numbers.add(new BigInteger(piece));
        }
        return new Version(numbers.toArray(BigInteger[]::new), List.copyOf(pre), raw.trim());
    }

    /** Tolerant parser for GitHub tags such as SPW-Track-Control_v0.1.0. */
    public static Version parseTag(String raw) {
        if (raw == null) {
            return null;
        }
        Version direct = parse(raw);
        if (direct != null) {
            return direct;
        }
        Matcher matcher = EMBEDDED.matcher(raw);
        while (matcher.find()) {
            Version embedded = parse(matcher.group(1));
            if (embedded != null) {
                return embedded;
            }
        }
        return null;
    }

    private static String stripPrefix(String value) {
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (String prefix : new String[]{"release-", "release/", "version-", "version/", "v"}) {
            if (lower.startsWith(prefix) && value.length() > prefix.length()
                    && Character.isDigit(value.charAt(prefix.length()))) {
                return value.substring(prefix.length());
            }
        }
        return value;
    }

    @Override
    public int compareTo(Version other) {
        int length = Math.max(core.length, other.core.length);
        for (int i = 0; i < length; i++) {
            BigInteger left = i < core.length ? core[i] : BigInteger.ZERO;
            BigInteger right = i < other.core.length ? other.core[i] : BigInteger.ZERO;
            int result = left.compareTo(right);
            if (result != 0) {
                return result;
            }
        }
        if (pre.isEmpty() && other.pre.isEmpty()) {
            return 0;
        }
        if (pre.isEmpty()) {
            return 1;
        }
        if (other.pre.isEmpty()) {
            return -1;
        }
        int shared = Math.min(pre.size(), other.pre.size());
        for (int i = 0; i < shared; i++) {
            String left = pre.get(i);
            String right = other.pre.get(i);
            boolean leftNumeric = left.matches("[0-9]+");
            boolean rightNumeric = right.matches("[0-9]+");
            int result;
            if (leftNumeric && rightNumeric) {
                result = new BigInteger(left).compareTo(new BigInteger(right));
            } else if (leftNumeric) {
                result = -1;
            } else if (rightNumeric) {
                result = 1;
            } else {
                result = left.compareTo(right);
            }
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(pre.size(), other.pre.size());
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Version other && compareTo(other) == 0;
    }

    @Override
    public int hashCode() {
        return display().hashCode();
    }

    @Override
    public String toString() {
        return display();
    }
}
