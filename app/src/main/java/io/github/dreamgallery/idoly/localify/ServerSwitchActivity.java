package io.github.dreamgallery.idoly.localify;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** A lightweight launch screen keeps disk preparation off the game's Android main thread. */
public final class ServerSwitchActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private ProgressBar progress;
    private Button retry;

    static void install(Context context) {
        Intent launcher = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launcher == null || launcher.getComponent() == null) throw new IllegalStateException("找不到游戏启动页面");
        String game = launcher.getComponent().getClassName();
        XposedHelpers.findAndHookMethod(Instrumentation.class, "newActivity", ClassLoader.class, String.class, Intent.class,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (ServerSession.pending() && game.equals(param.args[1])) param.setResult(new ServerSwitchActivity());
                }
            });
    }
    @Override protected void onCreate(Bundle saved) {
        setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(saved);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        int pad = SettingsUiStyle.dp(this, 24);
        page.setPadding(pad, pad, pad, pad);
        page.setBackgroundColor(SettingsUiStyle.BACKGROUND);
        page.addView(SettingsUiStyle.text(this, "正在切换服务器", 23, SettingsUiStyle.INK, true));
        progress = new ProgressBar(this);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(pad * 2, pad * 2);
        size.topMargin = pad;
        page.addView(progress, size);
        status = SettingsUiStyle.text(this, "", 15, SettingsUiStyle.MUTED, false);
        status.setPadding(0, pad, 0, pad);
        status.setGravity(Gravity.CENTER);
        page.addView(status);
        retry = SettingsUiStyle.button(this, "重试", true, () -> {
            ServerSession.prepareAssets();
            refresh();
        });
        page.addView(retry);
        setContentView(page);
        ServerSession.prepareAssets();
    }
    @Override protected void onStart() {
        super.onStart();
        refresh();
    }
    @Override protected void onStop() {
        main.removeCallbacksAndMessages(null);
        super.onStop();
    }
    private void refresh() {
        main.removeCallbacksAndMessages(null);
        if (!ServerSession.pending()) {
            Intent game = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (game != null) startActivity(game.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        String error = ServerSession.error();
        boolean failed = !error.isEmpty();
        progress.setVisibility(failed ? View.GONE : View.VISIBLE);
        retry.setVisibility(failed ? View.VISIBLE : View.GONE);
        status.setText(failed ? error : "正在准备本机资源，完成后会自动进入游戏。");
        if (!failed) main.postDelayed(this::refresh, 300);
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
