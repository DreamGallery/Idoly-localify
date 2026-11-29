package io.github.dreamgallery.idoly.localify;

import android.content.Context;

/** Captures one launch decision before the SDK and Unity initialize. */
final class ServerSession {
    private static volatile String connection = "{}";
    private static volatile boolean privateSession = true;
    private static volatile String label = "连接尚未初始化";
    private static boolean prepared, running;
    private static volatile boolean pending;
    private static volatile String error = "";
    private static ServerDataSlots slots;
    private static String initial, target;
    private ServerSession() {}

    static synchronized void prepare(Context context, ClassLoader loader) throws Exception {
        if (prepared) return;
        ServerProfiles profiles = ServerProfiles.load(context);
        ServerProfiles.Entry entry = profiles.active();
        initial = profiles.initialScope();
        target = entry == null ? ServerProfiles.OFFICIAL : entry.scope;
        slots = ServerDataSlots.forGame(context);
        pending = slots.prepare(initial, target);
        if (entry == null) {
            AccountCredentials.earlyRestore(context);
            connection = ServerProfiles.official().toString();
            privateSession = false;
            label = "官方服务器";
        } else {
            if (!ServerFirebase.install(context, loader, entry.connection, profiles.sdkHash(entry)))
                throw new IllegalStateException("无法初始化独立账号");
            connection = entry.connection.toString();
            label = entry.name;
        }
        prepared = true;
    }
    static boolean pending() { return pending; }
    static String error() { return error; }
    static synchronized void prepareAssets() {
        if (running || !pending) return;
        error = "";
        running = true;
        new Thread(() -> {
            try {
                slots.activate(initial, target);
                pending = false;
            } catch (Exception failure) {
                android.util.Log.e("IdolyServer", "Cannot prepare resource cache (" + failure.getClass().getSimpleName() + ")");
                error = "请检查游戏存储是否可用，以及剩余空间是否充足。";
            } finally {
                synchronized (ServerSession.class) { running = false; }
            }
        }, "IdolyServerCache").start();
    }
    static String nativeProfile() { return connection; }
    static boolean isPrivate() { return privateSession; }
    static String label() { return label; }
}
