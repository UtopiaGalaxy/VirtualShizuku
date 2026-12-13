package top.niunaijun.blackboxa.virtualshizuku;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Built-in Shizuku manager: lists virtual apps that use Shizuku and lets
 * the user grant/revoke VirtualShizuku permission per app, like the real
 * Shizuku manager's "Authorized applications" screen.
 */
public class VirtualShizukuManagerActivity extends Activity {

    private List<VirtualShizukuManager.ShizukuApp> apps;
    private TextView header;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("VirtualShizuku 管理");

        VirtualShizukuManager manager = VirtualShizukuManager.init(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        header = new TextView(this);
        header.setTextSize(15);
        root.addView(header);

        TextView hint = new TextView(this);
        hint.setText("以下为容器内检测到的 Shizuku 应用。开关即授权状态，"
                + "撤销后该应用的虚拟 shell 能力立即失效（已运行进程需重启应用完全生效）。");
        hint.setPadding(0, pad / 2, 0, pad);
        root.addView(hint);

        ListView list = new ListView(this);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        if (manager == null) {
            header.setText("VirtualShizuku 未运行（需要 Android 6+）");
            return;
        }
        apps = manager.listShizukuApps();
        updateHeader(manager);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return apps.size(); }
            @Override public Object getItem(int i) { return apps.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convertView, ViewGroup parent) {
                VirtualShizukuManager.ShizukuApp app = apps.get(i);
                LinearLayout row = new LinearLayout(VirtualShizukuManagerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, pad / 2, 0, pad / 2);

                LinearLayout texts = new LinearLayout(VirtualShizukuManagerActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                TextView label = new TextView(VirtualShizukuManagerActivity.this);
                label.setText(app.label);
                label.setTextSize(16);
                TextView pkg = new TextView(VirtualShizukuManagerActivity.this);
                pkg.setText(app.packageName + (app.userId > 0 ? "  · 空间 " + app.userId : ""));
                pkg.setTextSize(12);
                texts.addView(label);
                texts.addView(pkg);
                row.addView(texts, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                Switch toggle = new Switch(VirtualShizukuManagerActivity.this);
                toggle.setChecked(manager.isGranted(app.packageName));
                toggle.setOnCheckedChangeListener((button, checked) -> {
                    manager.setGranted(app.packageName, checked);
                    updateHeader(manager);
                    Toast.makeText(VirtualShizukuManagerActivity.this,
                            app.label + (checked ? " 已授权" : " 已撤销授权"),
                            Toast.LENGTH_SHORT).show();
                });
                row.addView(toggle);
                return row;
            }
        });
        if (apps.isEmpty()) {
            hint.setText("容器内暂未检测到使用 Shizuku 的应用。装一个 Shizuku 应用到容器后回到这里授权。");
        }
    }

    private void updateHeader(VirtualShizukuManager manager) {
        header.setText("VirtualShizuku 正在运行 · API 13 · uid 2000 (shell)\n已授权应用："
                + manager.grantedPackages().size() + " / " + (apps == null ? 0 : apps.size()));
    }
}
