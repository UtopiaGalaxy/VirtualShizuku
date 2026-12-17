package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.service.DumpWriter;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.List;
import java.util.Map;

/** Generic {@code dumpsys <service>}: one dispatcher, service-specific output. */
public final class DumpsysCommand implements VirtualCommand {
    private final VirtualSystemServices services;
    private final VirtualDeviceState state;

    public DumpsysCommand(VirtualSystemServices services, VirtualDeviceState state) {
        this.services = services;
        this.state = state;
    }

    @Override public String name() {
        return "dumpsys";
    }

    @Override public Capability capability(CommandContext context) {
        return Capability.SHELL_COMMANDS;
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        ParsedArgs parsed = new OptionParser()
                .value("-t", "--user", "--display")
                .flag("--proto", "-p", "-a", "-c", "-h", "--help", "-l", "--list",
                        "--skip-services", "--show")
                .parse(context.args);
        List<String> pos = parsed.positionals();
        if (parsed.has("-l") || parsed.has("--list")) {
            return ok("package\nactivity\nwindow\ndisplay\npower\nbattery\nsettings\n"
                    + "appops\nmeminfo\nuser\nservices\nconnectivity\nwifi\n"
                    + "bluetooth_manager\nnfc\ntelephony.registry\n"
                    + "notification\nclipboard\ninput\nalarm\njobscheduler\n");
        }
        if (parsed.has("--help") || parsed.has("-h") || pos.isEmpty()) {
            return error("dumpsys: usage dumpsys <service> [args]\n");
        }
        String service = pos.get(0);
        ParsedArgs rest = parsed.dropPositionals(1);
        switch (service) {
            case "battery":
            case "power":
            case "batterystats":
                return battery();
            case "activity":
            case "activity_task":
                return activity(context.pkg, rest);
            case "package":
                return packageDump(context.pkg, rest);
            case "display":
            case "window":
                return display(context.pkg, service);
            case "settings":
                return settingsDump(rest);
            case "appops":
                return appOps(context.pkg, rest);
            case "meminfo":
                return meminfo(rest);
            case "user":
                return ok("Current user: 0\nUserInfo{0:Owner:13}\n");
            case "services":
                return ok(new DumpWriter().section("VirtualShizuku service list")
                        .list(java.util.Arrays.asList("package", "activity", "appops",
                                "settings", "window", "display", "power", "input"))
                        .toString());
            case "connectivity":
                return ok("Virtual network state: "
                        + (state.airplaneMode() ? "airplane-mode" : "connected")
                        + "\nAirplane mode: " + state.airplaneMode() + "\n"
                        + "Mobile data: " + state.dataEnabled() + "\n"
                        + "Active default network: " + (state.dataEnabled() ? "1" : "none")
                        + "\n");
            case "wifi":
                return ok("Virtual Wi-Fi state: "
                        + (state.wifiEnabled() ? "enabled" : "disabled") + "\n");
            case "bluetooth_manager":
                return ok("Virtual Bluetooth state: "
                        + (state.bluetoothEnabled() ? "enabled" : "disabled") + "\n");
            case "nfc":
                return ok("Virtual NFC state: "
                        + (state.nfcEnabled() ? "enabled" : "disabled") + "\n");
            case "telephony.registry":
                return ok("Virtual telephony registry: airplaneMode="
                        + state.airplaneMode() + "\n");
            case "notification":
                return ok("Virtual notification service: no notifications\n");
            case "clipboard":
                return ok("Virtual clipboard service: isolated per package\n");
            case "input":
                return ok("Virtual input service\n  displayWidth="
                        + services.display.effectiveSize().split("x")[0] + "\n");
            case "lock_settings":
                return ok("lockscreenDisabled=" + state.lockscreenDisabled() + "\n");
            case "device_config":
                return deviceConfigDump(rest);
            case "cpuinfo":
                return ok("processor\t: virtual (" + state.getProperty("ro.product.model", "")
                        + ")\n");
            case "SurfaceFlinger":
                return ok("Virtual display size: " + services.display.effectiveSize() + "\n");
            case "alarm":
                return ok(new DumpWriter().section("Virtual alarm manager")
                        .field("pending alarms", 0).field("next wakeup", "none")
                        .toString());
            case "jobscheduler":
                return ok(new DumpWriter().section("Virtual job scheduler")
                        .field("registered jobs", 0).field("active jobs", 0)
                        .toString());
            default:
                return new ShellCommandHandler.ShellResult(127, "",
                        "Can't find service: " + service + "\n");
        }
    }

    private ShellCommandHandler.ShellResult battery() {
        return ok(new DumpWriter().section("Current Battery Service state")
                .field("AC powered", true)
                .field("USB powered", false)
                .field("Wireless powered", false)
                .field("status", 2)
                .field("health", 2)
                .field("present", true)
                .field("level", services.power.batteryLevel())
                .field("scale", 100)
                .field("voltage", 4000)
                .field("temperature", 300)
                .toString());
    }

    private ShellCommandHandler.ShellResult activity(String requestingPackage, ParsedArgs rest) {
        String sub = rest.positional(0);
        if ("services".equals(sub)) {
            StringBuilder out = new StringBuilder(
                    "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n");
            int index = 0;
            for (String service : services.activities.runningServices()) {
                String[] parts = service.split(" ");
                out.append("  * ServiceRecord{").append(Integer.toHexString(service.hashCode()))
                        .append(" u0 ").append(parts[0]).append("}\n")
                        .append("    packageName=").append(parts[0].split("/")[0])
                        .append(" processName=")
                        .append(parts.length > 2 ? parts[2] : parts[0].split("/")[0])
                        .append("\n    app=ProcessRecord{")
                        .append(Integer.toHexString(index++)).append(" ")
                        .append(parts.length > 1 ? parts[1] : "0").append(":")
                        .append(parts.length > 2 ? parts[2] : "").append("/u0a0}\n");
            }
            return ok(out.toString());
        }
        if ("lru".equals(sub) || "processes".equals(sub)) {
            StringBuilder out = new StringBuilder(
                    "ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)\n");
            int index = 0;
            for (String process : services.activities.runningProcesses()) {
                String[] parts = process.split(" ");
                out.append("  #").append(index++).append(": fg  TOP  ")
                        .append(parts.length > 2 ? parts[2] : "").append(" pid=")
                        .append(parts.length > 0 ? parts[0] : "0").append(" uid=")
                        .append(parts.length > 1 ? parts[1] : "0").append("\n");
            }
            return ok(out.toString());
        }
        if ("providers".equals(sub)) {
            return ok("Currently installed providers (virtual): none\n");
        }
        if ("intents".equals(sub) || "broadcasts".equals(sub)) {
            return ok("ACTIVITY MANAGER BROADCAST STATE (virtual)\n");
        }
        String top = services.activities.topPackage();
        VirtualDiagnostics.log("dumpsys activity top=" + top
                + " requestingPackage=" + requestingPackage);
        return ok("topResumedActivity=" + (top == null ? "null" : top) + "\n"
                + "mResumedActivity=" + (top == null ? "null" : top) + "\n");
    }

    private ShellCommandHandler.ShellResult packageDump(String requestingPackage, ParsedArgs rest) {
        String target = rest.positional(0);
        if (target == null) {
            StringBuilder out = new StringBuilder();
            for (dev.injectadb.virtualshizuku.service.VirtualPackageService.Entry entry
                    : services.packages.packages(requestingPackage)) {
                out.append("Package [").append(entry.packageName).append("]\n");
            }
            return ok(out.toString());
        }
        if (!services.packages.contains(requestingPackage, target)) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Package " + target + " not found\n");
        }
        String path = services.packages.apkPath(requestingPackage, target);
        return ok("Package [" + target + "]\n  codePath="
                + path + "\n");
    }

    private ShellCommandHandler.ShellResult display(String requestingPackage, String service) {
        String top = services.activities.topPackage();
        if ("window".equals(service)) {
            return ok("WINDOW MANAGER DISPLAY CONTENTS (virtual)\n"
                    + "  Display: mDisplayId=0\n"
                    + "    mCurrentFocus=Window{0 u0 "
                    + (top != null ? top : "null") + "}\n"
                    + "    mFocusedApp=AppWindowToken{0 " + (top != null ? top : "null") + "}\n");
        }
        StringBuilder out = new StringBuilder("DISPLAY MANAGER (virtual)\n"
                + "  mDisplayId=0\n"
                + "  Physical size: " + services.display.physicalSize() + "\n"
                + "  Physical density: " + services.display.physicalDensity() + "\n");
        if (services.display.overrideSize() != null) {
            out.append("  Override size: ").append(services.display.overrideSize()).append("\n");
        }
        if (services.display.overrideDensity() != null) {
            out.append("  Override density: ").append(services.display.overrideDensity())
                    .append("\n");
        }
        return ok(out.toString());
    }

    private ShellCommandHandler.ShellResult settingsDump(ParsedArgs rest) {
        String namespace = rest.positional(0);
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : state.settings().entrySet()) {
            String key = entry.getKey();
            int slash = key.indexOf('/');
            String ns = slash >= 0 ? key.substring(0, slash) : "";
            if (namespace != null && !namespace.equals(ns)) continue;
            out.append(ns).append("/").append(slash >= 0 ? key.substring(slash + 1) : key)
                    .append("=").append(entry.getValue()).append("\n");
        }
        return ok(out.toString());
    }

    private ShellCommandHandler.ShellResult appOps(String requestingPackage, ParsedArgs rest) {
        String target = rest.positional(0);
        if (target == null) return ok("No operations.\n");
        return ok(services.appOps.get(requestingPackage, target));
    }

    private ShellCommandHandler.ShellResult meminfo(ParsedArgs rest) {
        String target = rest.positional(0);
        StringBuilder out = new StringBuilder();
        for (String process : services.activities.runningProcesses()) {
            String[] parts = process.split(" ");
            String name = parts.length > 2 ? parts[2] : "";
            if (target != null && !name.startsWith(target)) continue;
            out.append("** MEMINFO in pid ").append(parts.length > 0 ? parts[0] : "0")
                    .append(" [").append(name).append("] **\n")
                    .append("                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap\n")
                    .append("                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free\n")
                    .append("                ------   ------   ------   ------   ------   ------   ------   ------\n")
                    .append("  Native Heap        0        0        0        0        0        0        0        0\n")
                    .append("  Dalvik Heap        0        0        0        0        0        0        0        0\n")
                    .append("        TOTAL        0        0        0        0        0        0        0        0\n");
        }
        return ok(out.toString());
    }

    private ShellCommandHandler.ShellResult deviceConfigDump(ParsedArgs rest) {
        String namespace = rest.positional(0);
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : state.deviceConfig().entrySet()) {
            String key = entry.getKey();
            int slash = key.indexOf('/');
            String ns = slash >= 0 ? key.substring(0, slash) : "";
            if (namespace != null && !namespace.equals(ns)) continue;
            out.append(ns).append("/").append(slash >= 0 ? key.substring(slash + 1) : key)
                    .append("=").append(entry.getValue()).append("\n");
        }
        return ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult ok(String s) {
        return ShellCommandHandler.ShellResult.ok(s);
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
