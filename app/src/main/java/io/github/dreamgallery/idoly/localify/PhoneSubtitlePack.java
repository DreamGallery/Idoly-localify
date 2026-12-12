package io.github.dreamgallery.idoly.localify;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** A text-release attachment. Read ZIP members directly without extracting paths. */
final class PhoneSubtitlePack {
    static final String NAME = "phone-subtitles.zip";
    static final String MANIFEST_KEY = "phone_subtitles";
    static final int LIMIT = 16 * 1024 * 1024;
    private static final int MAX_FILES = 8192, MAX_TRACK = 256 * 1024;
    private static final Pattern PATH = Pattern.compile("(orig|zh-Hans)/((?!char-)[a-z0-9][a-z0-9_-]*)/(tel-[A-Za-z0-9_-]+)\\.json");

    static final class Cue {
        final long start, end;
        final String text;

        Cue(JSONObject row, long previousEnd) throws JSONException {
            if (row.length() != 3 || !(row.get("text") instanceof String))
                throw new JSONException("Invalid telephone subtitle fields");
            start = timestamp(row.get("startMs"));
            end = timestamp(row.get("endMs"));
            text = row.getString("text");
            if (start < previousEnd || end <= start || text.trim().isEmpty() || text.indexOf(0) >= 0)
                throw new JSONException("Invalid telephone subtitle");
        }

        private static long timestamp(Object value) throws JSONException {
            if (!(value instanceof Integer) && !(value instanceof Long))
                throw new JSONException("Invalid telephone timestamp");
            long time = ((Number) value).longValue();
            if (time < 0 || time > Integer.MAX_VALUE) throw new JSONException("Telephone timestamp out of range");
            return time;
        }
    }

    // Find the visible or next cue, including after seeking backwards.
    static int nextCue(Cue[] cues, long ms) {
        int left = 0, right = cues.length;
        while (left < right) {
            int mid = (left + right) >>> 1;
            if (cues[mid].end <= ms) left = mid + 1;
            else right = mid;
        }
        return left;
    }

    static final class Track {
        final Cue[] cues;
        final Locale locale;

        Track(Cue[] cues, boolean translated) {
            this.cues = cues;
            this.locale = translated ? Locale.SIMPLIFIED_CHINESE : Locale.JAPANESE;
        }
    }

    private static ZipFile open(File file) throws IOException {
        if (!file.isFile() || file.length() > LIMIT) throw new IOException("Invalid phone subtitle archive");
        ZipFile zip = new ZipFile(file);
        if (zip.size() == 0 || zip.size() > MAX_FILES) {
            zip.close();
            throw new IOException("Invalid phone subtitle file count");
        }
        return zip;
    }

    private static Cue[] read(ZipFile zip, ZipEntry entry) throws IOException, JSONException {
        long size = entry.getSize();
        if (size <= 0 || size > MAX_TRACK) throw new IOException("Invalid phone subtitle size");
        byte[] data = new byte[(int) size];
        try (DataInputStream input = new DataInputStream(zip.getInputStream(entry))) {
            input.readFully(data);
            if (input.read() != -1) throw new IOException("Oversized phone subtitle");
        }
        JSONArray rows = new JSONArray(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
        if (rows.length() == 0 || rows.length() > 1024) throw new JSONException("Invalid phone subtitle count");
        Cue[] cues = new Cue[rows.length()];
        long end = 0;
        for (int i = 0; i < cues.length; i++) {
            cues[i] = new Cue(rows.getJSONObject(i), end);
            end = cues[i].end;
        }
        return cues;
    }

    static void validate(File file) throws IOException, JSONException {
        try (ZipFile zip = open(file)) {
            Map<String, String> originals = new HashMap<>();
            Set<String> translated = new HashSet<>();
            long total = 0;
            for (Enumeration<? extends ZipEntry> it = zip.entries(); it.hasMoreElements();) {
                ZipEntry entry = it.nextElement();
                Matcher match = PATH.matcher(entry.getName());
                if (!match.matches() || entry.getSize() <= 0 || entry.getSize() > MAX_TRACK)
                    throw new IOException("Invalid phone subtitle member");
                total += entry.getSize();
                if (total > 64L * 1024 * 1024) throw new IOException("Phone subtitle archive is too large");
                String path = match.group(2) + "/" + match.group(3) + ".json";
                if ("orig".equals(match.group(1))) {
                    if (originals.put(match.group(3), path) != null) throw new IOException("Duplicate original call");
                } else if (!translated.add(path)) {
                    throw new IOException("Duplicate translated call");
                }
            }
            for (String path : originals.values()) {
                Cue[] original = read(zip, zip.getEntry("orig/" + path));
                if (!translated.remove(path)) continue;
                Cue[] translation = read(zip, zip.getEntry("zh-Hans/" + path));
                if (original.length != translation.length) throw new IOException("Mismatched phone subtitle count");
                for (int i = 0; i < original.length; i++) {
                    if (original[i].start != translation[i].start || original[i].end != translation[i].end)
                        throw new IOException("Mismatched phone subtitle timeline");
                }
            }
            if (!translated.isEmpty()) throw new IOException("Missing original phone subtitles");
        }
    }

    static Track load(File file, String asset) throws IOException, JSONException {
        if (!file.isFile() || asset == null || !asset.matches("tel-[A-Za-z0-9_-]+")) return null;
        try (ZipFile zip = open(file)) {
            // The game identifies calls by AssetId. Resolve its character folder once at selection.
            String suffix = "/" + asset + ".json";
            for (Enumeration<? extends ZipEntry> it = zip.entries(); it.hasMoreElements();) {
                String name = it.nextElement().getName();
                if (!name.endsWith(suffix) || !PATH.matcher(name).matches()) continue;
                String path = name.substring(name.indexOf('/') + 1);
                ZipEntry translated = zip.getEntry("zh-Hans/" + path);
                return new Track(read(zip, translated != null ? translated : zip.getEntry("orig/" + path)), translated != null);
            }
            return null;
        }
    }
}
