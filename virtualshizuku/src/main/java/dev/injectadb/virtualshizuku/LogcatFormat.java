package dev.injectadb.virtualshizuku;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Parses and renders the structured virtual log records written by VirtualDebugLog. */
public final class LogcatFormat {
    public static final class Entry {
        public final long epochMillis;
        public final String uid;
        public final String pid;
        public final String tid;
        public final String level;
        public final String tag;
        public final String pkg;
        public final String msg;

        Entry(long epochMillis, String uid, String pid, String tid, String level,
              String tag, String pkg, String msg) {
            this.epochMillis = epochMillis;
            this.uid = uid;
            this.pid = pid;
            this.tid = tid;
            this.level = level;
            this.tag = tag;
            this.pkg = pkg;
            this.msg = msg;
        }
    }

    private LogcatFormat() {}

    public static Entry parseLine(String line) {
        if (line == null) return null;
        String[] p = line.split("\t", 8);
        if (p.length != 8) return null;
        try {
            return new Entry(Long.parseLong(p[0]), p[1], p[2], p[3], p[4], p[5], p[6], p[7]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String format(Entry e, boolean withUid, boolean withEpoch) {
        String time;
        if (withEpoch) {
            long sec = e.epochMillis / 1000;
            long ms = Math.abs(e.epochMillis % 1000);
            time = sec + "." + (ms < 100 ? (ms < 10 ? "00" : "0") : "") + ms;
        } else {
            time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date(e.epochMillis));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(time).append(' ');
        if (withUid) sb.append(e.uid).append(' ');
        sb.append(e.pid).append(' ').append(e.tid).append(' ').append(e.level);
        if (withUid) {
            sb.append(' ').append(e.tag).append(": ").append(e.msg);
        } else {
            sb.append('/').append(e.tag).append(": ").append(e.msg);
        }
        return sb.toString();
    }

    /** Android's {@code logcat -v brief}: {@code I/Tag( pid): message}. */
    public static String formatBrief(Entry e) {
        return e.level + "/" + e.tag + "(" + e.pid + "): " + e.msg;
    }
}
