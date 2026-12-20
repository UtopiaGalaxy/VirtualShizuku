package dev.injectadb.virtualshizuku.android;

/**
 * Shizuku wire protocol constants, as observed from the public Shizuku-API.
 * AIDL explicit method ids become transaction codes FIRST_CALL_TRANSACTION + id.
 */
public final class ShizukuProtocol {
    private ShizukuProtocol() {}

    public static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    public static final int SERVER_VERSION = 13;
    public static final int SERVER_PATCH_VERSION = 6;
    public static final int VIRTUAL_SHELL_UID = 2000;
    public static final String SELINUX_CONTEXT = "u:r:shell:s0";
    public static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";

    // IShizukuService transactions (1 = transactRemote, not in AIDL)
    public static final int TX_TRANSACT_REMOTE = 1;
    public static final int TX_GET_VERSION = 3;          // aidl 2
    public static final int TX_GET_UID = 4;              // aidl 3
    public static final int TX_CHECK_PERMISSION = 5;     // aidl 4
    public static final int TX_NEW_PROCESS = 8;          // aidl 7
    public static final int TX_GET_SELINUX_CONTEXT = 9;  // aidl 8
    public static final int TX_GET_SYSTEM_PROPERTY = 10; // aidl 9
    public static final int TX_SET_SYSTEM_PROPERTY = 11; // aidl 10
    public static final int TX_ADD_USER_SERVICE = 12;    // aidl 11
    public static final int TX_REMOVE_USER_SERVICE = 13; // aidl 12
    public static final int TX_ATTACH_APPLICATION_V12 = 14; // legacy, pre-v13
    public static final int TX_REQUEST_PERMISSION = 15;  // aidl 14
    public static final int TX_CHECK_SELF_PERMISSION = 16; // aidl 15
    public static final int TX_SHOULD_SHOW_RATIONALE = 17; // aidl 16
    public static final int TX_ATTACH_APPLICATION = 18;  // aidl 17
    public static final int TX_EXIT = 101;               // aidl 100
    public static final int TX_ATTACH_USER_SERVICE = 102; // aidl 101
    public static final int TX_DISPATCH_PACKAGE_CHANGED = 103; // aidl 102
    public static final int TX_IS_HIDDEN = 104;          // aidl 103
    public static final int TX_DISPATCH_PERMISSION_RESULT = 105; // aidl 104
    public static final int TX_GET_FLAGS_FOR_UID = 106;  // aidl 105
    public static final int TX_UPDATE_FLAGS_FOR_UID = 107; // aidl 106

    // VirtualShizuku extensions for chunked external <-> container file
    // transfer. These are server-side transaction codes outside the Shizuku
    // AIDL range so they cannot collide with future Shizuku methods.
    public static final int TX_FILE_ROOT = 200;
    public static final int TX_FILE_PUSH_START = 201;
    public static final int TX_FILE_PUSH_WRITE = 202;
    public static final int TX_FILE_PUSH_FINISH = 203;
    public static final int TX_FILE_PUSH_ABORT = 204;
    public static final int TX_FILE_PULL_START = 205;
    public static final int TX_FILE_PULL_READ = 206;
    public static final int TX_FILE_PULL_FINISH = 207;
    public static final int TX_FILE_SYNC_LIST = 208;

    /**
     * Maximum bytes carried by one Binder transfer transaction. Android's
     * Binder transaction buffer is ~1 MiB; staying at 256 KiB leaves ample
     * room for Parcel headers and avoids TransactionTooLargeException.
     */
    public static final int MAX_TRANSFER_CHUNK = 256 * 1024;

    // IShizukuApplication callbacks (server -> client)
    public static final int TX_APP_BIND_APPLICATION = 2;        // aidl 1
    public static final int TX_APP_DISPATCH_PERMISSION_RESULT = 3; // aidl 2

    // Provider delivery
    public static final String PROVIDER_METHOD_SEND_BINDER = "sendBinder";
    public static final String PROVIDER_METHOD_GET_BINDER = "getBinder";
    public static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";

    // Bundle keys
    public static final String KEY_ATTACH_PACKAGE = "shizuku:attach-package-name";
    public static final String KEY_ATTACH_API_VERSION = "shizuku:attach-api-version";
    public static final String KEY_REPLY_VERSION = "shizuku:attach-reply-version";
    public static final String KEY_REPLY_PATCH_VERSION = "shizuku:attach-reply-patch-version";
    public static final String KEY_REPLY_UID = "shizuku:attach-reply-uid";
    public static final String KEY_REPLY_SECONTEXT = "shizuku:attach-reply-secontext";
    public static final String KEY_REPLY_PERMISSION_GRANTED = "shizuku:attach-reply-permission-granted";
    public static final String KEY_REPLY_SHOULD_SHOW_RATIONALE =
            "shizuku:attach-reply-should-show-request-permission-rationale";
    public static final String KEY_PERMISSION_REPLY_ALLOWED = "shizuku:request-permission-reply-allowed";
    public static final String KEY_PERMISSION_REPLY_ONETIME = "shizuku:request-permission-reply-is-onetime";
}
