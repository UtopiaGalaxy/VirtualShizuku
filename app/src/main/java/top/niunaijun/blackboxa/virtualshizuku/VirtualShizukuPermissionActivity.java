package top.niunaijun.blackboxa.virtualshizuku;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;

/** Host-UI prompt for VirtualShizuku authorization requests. */
public class VirtualShizukuPermissionActivity extends Activity {
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_REQUEST_CODE = "request_code";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String pkg = getIntent().getStringExtra(EXTRA_PACKAGE);
        int requestCode = getIntent().getIntExtra(EXTRA_REQUEST_CODE, 0);
        new AlertDialog.Builder(this)
                .setTitle("VirtualShizuku 授权")
                .setMessage(pkg + " 请求使用 VirtualShizuku（虚拟 shell 权限）。\n"
                        + "授权后它可以在容器内执行 shell 命令、管理工作区内的应用。"
                        + "所有操作都会被审计，且不能绕过隐私设置。")
                .setPositiveButton("允许", (d, w) -> {
                    decide(pkg, requestCode, true);
                })
                .setNegativeButton("拒绝", (d, w) -> {
                    decide(pkg, requestCode, false);
                })
                .setOnCancelListener(d -> decide(pkg, requestCode, false))
                .show();
    }

    private void decide(String pkg, int requestCode, boolean allowed) {
        VirtualShizukuManager manager = VirtualShizukuManager.get();
        if (manager != null && pkg != null) {
            manager.onPermissionDecision(pkg, requestCode, allowed);
        }
        finish();
    }
}
