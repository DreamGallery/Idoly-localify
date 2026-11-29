package io.github.dreamgallery.idoly.localify;

import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class ServerProfilesTest {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    interface Operation { void run() throws Exception; }
    static void rejects(Operation action) throws Exception {
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError("unexpected success");
    }
    static JSONObject sdk(String address, int port) throws Exception {
        return new JSONObject().put("schema_version", 2).put("enabled", true).put("provider", "sumire")
            .put("endpoint", address).put("auth_port", port).put("ca_pem", "");
    }
    static class Preferences implements ServerDataSlots.Preferences {
        final Map<String,String> saved = new HashMap<>();
        String live = "original";
        boolean interrupt;
        public void park(String scope) { saved.put(scope, live); }
        public void restore(String scope) throws IOException {
            if (interrupt) { interrupt = false; throw new IOException("simulated interruption"); }
            live = saved.get(scope);
        }
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        File file = root.resolve("connections.json").toFile();
        JSONObject old = sdk("https://localhost:18443", 18080);
        AccountCredentials.write(file, old.toString());
        ServerProfiles profiles = ServerProfiles.load(file);
        ServerProfiles.Entry a = profiles.active();
        check(a.scope.equals(profiles.initialScope()));
        check(profiles.sdkHash(a).startsWith("a014410ae5d61d28")); // Published loopback origin, historical Firebase namespace.
        final String keyA = a.id;
        check(profiles.put(a.id, "renamed", sdk("HTTPS://LOCALHOST:18443/", 18080)).scope.equals(a.scope));
        rejects(() -> profiles.put(null, "duplicate", old));
        rejects(() -> profiles.put(null, "unsafe", sdk("https://user:password@localhost", 1234)));
        rejects(() -> profiles.put(null, "unsupported", sdk("http://remote.example", 8080)));
        rejects(() -> profiles.put(null, "broken", sdk("https://localhost", 70000)));
        ServerProfiles.Entry b = profiles.put(null, "second", sdk("https://localhost:18443", 18180));
        check(!b.scope.equals(a.scope) && !profiles.sdkHash(b).equals(profiles.sdkHash(a)));
        profiles.select(b.id);
        profiles.setEnabled(false);
        profiles.save();
        ServerProfiles disk = ServerProfiles.load(file);
        check(disk.active() == null && disk.selected.equals(b.id));
        disk.setEnabled(true);
        check(disk.active().scope.equals(b.scope));
        disk.remove(b.id);
        check(disk.active() == null && disk.selected.equals(keyA));
        disk.remove(keyA);
        ServerProfiles.Entry added = disk.put(null, "reimported", old);
        check(disk.sdkHash(added).equals(profiles.sdkHash(a)));
        disk.save();
        check(ServerProfiles.load(file).entries.size() == 1);

        JSONObject token = ServerProfiles.official().put("enabled", true).put("endpoint", "https://private.example")
            .put("login_token","test-credential-12345");
        File first = root.resolve("v1.json").toFile();
        AccountCredentials.write(first, token.toString());
        ServerProfiles generic = ServerProfiles.load(first);
        check(generic.active().scope.equals(generic.initialScope()));
        String firstScope = generic.active().scope;
        token.put("login_token", "test-new-credential-67890");
        check(!generic.put(generic.selected, "edited", token).scope.equals(firstScope));
        File fresh = root.resolve("fresh.json").toFile();
        check(ServerProfiles.load(fresh).active() == null);

        Path ext = Files.createDirectory(root.resolve("external")), app = Files.createDirectory(root.resolve("app"));
        Path rootOcto = Files.createDirectories(app.resolve("files/octo"));
        Path octo = Files.createDirectories(rootOcto.resolve("v1/212/1/41524348")).resolve("0123456789abcdef0123456789abcdef");
        Path meta = octo.getParent().resolve(".meta");
        Path userPhoto = Files.createDirectories(rootOcto.resolve("user/Photo")).resolve("private-photo");
        Files.writeString(userPhoto, "official photo");
        Files.writeString(meta, "original timestamp");
        Files.writeString(octo, "shared");
        Object octoKey = Files.readAttributes(octo, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
        Path state = ext.resolve("123456789ABCDEF0123456789ABCDEF0");
        Files.createDirectory(state);
        Files.writeString(state.resolve("user"), "official");
        Path httpCache = Files.createDirectories(app.resolve("cache/WebView"));
        Files.writeString(httpCache.resolve("response"), "official response");
        Path web = app.resolve("app_webview");
        Files.createDirectory(web);
        Files.writeString(web.resolve("cookie"), "official");
        Preferences prefs = new Preferences();
        ServerDataSlots slots = new ServerDataSlots(root.resolve("private").toFile(), ext.toFile(), app.toFile(), prefs);
        slots.activate("official", "official");
        slots.activate("official", a.scope);
        check(!Files.exists(userPhoto));
        check(!Files.isSymbolicLink(octo) && Files.readString(octo).equals("shared"));
        Path pooled = root.resolve("private/asset-content/01").resolve(octo.getFileName());
        check(octoKey.equals(Files.readAttributes(pooled, java.nio.file.attribute.BasicFileAttributes.class).fileKey()));
        Files.writeString(meta, "private timestamp");
        check(!Files.exists(state) && !Files.exists(web) && !Files.exists(httpCache) && prefs.live == null);
        Files.createDirectory(state);
        Files.writeString(state.resolve("user"), "A");
        Files.createDirectory(web);
        Files.writeString(web.resolve("cookie"), "A");
        prefs.live = "A";
        slots.activate("official", b.scope);
        check(!Files.exists(state) && !Files.exists(web) && !Files.exists(httpCache) && prefs.live == null);
        Files.createDirectory(state);
        Files.writeString(state.resolve("user"), "B");
        prefs.live = "B";
        Files.delete(octo); // The game evicts its own file at the new account's cache limit.
        prefs.interrupt = true;
        rejects(() -> slots.activate("official", a.scope));
        // A restart completes the interrupted restore before honoring the new selection.
        slots.activate("official", "official");
        check(Files.readString(state.resolve("user")).equals("official"));
        check(Files.readString(userPhoto).equals("official photo"));
        check(Files.readString(meta).equals("original timestamp") && Files.readString(octo).equals("shared"));
        check(Files.readString(web.resolve("cookie")).equals("official") && prefs.live.equals("original"));
        check(Files.readString(httpCache.resolve("response")).equals("official response"));
        slots.activate("official", b.scope);
        check(Files.readString(state.resolve("user")).equals("B") && prefs.live.equals("B"));
        check(!Files.exists(web));
        slots.activate("official", a.scope);
        slots.activate("official", a.scope);
        check(Files.readString(state.resolve("user")).equals("A") && prefs.live.equals("A"));
        check(Files.readString(web.resolve("cookie")).equals("A"));
        check(!Files.isSymbolicLink(octo) && Files.isSymbolicLink(root.resolve("private/official/octo").resolve(rootOcto.relativize(octo))));
        check(octoKey.equals(Files.readAttributes(pooled, java.nio.file.attribute.BasicFileAttributes.class).fileKey()));
        check(Files.readString(octo).equals("shared"));
        // Recover a process death between moving a new payload into the pool and
        // publishing the corresponding reference in the outgoing server's directory.
        Path transaction = Files.createDirectory(root.resolve("resource-transaction"));
        Path outgoing = Files.createDirectories(transaction.resolve("from/octo/v1/212/1/A0"));
        Path incoming = Files.createDirectory(transaction.resolve("to"));
        String hash = "abcdabcdabcdabcdabcdabcdabcdabcd";
        Path protectedFile = Files.createDirectories(transaction.resolve("asset-content/ab")).resolve(hash);
        Files.writeString(protectedFile, "content");
        Files.createSymbolicLink(outgoing.resolve(".publishing-" + hash), protectedFile);
        Path orphan = protectedFile.resolveSibling("ab000000000000000000000000000000");
        Files.writeString(orphan, "formerly cached");
        String interruptedCopy = ".copy-" + hash + ".tmp";
        Files.writeString(Files.createDirectories(incoming.resolve("octo/v1/212/1/A0")).resolve(interruptedCopy), "partial");
        Path otherApp = Files.createDirectories(root.resolve("restarted-app/files")).getParent();
        ServerResourceCache.restore(otherApp.toFile(), transaction.resolve("from").toFile(), incoming.toFile());
        Path delivered = otherApp.resolve("files/octo/v1/212/1/A0").resolve(hash);
        check(!Files.isSymbolicLink(delivered) && Files.readString(delivered).equals("content"));
        check(!Files.exists(delivered.resolveSibling(interruptedCopy)));
        check(Files.isSymbolicLink(outgoing.resolve(hash)) && !Files.exists(orphan));
        rejects(() -> slots.activate("official", "../invalid"));
    }
}
