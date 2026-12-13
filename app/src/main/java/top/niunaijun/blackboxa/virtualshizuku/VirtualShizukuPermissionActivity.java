package top.niunaijun.blackboxa.virtualshizuku;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import top.niunaijun.blackboxa.R;

/** Host-UI prompt for VirtualShizuku authorization requests (Material). */
public class VirtualShizukuPermissionActivity extends AppCompatActivity {
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_REQUEST_CODE = "request_code";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String pkg = getIntent().getStringExtra(EXTRA_PACKAGE);
        int requestCode = getIntent().getIntExtra(EXTRA_REQUEST_CODE, 0);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.virtual_shizuku_permission_title)
                .setMessage(getString(R.string.virtual_shizuku_permission_message, pkg))
                .setPositiveButton(R.string.virtual_shizuku_allow,
                        (d, w) -> decide(pkg, requestCode, true))
                .setNegativeButton(R.string.virtual_shizuku_deny,
                        (d, w) -> decide(pkg, requestCode, false))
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
