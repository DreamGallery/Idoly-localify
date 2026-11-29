package io.github.dreamgallery.idoly.localify;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Game cache eviction may unlink its own entries. Each server owns the entries and metadata it sees. */
final class ServerResourceCache {
    private static final Pattern[] DIRECTORIES = {Pattern.compile("[0-9]+"), Pattern.compile("[0-9A-Fa-f]"),
        Pattern.compile("[0-9A-Fa-f]{2,250}")};
    private static final Pattern PAYLOAD = Pattern.compile("[0-9a-f]{32}");
    private static final String PENDING = ".publishing-";
    private ServerResourceCache() {}

    static void park(File appData, File from) throws IOException {
        ServerDataSlots.move(new File(appData, "files/octo"), new File(from, "octo"));
    }
    static void restore(File appData, File from, File to) throws IOException {
        File live = new File(appData, "files/octo"), archived = new File(to, "octo");
        if (live.exists() && !archived.exists()) return; // Already restored before process death.
        File source = new File(from, "octo/v1");
        if (source.isDirectory() && !Files.isSymbolicLink(source.toPath())) {
            ServerDataSlots.directory(archived);
            File destination = ServerDataSlots.directory(new File(archived, "v1"));
            File pool = ServerDataSlots.directory(new File(from.getParentFile(), "asset-content"));
            boolean links = supportsLinks(pool);
            seed(source, destination, pool, links, 0);
            if (links) {
                materialize(destination, pool, 0);
                prune(from.getParentFile(), pool);
            }
        }
        ServerDataSlots.move(archived, live);
    }
    private static boolean supportsLinks(File pool) throws IOException {
        File sample = File.createTempFile(".check-", ".tmp", pool);
        Path link = new File(pool, sample.getName() + ".link").toPath();
        try {
            Files.createSymbolicLink(link, sample.toPath());
            return Files.isSameFile(link, sample.toPath());
        } catch (IOException | UnsupportedOperationException unavailable) {
            return false;
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(sample.toPath());
        }
    }
    private static void seed(File source, File target, File pool, boolean links, int depth) throws IOException {
        File[] entries = children(source);
        if (depth < DIRECTORIES.length) {
            for (File entry : entries) {
                if (!DIRECTORIES[depth].matcher(entry.getName()).matches() || !entry.isDirectory() ||
                    Files.isSymbolicLink(entry.toPath())) continue;
                seed(entry, ServerDataSlots.directory(new File(target, entry.getName())), pool, links, depth + 1);
            }
            return;
        }
        // A staged link records the original logical name while moving the bytes to the pool.
        // Finish either side of that rename before enumerating the real payloads again.
        boolean recovered = false;
        for (File entry : entries) {
            String name = entry.getName();
            if (!name.startsWith(PENDING)) continue;
            String hash = name.substring(PENDING.length());
            if (!PAYLOAD.matcher(hash).matches()) continue;
            File original = new File(source, hash), blob = blob(pool, hash);
            if (!pointsAt(entry, blob)) throw new IOException("资源切换记录无效");
            if (!original.exists() && blob.isFile()) replace(entry, original);
            else Files.delete(entry.toPath());
            recovered = true;
        }
        if (recovered) entries = children(source);
        for (File file : entries) {
            String hash = file.getName();
            if (!PAYLOAD.matcher(hash).matches() || !file.isFile()) continue;
            File dest = new File(target, hash), blob = blob(pool, hash);
            if (Files.isSymbolicLink(file.toPath()) && !pointsAt(file, blob))
                throw new IOException("共享资源路径无效");
            if (links) {
                // Carry the ordinary working file forward by rename whenever the protected
                // original already exists. Only a cold miss needs a local byte copy.
                boolean reuse = !Files.isSymbolicLink(file.toPath()) && blob.isFile() &&
                    blob.length() == file.length() && (!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS) || pointsAt(dest, blob));
                if (reuse) {
                    File staged = new File(source, PENDING + hash);
                    Files.createSymbolicLink(staged.toPath(), blob.toPath());
                    replace(file, dest);
                    replace(staged, file);
                } else {
                    publish(file, blob);
                    if (!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS))
                        Files.createSymbolicLink(dest.toPath(), blob.toPath());
                }
            } else if (!dest.exists()) copy(file, dest);
        }
        // This access timestamp is mutable, so each cache gets its own copy.
        File meta = new File(source, ".meta"), dest = new File(target, ".meta");
        if (meta.isFile() && !Files.isSymbolicLink(meta.toPath()) && meta.length() <= 4096 && !dest.exists())
            copy(meta, dest);
    }
    // The game's cache scanner can skip symbolic links. Present real files to the game
    // and keep lightweight references only in parked slots. This also protects the
    // pool from in-place writes by the active game.
    private static void materialize(File dir, File pool, int depth) throws IOException {
        for (File item : children(dir)) {
            if (depth < DIRECTORIES.length) {
                if (DIRECTORIES[depth].matcher(item.getName()).matches() && item.isDirectory() &&
                    !Files.isSymbolicLink(item.toPath())) materialize(item, pool, depth + 1);
            } else if (PAYLOAD.matcher(item.getName()).matches() && Files.isSymbolicLink(item.toPath())) {
                File source = blob(pool, item.getName());
                if (!pointsAt(item, source)) throw new IOException("共享资源路径无效");
                copy(source, item);
            }
        }
    }
    private static void publish(File source, File blob) throws IOException {
        if (pointsAt(source, blob)) return;
        if (Files.isSymbolicLink(blob.toPath())) throw new IOException("共享资源目录无效");
        File stage = new File(source.getParentFile(), PENDING + source.getName());
        Files.createSymbolicLink(stage.toPath(), blob.toPath());
        if (!blob.exists()) ServerDataSlots.move(source, blob);
        else if (!blob.isFile() || source.length() != blob.length()) throw new IOException("同名资源的大小不一致");
        replace(stage, source);
    }
    private static File blob(File pool, String hash) throws IOException {
        return new File(ServerDataSlots.directory(new File(pool, hash.substring(0, 2))), hash);
    }
    private static boolean pointsAt(File link, File expected) throws IOException {
        return Files.isSymbolicLink(link.toPath()) && Files.readSymbolicLink(link.toPath()).equals(expected.toPath());
    }
    private static void copy(File source, File dest) throws IOException {
        // Reuse this destination's staging path if Android killed the last copy mid-file.
        File temp = new File(dest.getParentFile(), ".copy-" + dest.getName() + ".tmp");
        try {
            Files.copy(source.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            replace(temp, dest);
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
    private static void replace(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static File[] children(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("无法读取下载资源目录");
        return files;
    }
    private static void prune(File accounts, File pool) throws IOException {
        Set<String> used = new HashSet<>();
        // All Octo views are parked at this point, including the destination.
        for (File account : children(accounts)) {
            if (account.equals(pool) || !account.isDirectory() || Files.isSymbolicLink(account.toPath())) continue;
            File view = new File(account, "octo/v1");
            if (view.isDirectory() && !Files.isSymbolicLink(view.toPath())) mark(view, 0, used);
        }
        for (File prefix : children(pool)) {
            if (!prefix.isDirectory() || Files.isSymbolicLink(prefix.toPath())) continue;
            for (File file : children(prefix))
                if (PAYLOAD.matcher(file.getName()).matches() && !used.contains(file.getName()))
                    Files.delete(file.toPath());
        }
    }
    private static void mark(File dir, int depth, Set<String> used) throws IOException {
        for (File item : children(dir)) {
            if (depth == DIRECTORIES.length) {
                if (PAYLOAD.matcher(item.getName()).matches()) used.add(item.getName());
            } else if (DIRECTORIES[depth].matcher(item.getName()).matches() && item.isDirectory() &&
                !Files.isSymbolicLink(item.toPath())) mark(item, depth + 1, used);
        }
    }
}
