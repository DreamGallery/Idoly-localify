package io.github.dreamgallery.idoly.localify;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Cold-start switching only. Each move stays on its own filesystem and each phase can be resumed. */
final class ServerDataSlots {
    interface Preferences {
        void park(String scope) throws IOException;
        void restore(String scope) throws IOException;
    }
    final File privateRoot, external, appData, journal;
    private final Preferences preferences;

    ServerDataSlots(File privateRoot, File external, File appData, Preferences preferences) {
        this.privateRoot = privateRoot;
        this.external = external;
        this.appData = appData;
        this.journal = new File(privateRoot, "active.json");
        this.preferences = preferences;
    }
    static ServerDataSlots forGame(Context context) {
        String pkg = context.getPackageName();
        String[] names = {pkg + ".v2.playerprefs", pkg + "_preferences", "WebViewChromiumPrefs",
            "UNITY_STORED_NOTIFICATION_IDS"};
        return new ServerDataSlots(new File(context.getNoBackupFilesDir(), "idoly-server-accounts"),
            context.getExternalFilesDir(null), new File(context.getApplicationInfo().dataDir), new Preferences() {
            private void copy(String scope, boolean toSlot) throws IOException {
                for (String name : names) {
                    SharedPreferences live = context.getSharedPreferences(name, Context.MODE_PRIVATE);
                    SharedPreferences saved = context.getSharedPreferences("idoly.server." + scope + "." + name, Context.MODE_PRIVATE);
                    replacePreferences(toSlot ? live : saved, toSlot ? saved : live);
                }
            }
            public void park(String scope) throws IOException { copy(scope, true); }
            public void restore(String scope) throws IOException { copy(scope, false); }
        });
    }
    /** Finish the small account moves before Android initializes providers. Asset I/O is deferred. */
    synchronized boolean prepare(String initial, String target) throws Exception {
        ServerProfiles.checkScope(initial);
        ServerProfiles.checkScope(target);
        directory(privateRoot);
        JSONObject state;
        if (journal.exists()) state = AccountCredentials.readJson(journal, 2048);
        else {
            state = new JSONObject().put("active", initial);
            write(state);
        }
        String from = ServerProfiles.checkScope(state.getString("active"));
        String to = target;
        String phase = state.optString("phase", "");
        if (phase.isEmpty()) {
            if (from.equals(target)) return false;
            requireExternal();
            phase = "park";
            state.put("target", to).put("phase", phase);
            write(state);
        } else to = ServerProfiles.checkScope(state.getString("target"));
        if (from.equals(to)) throw new IOException("账号切换记录无效");
        requireExternal();
        if ("park".equals(phase)) {
            preferences.park(from);
            moveFiles(from, true);
            ServerResourceCache.park(appData, new File(privateRoot, from));
            phase = "restore";
            write(state.put("phase", phase));
        }
        if ("restore".equals(phase)) {
            moveFiles(to, false);
            preferences.restore(to);
            write(state.put("phase", "assets"));
        } else if (!"assets".equals(phase)) throw new IOException("账号切换阶段无效");
        return true;
    }
    synchronized void activate(String initial, String target) throws Exception {
        while (prepare(initial, target)) {
            JSONObject state = AccountCredentials.readJson(journal, 2048);
            String from = ServerProfiles.checkScope(state.getString("active"));
            String to = ServerProfiles.checkScope(state.getString("target"));
            ServerResourceCache.restore(appData, new File(privateRoot, from), new File(privateRoot, to));
            write(new JSONObject().put("active", to));
        }
    }
    private void write(JSONObject state) throws IOException { AccountCredentials.write(journal, state.toString()); }
    private void requireExternal() throws IOException {
        if (external == null || !external.isDirectory()) throw new IOException("请等待游戏存储可用后重启");
    }
    private void moveFiles(String scope, boolean park) throws IOException {
        File externalSlot = new File(directory(new File(external, ".idoly-server-accounts")), scope);
        File privateSlot = new File(privateRoot, scope);
        directory(externalSlot);
        directory(privateSlot);
        File source = park ? external : externalSlot;
        File[] saved = source.listFiles((dir, name) -> name.matches("[0-9A-Fa-f]{32}"));
        if (saved == null) throw new IOException("无法读取游戏账号目录");
        for (File item : saved) {
            if (!item.isDirectory()) throw new IOException("账号目录格式无效");
            move(item, new File(park ? externalSlot : external, item.getName()));
        }
        // WebView cookies and local storage may contain account-bound sessions.
        File web = new File(appData, "app_webview"), slotWeb = new File(privateSlot, "app_webview");
        move(park ? web : slotWeb, park ? slotWeb : web);
        File cache = new File(appData, "cache");
        if (cache.isDirectory()) {
            // Keep HTTP responses within Android's evictable cache, separately for each server.
            File archived = new File(directory(new File(cache, "idoly-server-web")), scope);
            File current = new File(cache, "WebView");
            move(park ? current : archived, park ? archived : current);
        }
    }
    static File directory(File dir) throws IOException {
        if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory() && !dir.mkdirs())
            throw new IOException("无法准备账号目录");
        return dir;
    }
    static void move(File source, File target) throws IOException {
        if (Files.isSymbolicLink(source.toPath()) || Files.isSymbolicLink(target.toPath()))
            throw new IOException("账号目录不能是符号链接");
        if (!source.exists()) return; // Already moved when resuming an interrupted phase.
        if (target.exists() || !source.renameTo(target)) throw new IOException("账号目录无法移动，原数据已保留");
    }
    private static void replacePreferences(SharedPreferences source, SharedPreferences target) throws IOException {
        SharedPreferences.Editor edit = target.edit().clear();
        for (Map.Entry<String, ?> item : source.getAll().entrySet()) {
            String key = item.getKey();
            Object value = item.getValue();
            if (value instanceof String) edit.putString(key, (String)value);
            else if (value instanceof Boolean) edit.putBoolean(key, (Boolean)value);
            else if (value instanceof Integer) edit.putInt(key, (Integer)value);
            else if (value instanceof Long) edit.putLong(key, (Long)value);
            else if (value instanceof Float) edit.putFloat(key, (Float)value);
            else if (value instanceof Set<?>) {
                Set<String> strings = new HashSet<>();
                for (Object entry : (Set<?>)value) {
                    if (!(entry instanceof String)) throw new IOException("账号设置类型无效");
                    strings.add((String)entry);
                }
                edit.putStringSet(key, strings);
            } else throw new IOException("账号设置类型无效");
        }
        if (!edit.commit()) throw new IOException("无法保存账号设置");
    }
}
