package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;
import dev.injectadb.api.VirtualDiagnostics;
import dev.injectadb.virtualshizuku.service.VirtualPackageService;
import dev.injectadb.virtualshizuku.service.VirtualSystemServices;

import java.util.List;
import java.util.Map;

/** Generic {@code dumpsys <service>}: one dispatcher, DumpWriter reports. */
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
            return ok(new DumpWriter()
                    .line("package").line("activity").line("window").line("display")
                    .line("power").line("battery").line("settings").line("appops")
                    .line("meminfo").line("user").line("services").line("connectivity")
                    .line("wifi").line("bluetooth_manager").line("nfc")
                    .line("telephony.registry").line("notification").line("clipboard")
                    .line("input").line("alarm").line("jobscheduler"));
        }
        if (parsed.has("-h") || parsed.has("--help") || pos.isEmpty()) {
            return error("dumpsys: usage dumpsys <service> [args]\n");
        }
        String service = pos.get(0);
        ParsedArgs rest = parsed.dropPositionals(1);
        int userId = parseUserId(parsed.value("--user"));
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
                return settingsDump(rest, userId);
            case "appops":
                return appOps(context.pkg, rest);
            case "meminfo":
                return meminfo(rest);
            case "user":
                return ok(new DumpWriter()
                        .line("Current user: " + services.activities.currentUserId())
                        .line("UserInfo{0:Owner:13}"));
            case "services":
                return ok(new DumpWriter()
                        .heading("VirtualShizuku service list:")
                        .line("  package").line("  activity").line("  appops")
                        .line("  settings").line("  window").line("  display")
                        .line("  power").line("  input"));
            case "connectivity":
                return ok(new DumpWriter()
                        .heading("Virtual network state: "
                                + (services.device.airplaneMode() ? "airplane-mode" : "connected"))
                        .property("", "Airplane mode", services.device.airplaneMode())
                        .property("", "Mobile data", services.device.dataEnabled())
                        .property("", "Active default network",
                                services.device.dataEnabled() ? "1" : "none"));
            case "wifi":
                return ok(new DumpWriter()
                        .heading("Virtual Wi-Fi state: "
                                + (services.device.wifiEnabled() ? "enabled" : "disabled")));
            case "bluetooth_manager":
                return ok(new DumpWriter()
                        .heading("Virtual Bluetooth state: "
                                + (services.device.bluetoothEnabled() ? "enabled" : "disabled")));
            case "nfc":
                return ok(new DumpWriter()
                        .heading("Virtual NFC state: "
                                + (services.device.nfcEnabled() ? "enabled" : "disabled")));
            case "telephony.registry":
                return ok(new DumpWriter().field("Virtual telephony registry: airplaneMode",
                        services.device.airplaneMode()));
            case "notification":
                return ok(new DumpWriter().heading("Virtual notification service: no notifications"));
            case "clipboard":
                return ok(new DumpWriter()
                        .heading("Virtual clipboard service: isolated per package"));
            case "input":
                return ok(new DumpWriter()
                        .heading("Virtual input service")
                        .field("  displayWidth",
                                services.display.effectiveSize().split("x")[0]));
            case "lock_settings":
                return ok(new DumpWriter().field("lockscreenDisabled",
                        state.lockscreenDisabled()));
            case "device_config":
                return deviceConfigDump(rest);
            case "cpuinfo":
                return ok(new DumpWriter().line("processor\t: virtual ("
                        + services.device.property("ro.product.model", "") + ")"));
            case "SurfaceFlinger":
                return ok(new DumpWriter().heading("Virtual display size: "
                        + services.display.effectiveSize()));
            case "alarm":
                return ok(new DumpWriter()
                        .heading("Virtual alarm manager:")
                        .line("  pending alarms: 0").line("  next wakeup: none"));
            case "jobscheduler":
                return ok(new DumpWriter()
                        .heading("Virtual job scheduler:")
                        .line("  registered jobs: 0").line("  active jobs: 0"));
            default:
                return new ShellCommandHandler.ShellResult(127, "",
                        "Can't find service: " + service + "\n");
        }
    }

    private ShellCommandHandler.ShellResult battery() {
        return ok(new DumpWriter()
                .heading("Current Battery Service state:")
                .line("  AC powered: true")
                .line("  USB powered: false")
                .line("  Wireless powered: false")
                .line("  status: 2")
                .line("  health: 2")
                .line("  present: true")
                .property("  ", "level", services.power.batteryLevel())
                .line("  scale: 100")
                .line("  voltage: 4000")
                .line("  temperature: 300"));
    }

    private ShellCommandHandler.ShellResult activity(String requestingPackage, ParsedArgs rest) {
        String sub = rest.positional(0);
        if ("services".equals(sub)) {
            DumpWriter out = new DumpWriter()
                    .heading("ACTIVITY MANAGER SERVICES (dumpsys activity services)");
            int index = 0;
            for (String service : services.activities.runningServices()) {
                String[] parts = service.split(" ");
                out.line("  * ServiceRecord{" + Integer.toHexString(service.hashCode())
                        + " u0 " + parts[0] + "}")
                        .line("    packageName=" + parts[0].split("/")[0])
                        .line("    processName="
                                + (parts.length > 2 ? parts[2] : parts[0].split("/")[0]))
                        .line("    app=ProcessRecord{"
                                + Integer.toHexString(index++) + " "
                                + (parts.length > 1 ? parts[1] : "0") + ":"
                                + (parts.length > 2 ? parts[2] : "") + "/u0a0}");
            }
            return ok(out);
        }
        if ("lru".equals(sub) || "processes".equals(sub)) {
            DumpWriter out = new DumpWriter()
                    .heading("ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)");
            int index = 0;
            for (String process : services.activities.runningProcesses()) {
                String[] parts = process.split(" ");
                out.line("  #" + index++ + ": fg  TOP  "
                        + (parts.length > 2 ? parts[2] : "") + " pid="
                        + (parts.length > 0 ? parts[0] : "0") + " uid="
                        + (parts.length > 1 ? parts[1] : "0"));
            }
            return ok(out);
        }
        if ("providers".equals(sub)) {
            return ok(new DumpWriter()
                    .heading("Currently installed providers (virtual): none"));
        }
        if ("intents".equals(sub) || "broadcasts".equals(sub)) {
            return ok(new DumpWriter().heading("ACTIVITY MANAGER BROADCAST STATE (virtual)"));
        }
        String top = services.activities.topPackage();
        VirtualDiagnostics.log("dumpsys activity top=" + top
                + " requestingPackage=" + requestingPackage);
        return ok(new DumpWriter()
                .field("topResumedActivity", top == null ? "null" : top)
                .field("mResumedActivity", top == null ? "null" : top));
    }

    private ShellCommandHandler.ShellResult packageDump(String requestingPackage, ParsedArgs rest) {
        String target = rest.positional(0);
        if (target == null) {
            DumpWriter out = new DumpWriter();
            for (VirtualPackageService.Entry entry
                    : services.packages.packages(requestingPackage)) {
                out.line("Package [" + entry.packageName + "]");
            }
            return ok(out);
        }
        if (!services.packages.contains(requestingPackage, target)) {
            return new ShellCommandHandler.ShellResult(127, "",
                    "Package " + target + " not found\n");
        }
        String path = services.packages.apkPath(requestingPackage, target);
        return ok(new DumpWriter()
                .heading("Package [" + target + "]")
                .field("  codePath", path));
    }

    private ShellCommandHandler.ShellResult display(String requestingPackage, String service) {
        String top = services.activities.topPackage();
        if ("window".equals(service)) {
            return ok(new DumpWriter()
                    .heading("WINDOW MANAGER DISPLAY CONTENTS (virtual)")
                    .line("  Display: mDisplayId=0")
                    .line("    mCurrentFocus=Window{0 u0 "
                            + (top != null ? top : "null") + "}")
                    .line("    mFocusedApp=AppWindowToken{0 "
                            + (top != null ? top : "null") + "}"));
        }
        DumpWriter out = new DumpWriter()
                .heading("DISPLAY MANAGER (virtual)")
                .line("  mDisplayId=0")
                .property("  ", "Physical size", services.display.physicalSize())
                .property("  ", "Physical density", services.display.physicalDensity());
        if (services.display.overrideSize() != null) {
            out.property("  ", "Override size", services.display.overrideSize());
        }
        if (services.display.overrideDensity() != null) {
            out.property("  ", "Override density", services.display.overrideDensity());
        }
        return ok(out);
    }

    private ShellCommandHandler.ShellResult settingsDump(ParsedArgs rest, int userId) {
        String namespace = rest.positional(0);
        DumpWriter out = new DumpWriter();
        for (Map.Entry<String, String> entry : services.settings.all().entrySet()) {
            String key = entry.getKey();
            int slash = key.indexOf('/');
            String ns = slash >= 0 ? key.substring(0, slash) : "";
            if (namespace != null && !namespace.equals(ns)) continue;
            out.field(ns + "/" + (slash >= 0 ? key.substring(slash + 1) : key), entry.getValue());
        }
        return ok(out);
    }

    private ShellCommandHandler.ShellResult appOps(String requestingPackage, ParsedArgs rest) {
        String target = rest.positional(0);
        if (target == null) return ok(new DumpWriter().heading("No operations."));
        return ok(new DumpWriter().raw(services.appOps.get(requestingPackage, target)));
    }

    private ShellCommandHandler.ShellResult meminfo(ParsedArgs rest) {
        String target = rest.positional(0);
        DumpWriter out = new DumpWriter();
        for (String process : services.activities.runningProcesses()) {
            String[] parts = process.split(" ");
            String name = parts.length > 2 ? parts[2] : "";
            if (target != null && !name.startsWith(target)) continue;
            out.heading("** MEMINFO in pid " + (parts.length > 0 ? parts[0] : "0")
                    + " [" + name + "] **")
                    .line("                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap")
                    .line("                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free")
                    .line("                ------   ------   ------   ------   ------   ------   ------   ------")
                    .line("  Native Heap        0        0        0        0        0        0        0        0")
                    .line("  Dalvik Heap        0        0        0        0        0        0        0        0")
                    .line("        TOTAL        0        0        0        0        0        0        0        0");
        }
        return ok(out);
    }

    private ShellCommandHandler.ShellResult deviceConfigDump(ParsedArgs rest) {
        String namespace = rest.positional(0);
        DumpWriter out = new DumpWriter();
        for (Map.Entry<String, String> entry : services.settings.allDeviceConfig().entrySet()) {
            String key = entry.getKey();
            int slash = key.indexOf('/');
            String ns = slash >= 0 ? key.substring(0, slash) : "";
            if (namespace != null && !namespace.equals(ns)) continue;
            out.field(ns + "/" + (slash >= 0 ? key.substring(slash + 1) : key), entry.getValue());
        }
        return ok(out);
    }

    private static int parseUserId(String value) {
        if (value == null || value.isEmpty()) return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static ShellCommandHandler.ShellResult ok(DumpWriter writer) {
        return ShellCommandHandler.ShellResult.ok(writer.text());
    }

    private static ShellCommandHandler.ShellResult error(String s) {
        return ShellCommandHandler.ShellResult.error(s);
    }
}
