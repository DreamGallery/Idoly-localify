package io.github.dreamgallery.idoly.localify;

/** Formats plain subtitle pairs for the game's existing TMP label. */
final class DialogueLines {
    private DialogueLines() {}

    private static int count(String s) { return s.codePointCount(0, s.length()); }

    private static int longest(String[] rows) {
        int max = 0;
        for (String line : rows) max = Math.max(max, count(line));
        return max;
    }

    // Keep edited breaks whenever possible. For a mismatch, distribute the
    // other language in proportion to the edited lines, preferring a pause.
    private static String[] fit(String[] rows, int n, int limit, String[] weights) {
        if (rows.length == n && longest(rows) <= limit) return rows;
        String flat = String.join("", rows);
        int remaining = count(flat);
        limit = Math.max(limit, (remaining + n - 1) / n);
        int total = weights == null ? n : 0;
        if (weights != null) for (String s : weights) total += Math.max(1, count(s));
        String[] result = new String[n];
        int start = 0;
        for (int i = 0; i < n - 1; ++i) {
            int after = n - i - 1;
            int weight = weights == null ? 1 : Math.max(1, count(weights[i]));
            float ideal = remaining * (float) weight / total;
            total -= weight;
            int lo = Math.max(1, remaining - limit * after);
            int hi = Math.min(limit, remaining - after);
            int length = Math.min(remaining, lo);
            int best = Integer.MAX_VALUE;
            for (int k = lo; k <= hi; k++) {
                int cut = flat.offsetByCodePoints(start, k);
                int prev = flat.codePointBefore(cut), next = flat.codePointAt(cut);
                int cost = Math.round(Math.abs(k - ideal) * 10);
                if ("。！？、，；：…!?.,;:".indexOf(prev) >= 0) cost -= 25;
                if ("、。！？…，）」』】；：,.!?".indexOf(next) >= 0 || "（「『【(".indexOf(prev) >= 0) cost += 120;
                if (prev < 128 && next < 128 && Character.isLetterOrDigit(prev)
                        && Character.isLetterOrDigit(next)) cost += 50;
                if (cost < best) {
                    best = cost;
                    length = k;
                }
            }
            int end = flat.offsetByCodePoints(start, length);
            result[i] = flat.substring(start, end);
            start = end;
            remaining -= length;
        }
        result[n - 1] = flat.substring(start);
        return result;
    }

    private static int width(String s) {
        int units = 0;
        for (int i = 0; i < s.length();) {
            int c = s.codePointAt(i);
            units += c < 128 ? 6 : 10;
            i += Character.charCount(c);
        }
        return units;
    }

    static String format(String role, String original, String text) {
        if (role.equals("wide")) {
            // Both lines inherit the label's tracking (0.06 of the base em).
            // At 44% scale it already supplies slightly more than 0.12em.
            return "<size=44%><cspace=-0.015em>" + original.replace("\n", "")
                    + "</cspace></size><line-height=1.05em>\n</line-height><size=102%>" + text + "</size>";
        }
        if (role.equals("ordinary")) {
            // The native body and name have independent, user-editable styles.
            return "<size=44%><cspace=0.06em>" + original.replace("\n", "")
                    + "</cspace></size>\n<size=100%>" + text + "</size>";
        }
        if (role.equals("choice") || role.equals("homeChoice")) {
            return "<size=46%>" + original.replace("\n", "") + "</size>\n<size=78%>" + text + "</size>";
        }

        boolean love = role.equals("love"), home = role.equals("home");
        boolean homeBubble = role.equals("homeBubble");
        boolean bubble = !love && !home;
        String[] jp = original.split("\n+");
        String[] zh = text.replace("\\n", "\n").replace("\\r", "").replace("\r", "").split("\n+");
        int capacity = homeBubble ? 16 : bubble ? 17 : love ? 20 : 19;
        int jpCapacity = capacity * 5 / 3;
        int n = Math.max(zh.length, jp.length);
        if (zh.length == 1 || bubble) {
            n = Math.max(n, (count(text) + capacity - 1) / capacity);
            n = Math.max(n, (count(original) + jpCapacity - 1) / jpCapacity);
        }
        if (!bubble) n = Math.min(n, 3);
        int bodyLimit = bubble ? capacity : 24;
        zh = fit(zh, n, bodyLimit, jp.length == n ? jp : null);
        jp = fit(jp, n, jpCapacity, zh);

        // The Love box is 804 units wide. HomeTalk has a 190-unit height
        // limit and chat cells grow with the hidden CalcText measurement.
        int bodySize = homeBubble ? 28 : home && n == 3 ? 34 : 40;
        if (!bubble) bodySize = Math.min(bodySize, (love ? 796 : 780) / Math.max(1, longest(zh)));
        if (bodySize < 24) return null;
        int readingSize = Math.round(bodySize * 0.6f);
        // TMP adds the prefab's line spacing even after <line-height>.
        // SerifBox has -22 at size 28, unlike the full HomeTalk window.
        int gap = love ? 27 : homeBubble ? 35 : bodySize;
        int next = love ? 18 : homeBubble ? 29 : Math.round(bodySize * 0.74f);
        StringBuilder result = new StringBuilder(original.length() + text.length() + n * 90);
        for (int i = 0; i < n; ++i) {
            if (i != 0) result.append("<line-height=").append(next).append(">\n");
            int indent = (width(zh[i]) * bodySize - width(jp[i]) * readingSize) / 20;
            if (indent > 0) result.append("<pos=").append(indent).append(">");
            result.append("<size=").append(readingSize).append(">").append(jp[i])
                    .append("</size><line-height=").append(gap).append(">\n<size=")
                    .append(bodySize).append(">").append(zh[i]).append("</size>");
        }
        return result.append("</line-height>").toString();
    }
}
