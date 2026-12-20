package dev.injectadb.virtualshizuku;

import dev.injectadb.api.VirtualContainer;
import dev.injectadb.virtualshizuku.service.VirtualFileService;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Chunked file transfer between host-side callers and the virtual
 * filesystem. Container paths are always resolved through
 * {@link VirtualFileService} ({@code VirtualContainer.resolveShellPath} +
 * {@code isFileCommandAllowed}); host paths supplied by containers (the
 * external transfer root) are only used through
 * {@code VirtualContainer.resolveExternalPath}/{@code displayExternalPath}.
 *
 * <p>Sessions are safe for single-writer/single-reader use from the Binder
 * layer; each session synchronises its own methods.</p>
 */
public final class VirtualFileTransfer {
    /** Maximum bytes accepted by one chunked write/read. */
    public static final int MAX_CHUNK_SIZE = 256 * 1024;
    private static final int MAX_TREE_ENTRIES = 20000;
    private static final int MAX_TREE_DEPTH = 64;

    private final VirtualContainer container;
    private final VirtualFileService files;

    public VirtualFileTransfer(VirtualContainer container, VirtualFileService files) {
        if (container == null) throw new IllegalArgumentException("container is null");
        if (files == null) throw new IllegalArgumentException("files is null");
        this.container = container;
        this.files = files;
    }

    // ------------------------------------------------------------------
    // Session factories
    // ------------------------------------------------------------------

    /** Open a chunked push to {@code containerPath}; commit on {@link PushSession#finish()}. */
    public PushSession openPush(String requestingPackage, String containerPath, boolean append) {
        return new PushSession(requestingPackage, containerPath, append);
    }

    /** Open a chunked pull from an existing container file. */
    public PullSession openPull(String requestingPackage, String containerPath) {
        return new PullSession(requestingPackage, containerPath);
    }

    /**
     * Recursively list {@code containerDir}. Each entry is either
     * {@code "D\t<shellDisplayPath>\t0"} or
     * {@code "F\t<shellDisplayPath>\t<size>"}; entries exclude the root
     * directory itself and are sorted lexicographically.
     *
     * @throws IllegalArgumentException when the path is disallowed, missing,
     *         not a directory, or cannot be listed.
     */
    public String[] listTree(String requestingPackage, String containerDir) {
        if (containerDir == null || containerDir.isEmpty()) {
            throw new IllegalArgumentException("container directory is empty");
        }
        String abs = ShellPaths.resolve(null, containerDir);
        File dir = files.resolve(requestingPackage, abs, null);
        if (dir == null) {
            throw new IllegalArgumentException("directory is not accessible: " + containerDir);
        }
        if (!dir.exists()) {
            throw new IllegalArgumentException("No such file or directory: " + containerDir);
        }
        if (!dir.isDirectory()) {
            throw new IllegalArgumentException("Not a directory: " + containerDir);
        }
        List<String> entries = new ArrayList<String>();
        walkTree(requestingPackage, dir, entries, 0);
        // Sort by displayed path (the second tab-separated field), then by
        // the full entry line for deterministic ordering of equal paths.
        Collections.sort(entries, new java.util.Comparator<String>() {
            @Override public int compare(String a, String b) {
                String pa = entryPath(a);
                String pb = entryPath(b);
                int result = pa.compareTo(pb);
                return result != 0 ? result : a.compareTo(b);
            }
        });
        return entries.toArray(new String[0]);
    }

    private static String entryPath(String entry) {
        int first = entry.indexOf('\t');
        if (first < 0) return entry;
        int second = entry.indexOf('\t', first + 1);
        return second < 0 ? entry.substring(first + 1) : entry.substring(first + 1, second);
    }

    private void walkTree(String pkg, File dir, List<String> entries, int depth) {
        if (depth > MAX_TREE_DEPTH) {
            throw new IllegalArgumentException("directory tree is too deep");
        }
        File[] children = dir.listFiles();
        if (children == null) {
            throw new IllegalArgumentException("directory is not accessible: "
                    + displayPath(pkg, dir));
        }
        Arrays.sort(children, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File child : children) {
            if (entries.size() >= MAX_TREE_ENTRIES) {
                throw new IllegalArgumentException("directory tree has too many entries");
            }
            String childPath = child.getAbsolutePath();
            if (!files.isAllowed(pkg, childPath)) continue;
            String display = displayPath(pkg, child);
            if (child.isDirectory()) {
                entries.add("D\t" + display + "\t0");
                walkTree(pkg, child, entries, depth + 1);
            } else if (child.isFile()) {
                entries.add("F\t" + display + "\t" + child.length());
            }
        }
    }

    private String displayPath(String pkg, File file) {
        String display = container.displayShellPath(pkg, file.getAbsolutePath());
        return display != null && !display.isEmpty() ? display : file.getAbsolutePath();
    }

    /** Resolve a container path (relative paths use the default cwd). */
    private File resolveContainer(String pkg, String containerPath, String label) {
        if (containerPath == null || containerPath.isEmpty()) {
            throw new IllegalArgumentException("container path is empty");
        }
        String abs = ShellPaths.resolve(null, containerPath);
        File resolved = files.resolve(pkg, abs, null);
        if (resolved == null) {
            throw new IllegalArgumentException("container path is not accessible: " + label);
        }
        return resolved;
    }

    // ------------------------------------------------------------------
    // PushSession
    // ------------------------------------------------------------------

    /**
     * Chunked write session. A fresh push writes to a temporary file in the
     * target directory and commits it on {@link #finish()}; append mode writes
     * directly to the target in append mode and can be rolled back with
     * {@link #abort()}. {@code finish()} returns the number of bytes written
     * through this session.
     */
    public final class PushSession {
        private final String pkg;
        private final String containerPath;
        private final boolean append;
        private final File target;
        private final boolean targetExisted;
        private final File temp;
        private final FileOutputStream out;
        private final long appendOriginalLength;
        private long bytesWritten;
        private boolean closed;
        private boolean finished;

        private PushSession(String pkg, String containerPath, boolean append) {
            this.pkg = pkg;
            this.containerPath = containerPath;
            this.append = append;
            File resolved = resolveContainer(pkg, containerPath, containerPath);
            if (resolved.isDirectory()) {
                throw new IllegalArgumentException("container path is a directory: "
                        + containerPath);
            }
            File parent = resolved.getParentFile();
            if (parent == null || !parent.isDirectory()) {
                throw new IllegalArgumentException("container directory does not exist: "
                        + containerPath);
            }
            this.target = resolved;
            this.targetExisted = resolved.exists();
            if (append) {
                this.appendOriginalLength = resolved.isFile() ? resolved.length() : 0L;
                this.temp = null;
                try {
                    this.out = new FileOutputStream(resolved, true);
                } catch (IOException e) {
                    throw new IllegalArgumentException("cannot open container path for append: "
                            + containerPath + " (" + e.getMessage() + ")", e);
                }
            } else {
                this.appendOriginalLength = 0L;
                File tmp = null;
                FileOutputStream stream = null;
                try {
                    tmp = File.createTempFile(".vshizuku-push-", ".tmp", parent);
                    stream = new FileOutputStream(tmp);
                } catch (IOException e) {
                    if (tmp != null) tmp.delete();
                    throw new IllegalArgumentException("cannot create temporary file for: "
                            + containerPath + " (" + e.getMessage() + ")", e);
                }
                this.temp = tmp;
                this.out = stream;
            }
        }

        /**
         * Write one chunk (at most {@link #MAX_CHUNK_SIZE} bytes).
         *
         * @return the number of bytes written
         * @throws IllegalArgumentException when the chunk is null/oversized or
         *         the session is closed
         */
        public int write(byte[] chunk) {
            if (chunk == null) throw new IllegalArgumentException("chunk is null");
            if (chunk.length > MAX_CHUNK_SIZE) {
                throw new IllegalArgumentException("chunk too large: " + chunk.length
                        + " > " + MAX_CHUNK_SIZE);
            }
            synchronized (this) {
                if (closed) throw new IllegalArgumentException("push session is closed");
                try {
                    out.write(chunk);
                } catch (IOException e) {
                    closeQuietly(out);
                    closed = true;
                    cleanupTemp();
                    throw new IllegalStateException("cannot write " + containerPath
                            + ": " + e.getMessage(), e);
                }
                bytesWritten += chunk.length;
                return chunk.length;
            }
        }

        /**
         * Close the stream and commit the target. Returns the number of bytes
         * written through this session.
         */
        public long finish() {
            synchronized (this) {
                if (closed) throw new IllegalStateException("push session is closed");
                closed = true;
                try {
                    out.close();
                } catch (IOException e) {
                    cleanupTemp();
                    throw new IllegalStateException("cannot close " + containerPath
                            + ": " + e.getMessage(), e);
                }
                if (append) {
                    finished = true;
                    return bytesWritten;
                }
                if (target.exists() && target.isDirectory()) {
                    cleanupTemp();
                    throw new IllegalStateException("target is a directory: " + containerPath);
                }
                if (!commitTemp()) {
                    cleanupTemp();
                    throw new IllegalStateException("cannot commit " + containerPath);
                }
                finished = true;
                return bytesWritten;
            }
        }

        /**
         * Abort the transfer: discard the temp file, or truncate an append
         * target back to its original length. Idempotent; does nothing after
         * a successful {@link #finish()}.
         */
        public void abort() {
            synchronized (this) {
                if (finished) return;
                if (!closed) {
                    closed = true;
                    closeQuietly(out);
                }
                if (append) {
                    rollbackAppend();
                } else {
                    cleanupTemp();
                }
            }
        }

        private boolean commitTemp() {
            if (temp == null) return false;
            if (temp.renameTo(target)) return true;
            if (target.exists() && !target.delete()) {
                return false;
            }
            if (temp.renameTo(target)) return true;
            FileInputStream in = null;
            FileOutputStream sink = null;
            try {
                in = new FileInputStream(temp);
                sink = new FileOutputStream(target, false);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (n > 0) sink.write(buf, 0, n);
                }
                sink.flush();
                return true;
            } catch (IOException e) {
                return false;
            } finally {
                closeQuietly(in);
                closeQuietly(sink);
                temp.delete();
            }
        }

        private void rollbackAppend() {
            try {
                if (targetExisted) {
                    RandomAccessFile raf = new RandomAccessFile(target, "rw");
                    try {
                        raf.setLength(appendOriginalLength);
                    } finally {
                        raf.close();
                    }
                } else if (target.isFile()) {
                    target.delete();
                }
            } catch (IOException ignored) {
            }
        }

        private void cleanupTemp() {
            if (temp != null && temp.exists()) {
                try {
                    temp.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // PullSession
    // ------------------------------------------------------------------

    /** Chunked read session over one existing container file. */
    public final class PullSession {
        private final String containerPath;
        private final FileInputStream in;
        private final long size;
        private boolean closed;

        private PullSession(String pkg, String containerPath) {
            this.containerPath = containerPath;
            File resolved = resolveContainer(pkg, containerPath, containerPath);
            if (!resolved.exists()) {
                throw new IllegalArgumentException("No such file or directory: " + containerPath);
            }
            if (resolved.isDirectory()) {
                throw new IllegalArgumentException("Is a directory: " + containerPath);
            }
            if (!resolved.isFile()) {
                throw new IllegalArgumentException("Not a regular file: " + containerPath);
            }
            this.size = resolved.length();
            try {
                this.in = new FileInputStream(resolved);
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot open container path: "
                        + containerPath + " (" + e.getMessage() + ")", e);
            }
        }

        /** File size captured when the session opened. */
        public long size() {
            return size;
        }

        /**
         * Read up to {@code maxLen} bytes. Returns an empty array at EOF.
         *
         * @throws IllegalArgumentException when {@code maxLen} is outside
         *         {@code 1..MAX_CHUNK_SIZE} or the session is closed
         */
        public byte[] read(int maxLen) {
            if (maxLen < 1 || maxLen > MAX_CHUNK_SIZE) {
                throw new IllegalArgumentException("maxLen must be between 1 and "
                        + MAX_CHUNK_SIZE + ": " + maxLen);
            }
            synchronized (this) {
                if (closed) throw new IllegalArgumentException("pull session is closed");
                byte[] buffer = new byte[maxLen];
                int n;
                try {
                    while ((n = in.read(buffer, 0, maxLen)) == 0) {
                        // retry zero-length reads; EOF returns -1
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("cannot read " + containerPath
                            + ": " + e.getMessage(), e);
                }
                if (n <= 0) return new byte[0];
                if (n == buffer.length) return buffer;
                byte[] out = new byte[n];
                System.arraycopy(buffer, 0, out, 0, n);
                return out;
            }
        }

        /** Close the underlying file. Idempotent. */
        public void close() {
            synchronized (this) {
                if (closed) return;
                closed = true;
                closeQuietly(in);
            }
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }
}
