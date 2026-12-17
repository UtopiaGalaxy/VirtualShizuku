package dev.injectadb.virtualshizuku.service;

import dev.injectadb.api.VirtualContainer;

import java.io.File;

/**
 * Container filesystem entry point. All shell-visible paths go through the
 * container resolver and file-access policy so callers cannot accidentally
 * escape the virtual roots.
 */
public final class VirtualFileService {
    private final VirtualContainer container;

    public VirtualFileService(VirtualContainer container) {
        this.container = container;
    }

    public String resolveShellPath(String requestingPackage, String shellPath) {
        return container.resolveShellPath(requestingPackage, shellPath);
    }

    public File resolve(String requestingPackage, String shellPath, String cwd) {
        if (shellPath == null || shellPath.isEmpty()) return null;
        String path = shellPath;
        if (!path.startsWith("/") && cwd != null && !cwd.isEmpty()) {
            path = cwd.endsWith("/") ? cwd + path : cwd + "/" + path;
        }
        String real = container.resolveShellPath(requestingPackage, path);
        if (real == null || real.isEmpty()) return null;
        if (!container.isFileCommandAllowed(requestingPackage, real)) return null;
        return new File(real);
    }

    public boolean isAllowed(String requestingPackage, String realPath) {
        return realPath != null && !realPath.isEmpty()
                && container.isFileCommandAllowed(requestingPackage, realPath);
    }

    public String display(String requestingPackage, File file) {
        if (file == null) return "";
        String path = container.displayShellPath(requestingPackage, file.getAbsolutePath());
        return path != null ? path : file.getAbsolutePath();
    }
}
