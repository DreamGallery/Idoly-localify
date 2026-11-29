package io.github.dreamgallery.idoly.localify;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.net.Uri;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

final class ServerSettingsUi {
    private final Activity activity;
    private final Dialog dialog;
    private ServerSettingsUi(Activity activity) {
        this.activity = activity;
        dialog = new SettingsDialog(activity);
    }
    static void show(Activity activity) {
        ServerSettingsUi ui = new ServerSettingsUi(activity);
        ui.list();
        SettingsUiStyle.configureWindow(ui.dialog);
        ui.dialog.show();
    }
    private Context ctx() { return dialog.getContext(); }
    private void list() {
        SettingsUiStyle.Page page = new SettingsUiStyle.Page(dialog, "实验性 · 自定义服务器",
            "连接设置在下次重启游戏时生效。", "返回设置", dialog::dismiss);
        dialog.setContentView(page.root);
        try {
            ServerProfiles profiles = ServerProfiles.load(activity);
            LinearLayout settings = SettingsUiStyle.card(page.body, "连接设置", null);
            Switch toggle = new Switch(ctx());
            toggle.setText("启用私服");
            SettingsUiStyle.styleSwitch(toggle);
            toggle.setChecked(profiles.enabled);
            settings.addView(toggle);
            TextView current = SettingsUiStyle.text(ctx(), "当前连接　" + ServerSession.label() +
                "\n下次启动　" + (profiles.active() == null ? "官方服务器" : profiles.active().name),
                14, SettingsUiStyle.MUTED, false);
            settings.addView(current);
            JSONObject network = new JSONObject(HookEntry.serverStatus());
            if (network.has("available") && !network.optBoolean("available"))
                message(settings, "游戏网络接口尚未就绪");
            toggle.setOnCheckedChangeListener((button, checked) -> {
                if (checked && profiles.entries.isEmpty()) {
                    list();
                    chooseType(true);
                    return;
                }
                change(latest -> latest.setEnabled(checked));
            });
            LinearLayout saved = SettingsUiStyle.card(page.body, "已保存的服务器", null);
            for (ServerProfiles.Entry entry : profiles.entries.values())
                SettingsUiStyle.cardRow(saved, entry.name, entry.id.equals(profiles.selected) ? "已选择" : null,
                    () -> actions(entry));
            addButton(saved, "添加服务器", true, () -> chooseType(false));
            addButton(saved, "从文件导入", false, this::importFile);
        } catch (Exception error) { message(page.body, "无法读取服务器配置，请检查应用存储"); }
    }
    private void actions(ServerProfiles.Entry entry) {
        new PluginDialog.Builder(dialog.getContext()).setTitle(entry.name).setMessage(entry.connection.optString("endpoint"))
            .setItems(new String[]{"切换到此服务器", "修改配置", "导出配置文件", "删除配置"}, (d, index) -> {
                if (index == 0) change(p -> { p.select(entry.id); p.setEnabled(true); });
                if (index == 1) editor(entry.id, entry.name, entry.connection, false);
                if (index == 2) exportFile(entry);
                if (index == 3) new PluginDialog.Builder(dialog.getContext()).setTitle("删除这个配置？")
                    .setMessage("保留这个服务器的本地账号数据。重新导入相同连接后仍可使用。")
                    .setPositiveButton("删除配置", (v, i) -> change(p -> p.remove(entry.id)))
                    .setNegativeButton("取消", null).show();
            }).setNegativeButton("取消", null).show();
    }
    private interface Change { void apply(ServerProfiles profiles) throws Exception; }
    private void change(Change action) {
        try {
            ServerProfiles latest = ServerProfiles.load(activity);
            action.apply(latest);
            latest.save();
            list();
        } catch (Exception error) { list(); alert(error); }
    }
    private void chooseType(boolean enableAfterSave) {
        new PluginDialog.Builder(dialog.getContext()).setTitle("添加服务器")
            .setItems(new String[]{"独立认证服务", "服务器登录凭据"}, (d, index) -> {
                try {
                    JSONObject draft = new JSONObject().put("schema_version", index == 0 ? 2 : 1);
                    if (index == 0) draft.put("provider", "firebase");
                    else {
                        byte[] bytes = new byte[32];
                        new SecureRandom().nextBytes(bytes);
                        draft.put("login_token", Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING));
                    }
                    editor(null, "", draft, enableAfterSave);
                } catch (Exception error) { alert(error); }
            }).setNegativeButton("取消", null).show();
    }
    private void editor(String id, String name, JSONObject source, boolean enableAfterSave) {
        SettingsUiStyle.Page page = new SettingsUiStyle.Page(dialog, id == null ? "添加服务器" : "修改配置",
            null, "返回列表", this::list);
        boolean sdk = ServerProfiles.usesSdk(source);
        LinearLayout fields = SettingsUiStyle.card(page.body, sdk ? "独立认证服务" : "服务器登录凭据", null);
        EditText label = field(fields, "名称", name, InputType.TYPE_CLASS_TEXT);
        EditText endpoint = field(fields, "服务器地址", source.optString("endpoint"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setHint("https://server.example");
        EditText auth = sdk ? field(fields, "本机认证端口", source.optString("auth_port"), InputType.TYPE_CLASS_NUMBER)
            : field(fields, "独立登录凭据", source.optString("login_token"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText ca = field(fields, "公开 CA 证书（可留空）", source.optString("ca_pem"),
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        ca.setSingleLine(false);
        ca.setMaxLines(4);
        TextView status = message(fields, "");
        addButton(fields, "保存配置", true, () -> {
            try {
                JSONObject connection = new JSONObject().put("schema_version", sdk ? 2 : 1)
                    .put("endpoint", endpoint.getText().toString()).put("ca_pem", ca.getText().toString());
                if (sdk) {
                    String value = auth.getText().toString().trim();
                    if (!value.matches("[0-9]{1,5}")) throw new IOException("请填写本机认证端口");
                    connection.put("provider", "firebase").put("auth_port", Integer.parseInt(value));
                } else connection.put("login_token", auth.getText().toString().trim());
                ServerProfiles profiles = ServerProfiles.load(activity);
                ServerProfiles.Entry entry = profiles.put(id, label.getText().toString(), connection);
                if (!HookEntry.validateServer(entry.connection.toString())) throw new IOException("游戏不支持这份连接配置");
                if (enableAfterSave) {
                    profiles.select(entry.id);
                    profiles.setEnabled(true);
                }
                profiles.save();
                list();
            } catch (Exception error) { status.setText(reason(error)); }
        });
        dialog.setContentView(page.root);
    }
    private void importFile() {
        try {
            AccountFilePicker.open(activity, uri -> {
                if (uri == null) return;
                try {
                    JSONObject file = readDocument(uri);
                    editor(null, file.optString("name", file.getString("endpoint")), file, false);
                } catch (Exception error) { alert(error); }
            });
        } catch (Exception error) { alert(error); }
    }
    private JSONObject readDocument(Uri uri) throws Exception {
        try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("无法打开文件");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (bytes.size() + count > 40000) throw new IOException("服务器配置文件过大");
                bytes.write(buffer, 0, count);
            }
            JSONObject raw = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            String name = raw.optString("name", raw.getString("endpoint"));
            ServerProfiles.Entry checked = new ServerProfiles.Entry("", name, raw);
            return checked.connection.put("name", checked.name);
        }
    }
    private void exportFile(ServerProfiles.Entry entry) {
        try {
            AccountFilePicker.save(activity, "server.json", uri -> {
                if (uri == null) return;
                try (OutputStream out = activity.getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("无法写入文件");
                    JSONObject value = new JSONObject(entry.connection.toString()).put("name", entry.name);
                    out.write(value.toString(2).getBytes(StandardCharsets.UTF_8));
                } catch (Exception error) { alert(error); }
            });
        } catch (Exception error) { alert(error); }
    }
    private TextView message(LinearLayout parent, String label) {
        TextView text = SettingsUiStyle.text(ctx(), label, 14, SettingsUiStyle.MUTED, false);
        parent.addView(text);
        return text;
    }
    private EditText field(LinearLayout parent, String label, String value, int type) {
        TextView heading = message(parent, label);
        heading.setPadding(0, SettingsUiStyle.dp(ctx(), 12), 0, SettingsUiStyle.dp(ctx(), 4));
        EditText field = PluginDialog.input(ctx());
        field.setSingleLine(true);
        field.setInputType(type);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setText(value);
        parent.addView(field);
        return field;
    }
    private void addButton(LinearLayout parent, String label, boolean primary, Runnable action) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = SettingsUiStyle.dp(ctx(), 12);
        parent.addView(SettingsUiStyle.button(ctx(), label, primary, action), layout);
    }
    private String reason(Exception error) {
        return error instanceof IOException && error.getMessage() != null ? error.getMessage() : "请检查配置文件、地址和证书格式";
    }
    private void alert(Exception error) {
        new PluginDialog.Builder(dialog.getContext()).setTitle("服务器配置").setMessage(reason(error))
            .setPositiveButton("知道了", null).show();
    }
}
