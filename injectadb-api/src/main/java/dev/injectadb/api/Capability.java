package dev.injectadb.api;

/** A privileged capability a virtual app may exercise through the bus. */
public enum Capability {
    PACKAGE_VISIBILITY,
    PACKAGE_INSTALL,
    PACKAGE_FREEZE,
    APP_SCHEDULING,
    INPUT_INJECTION,
    SCREENSHOT,
    UI_TREE,
    CLIPBOARD,
    FILE_ACCESS,
    SETTINGS_WRITE,
    APP_OPS_READ,
    APP_OPS_WRITE,
    SHELL_COMMANDS,
    USER_SERVICE,
    LOG_READ
}
