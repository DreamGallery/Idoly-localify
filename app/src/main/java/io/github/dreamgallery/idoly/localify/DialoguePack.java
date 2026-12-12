package io.github.dreamgallery.idoly.localify;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Dialogue lookups are scoped to the selected script or MasterDB table. */
final class DialoguePack {
    static final String NAME = "dialogue-subtitles.zip";
    static final String MANIFEST_KEY = "dialogue_subtitles";
    static final int LIMIT = 32 * 1024 * 1024;
    private static final Pattern MEMBER = Pattern.compile("(?:adv_[A-Za-z0-9_-]+|Message|Reply|HomeTalk|movie/(?:mov_adv_|mov_campaign_|adv_campaign_)[A-Za-z0-9_-]+)\\.json");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static File archive;
    private static Pairs messages, replies, home, story;
    private static String storyName = "";

    private static String read(ZipFile zip, ZipEntry entry) throws IOException {
        long size = entry.getSize();
        if (size <= 0 || size > 8 * 1024 * 1024) throw new IOException("Invalid dialogue member size");
        byte[] data = new byte[(int) size];
        try (DataInputStream stream = new DataInputStream(zip.getInputStream(entry))) {
            stream.readFully(data);
            if (stream.read() != -1) throw new IOException("Oversized dialogue member");
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
    }

    static void validate(File file) throws IOException, JSONException {
        if (!file.isFile() || file.length() > LIMIT) throw new IOException("Invalid dialogue archive");
        try (ZipFile zip = new ZipFile(file)) {
            if (zip.size() == 0 || zip.size() > 8192) throw new IOException("Invalid dialogue file count");
            Set<String> names = new HashSet<>();
            long total = 0;
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                total += entry.getSize();
                if (!names.add(name) || !MEMBER.matcher(name).matches() || total > 96L * 1024 * 1024)
                    throw new IOException("Invalid dialogue member");
                String data = read(zip, entry);
                if (name.startsWith("movie/")) {
                    timeline(data);
                } else {
                    JSONObject pairs = new JSONObject(data);
                    for (Iterator<String> keys = pairs.keys(); keys.hasNext();) {
                        String key = keys.next();
                        if (key.isEmpty() || !(pairs.get(key) instanceof String) || pairs.getString(key).isEmpty())
                            throw new JSONException("Invalid dialogue pair");
                    }
                }
            }
        }
    }

    static final class Movie {
        final PhoneSubtitlePack.Cue[] cues;
        final float aspect, baseline;
        Movie(PhoneSubtitlePack.Cue[] cues, String layout) throws JSONException {
            this.cues = cues;
            switch (layout) {
                case "wide": aspect = 16f / 9; baseline = 0.805f; break;
                case "tall-in": aspect = 9f / 16; baseline = 0.828f; break;
                default: throw new JSONException("Invalid movie layout");
            }
        }
    }

    private static Movie timeline(String data) throws JSONException {
        JSONObject track = new JSONObject(data);
        JSONArray rows = track.getJSONArray("cues");
        if (rows.length() == 0 || rows.length() > 4096) throw new JSONException("Invalid movie cue count");
        PhoneSubtitlePack.Cue[] cues = new PhoneSubtitlePack.Cue[rows.length()];
        long end = 0;
        for (int i = 0; i < cues.length; i++) {
            cues[i] = new PhoneSubtitlePack.Cue(rows.getJSONObject(i), end);
            end = cues[i].end;
        }
        return new Movie(cues, track.getString("layout"));
    }

    static synchronized void configure(File directory) {
        archive = new File(directory, NAME);
        storyName = "";
        invalidate();
    }

    static synchronized void invalidate() {
        messages = replies = home = story = null;
    }

    private static String member(String id) throws IOException {
        String name = id + ".json";
        if (archive == null || !archive.isFile() || archive.length() > LIMIT || !MEMBER.matcher(name).matches())
            return null;
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry(name);
            return entry == null ? null : read(zip, entry);
        }
    }

    static synchronized Movie movie(String asset) {
        if (asset == null) return null;
        try {
            String data = member("movie/" + asset);
            return data == null ? null : timeline(data);
        } catch (IOException | JSONException ex) {
            Log.w("IdolyCaptions", "Cannot read movie subtitles", ex);
            return null;
        }
    }

    // Player names are substituted by the game before the label is populated.
    // Index only placeholders with surrounding text, never the name by itself.
    private static final class Pairs {
        final JSONObject exact;
        final ArrayList<String> templates = new ArrayList<>();
        static final String USER = "{user}";

        Pairs(JSONObject pairs) {
            exact = pairs;
            for (Iterator<String> it = pairs.keys(); it.hasNext();) {
                String key = it.next();
                if (key.contains(USER) && key.length() > USER.length() && pairs.optString(key).contains(USER))
                    templates.add(key);
            }
            templates.sort((a, b) -> Integer.compare(literalLength(b), literalLength(a)));
        }

        private static int literalLength(String template) {
            return template.replace(USER, "").length();
        }

        // The lookup ignores whitespace, but spaces inside a nickname are visible.
        private static String displayName(String line, int start, int length) {
            int begin = -1;
            for (int i = 0, offset = 0; i < line.length(); ++i) {
                char c = line.charAt(i);
                if (Character.isWhitespace(c) || Character.isSpaceChar(c)) continue;
                if (offset == start) begin = i;
                if (++offset == start + length && begin >= 0) return line.substring(begin, i + 1);
            }
            return "";
        }

        String original(String text, String line) {
            String direct = exact.optString(text, "");
            if (!direct.isEmpty()) return direct.equals(text) ? "" : direct;
            String match = "";
            int matched = -1;
            for (String template : templates) {
                if (matched >= 0 && literalLength(template) < matched) break;
                int start = template.indexOf(USER);
                if (!text.regionMatches(0, template, 0, start)) continue;
                int count = 1;
                for (int i = start; (i = template.indexOf(USER, i + USER.length())) != -1;) count++;
                int chars = text.length() - template.length() + count * USER.length();
                if (chars <= 0 || chars > 32 * count || chars % count != 0) continue;
                String name = text.substring(start, start + chars / count);
                if (!text.equals(template.replace(USER, name))) continue;
                if (!text.equals(line)) name = displayName(line, start, name.length());
                if (name.isEmpty()) continue;
                String pattern = exact.optString(template);
                if (pattern.equals(template)) return "";
                String candidate = pattern.replace(USER, name);
                matched = literalLength(template);
                if (!match.isEmpty() && !match.equals(candidate)) return "";
                match = candidate;
            }
            return match;
        }
    }

    private static Pairs pairs(String id) {
        try {
            String data = member(id);
            if (data != null) return new Pairs(new JSONObject(data));
        } catch (IOException | JSONException ex) {
            Log.w("IdolyCaptions", "Cannot read dialogue subtitles", ex);
        }
        return new Pairs(new JSONObject());
    }

    static synchronized void selectStory(String filename) {
        storyName = filename != null && filename.endsWith(".txt") ? filename.substring(0, filename.length() - 4) : "";
        story = null;
    }

    private static Pairs index(String role) {
        if (role.equals("reply")) {
            if (replies == null) replies = pairs("Reply");
            return replies;
        }
        if (role.equals("message") || role.equals("measure")) {
            if (messages == null) messages = pairs("Message");
            return messages;
        }
        if (role.startsWith("home")) {
            if (home == null) home = pairs("HomeTalk");
            return home;
        }
        if (story == null) story = pairs(storyName);
        return story;
    }

    static synchronized String annotate(String role, String text) {
        if (text == null || text.isEmpty() || text.length() > 2048 || text.contains("<")) return null;
        String line = text.replace("\\n", "").replace("\\r", "").replace("\n", "").replace("\r", "");
        String key = SPACES.matcher(line).replaceAll("");
        if (key.isEmpty()) return null;
        Pairs lookup = index(role);
        String original = lookup.original(key, line);
        if (role.equals("measure")) {
            String reply = index("reply").original(key, line);
            if (reply.length() > original.length()) original = reply;
        } else if (original.isEmpty() && (role.equals("ordinary") || role.equals("wide"))) {
            // The grey monologue renderer removes surrounding parentheses.
            original = lookup.original("（" + key + "）", "（" + line + "）");
            if (original.startsWith("（") && original.endsWith("）"))
                original = original.substring(1, original.length() - 1);
        }
        if (original.isEmpty() || original.length() > 2048 || original.contains("<") || original.indexOf('\0') >= 0) return null;
        return DialogueLines.format(role, original, text);
    }
}
