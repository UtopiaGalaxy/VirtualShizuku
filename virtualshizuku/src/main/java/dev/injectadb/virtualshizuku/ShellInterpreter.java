package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.Compat;
import dev.injectadb.api.PolicyEngine;
import dev.injectadb.api.ShellCommandHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure-Java POSIX-like shell interpreter for the virtual shell.
 *
 * <p>Supports quoting/escapes, {@code $VAR}/{@code ${VAR}}/{@code $?}
 * expansion, shell variables and exported environment, builtins
 * ({@code cd}, {@code pwd}, {@code exit}, {@code echo}, {@code true},
 * {@code false}, {@code :}, {@code export}, {@code unset}, {@code env},
 * {@code set}), command lists ({@code ;}, newline, {@code &&}, {@code ||}),
 * pipelines, and redirections ({@code <}, {@code >}, {@code >>}, {@code 2>},
 * {@code 2>>}, {@code 2>&1}, {@code >&2}, {@code &>}, {@code &>>}). Every
 * non-builtin command is dispatched to the registered {@link VirtualCommand}s
 * or file utilities of the owning {@link VirtualShell}, so policy checks and
 * state handling stay in one place.</p>
 *
 * <p>All virtual filesystem paths are resolved through
 * {@link dev.injectadb.virtualshizuku.service.VirtualFileService} (container
 * resolver + {@code isFileCommandAllowed}); host paths are never interpreted
 * directly. Background jobs ({@code &}) are rejected explicitly instead of
 * being run synchronously or hanging.</p>
 */
public final class ShellInterpreter {
    private final VirtualShell shell;

    public ShellInterpreter(VirtualShell shell) {
        this.shell = shell;
    }

    /** Default environment applied when the caller does not provide one. */
    public static Map<String, String> defaultEnv() {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("PATH", "/system/bin:/system/xbin");
        env.put("HOME", "/data/local/tmp");
        env.put("TMPDIR", "/data/local/tmp");
        env.put("USER", "shell");
        env.put("SHELL", "/system/bin/sh");
        return env;
    }

    /** Copy {@code overrides} over the defaults, dropping null keys/values. */
    public static Map<String, String> withDefaults(Map<String, String> overrides) {
        Map<String, String> env = defaultEnv();
        if (overrides != null) {
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isEmpty()) continue;
                env.put(key, entry.getValue() != null ? entry.getValue() : "");
            }
        }
        return env;
    }

    /**
     * Mutable shell session state preserved across interactive lines and
     * across commands in one script.
     */
    public static final class Session {
        private final Map<String, String> variables = new LinkedHashMap<String, String>();
        private final Set<String> exported = new LinkedHashSet<String>();
        private String cwd;
        private int lastExit;
        private boolean exitRequested;
        private int exitCode;

        public Session(String cwd, Map<String, String> env) {
            this.cwd = cwd == null || cwd.isEmpty()
                    ? ShellPaths.DEFAULT_CWD
                    : ShellPaths.resolve(null, cwd);
            Map<String, String> initial = withDefaults(env);
            for (Map.Entry<String, String> entry : initial.entrySet()) {
                variables.put(entry.getKey(), entry.getValue());
                exported.add(entry.getKey());
            }
        }

        public String cwd() {
            return cwd;
        }

        public int lastExit() {
            return lastExit;
        }

        public boolean exitRequested() {
            return exitRequested;
        }

        public int exitCode() {
            return exitCode;
        }
    }

    // ------------------------------------------------------------------
    // Entry points
    // ------------------------------------------------------------------

    /**
     * Parse and execute a script/command line. Output is streamed to
     * {@code stdout}/{@code stderr} as each simple command or pipeline
     * completes. {@code stdin} may be null when no input is available.
     */
    public int run(String pkg, String script, InputStream stdin, OutputStream stdout,
                   OutputStream stderr, Session session) {
        Sink out = new StreamSink(stdout);
        Sink err = new StreamSink(stderr);
        if (script == null || script.isEmpty()) return session.lastExit;
        List<Token> tokens;
        try {
            tokens = lex(script);
            Script parsed = parse(tokens);
            if (parsed.items.isEmpty()) return session.lastExit;
            return executeScript(pkg, parsed, stdin, out, err, session);
        } catch (ParseException e) {
            err.write(utf8("sh: " + e.getMessage() + "\n"));
            err.flush();
            session.lastExit = 2;
            return 2;
        }
    }

    /**
     * Execute one already-parsed argv without re-interpreting shell syntax.
     * Used by PATH shims and by {@code VirtualShell.executeArgs}.
     */
    public int runArgv(String pkg, String[] argv, InputStream stdin, OutputStream stdout,
                       OutputStream stderr, Session session) {
        Sink out = new StreamSink(stdout);
        Sink err = new StreamSink(stderr);
        List<String> args = new ArrayList<String>();
        if (argv != null) {
            for (String arg : argv) if (arg != null) args.add(arg);
        }
        if (args.isEmpty()) return session.lastExit;
        SimpleCommand command = new SimpleCommand();
        for (String arg : args) {
            Word word = new Word();
            word.quoted = true;
            word.addLiteral(arg, true);
            command.words.add(word);
        }
        int status = executeSimple(pkg, command, null, stdin, out, err, session);
        if (session.exitRequested) return session.exitCode;
        return status;
    }

    // ------------------------------------------------------------------
    // Lexer
    // ------------------------------------------------------------------

    private enum TokType { WORD, SEMI, NEWLINE, AND_IF, OR_IF, PIPE, AMP, REDIR }

    private enum RedirKind { IN, OUT, APPEND, DUP }

    private static final class Token {
        final TokType type;
        final Word word;
        final Redir redir;

        private Token(TokType type, Word word, Redir redir) {
            this.type = type;
            this.word = word;
            this.redir = redir;
        }

        static Token word(Word word) { return new Token(TokType.WORD, word, null); }
        static Token op(TokType type) { return new Token(type, null, null); }
        static Token redir(Redir redir) { return new Token(TokType.REDIR, null, redir); }
    }

    private static final class Redir {
        final RedirKind kind;
        /** Destination fd for OUT/APPEND (1 or 2), source fd for DUP, 0 for IN. */
        final int fd;
        final boolean both;
        final String op;
        Word target;

        Redir(RedirKind kind, int fd, boolean both, String op) {
            this.kind = kind;
            this.fd = fd;
            this.both = both;
            this.op = op;
        }
    }

    private static final class Part {
        final boolean variable;
        String text;
        final boolean quoted;

        Part(boolean variable, String text, boolean quoted) {
            this.variable = variable;
            this.text = text;
            this.quoted = quoted;
        }
    }

    private static final class Word {
        final List<Part> parts = new ArrayList<Part>();
        boolean quoted;

        void addLiteral(String value, boolean partQuoted) {
            if (value == null || value.isEmpty()) return;
            if (!parts.isEmpty()) {
                Part last = parts.get(parts.size() - 1);
                if (!last.variable && last.quoted == partQuoted) {
                    last.text = last.text + value;
                    return;
                }
            }
            parts.add(new Part(false, value, partQuoted));
        }

        void addVar(String name) {
            parts.add(new Part(true, name, true));
        }

        String expand(Session session) {
            StringBuilder out = new StringBuilder();
            for (Part part : parts) {
                if (!part.variable) {
                    out.append(part.text);
                } else if ("?".equals(part.text)) {
                    out.append(session.lastExit);
                } else {
                    String value = session.variables.get(part.text);
                    if (value != null) out.append(value);
                }
            }
            return out.toString();
        }

        boolean isAssignment() {
            if (parts.isEmpty()) return false;
            Part first = parts.get(0);
            if (first.variable || first.quoted) return false;
            int eq = first.text.indexOf('=');
            if (eq <= 0) return false;
            return isValidName(first.text.substring(0, eq));
        }

        String assignmentName() {
            Part first = parts.get(0);
            return first.text.substring(0, first.text.indexOf('='));
        }

        String assignmentValue(Session session) {
            Part first = parts.get(0);
            int eq = first.text.indexOf('=');
            StringBuilder out = new StringBuilder(first.text.substring(eq + 1));
            for (int i = 1; i < parts.size(); i++) {
                Part part = parts.get(i);
                if (!part.variable) {
                    out.append(part.text);
                } else if ("?".equals(part.text)) {
                    out.append(session.lastExit);
                } else {
                    String value = session.variables.get(part.text);
                    if (value != null) out.append(value);
                }
            }
            return out.toString();
        }
    }

    private static final class ParseException extends Exception {
        ParseException(String message) {
            super(message);
        }
    }

    private static boolean isNameStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isNamePart(char c) {
        return isNameStart(c) || (c >= '0' && c <= '9');
    }

    private static boolean isValidName(String name) {
        if (name == null || name.isEmpty() || !isNameStart(name.charAt(0))) return false;
        for (int i = 1; i < name.length(); i++) {
            if (!isNamePart(name.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\f';
    }

    private static final class Lexer {
        private final String script;
        private final List<Token> tokens = new ArrayList<Token>();
        private int i;
        private Word word = new Word();
        private boolean inWord;
        private boolean pendingRedirTarget;

        Lexer(String script) {
            this.script = script;
        }

        List<Token> lex() throws ParseException {
            int n = script.length();
            while (i < n) {
                char c = script.charAt(i);
                if (c == '\\') {
                    if (i + 1 < n) {
                        char next = script.charAt(i + 1);
                        if (next == '\n') {
                            i += 2;
                            continue;
                        }
                        word.addLiteral(String.valueOf(next), true);
                        inWord = true;
                        i += 2;
                    } else {
                        word.addLiteral("\\", false);
                        inWord = true;
                        i++;
                    }
                    continue;
                }
                if (c == '\'') {
                    inWord = true;
                    word.quoted = true;
                    int end = script.indexOf('\'', i + 1);
                    if (end < 0) throw new ParseException("unterminated single quote");
                    String literal = script.substring(i + 1, end);
                    if (!literal.isEmpty()) word.addLiteral(literal, true);
                    i = end + 1;
                    continue;
                }
                if (c == '"') {
                    inWord = true;
                    word.quoted = true;
                    i++;
                    boolean closed = false;
                    while (i < n) {
                        char d = script.charAt(i);
                        if (d == '"') {
                            i++;
                            closed = true;
                            break;
                        }
                        if (d == '\\' && i + 1 < n) {
                            char e = script.charAt(i + 1);
                            if (e == '\n') {
                                i += 2;
                                continue;
                            }
                            if (e == '$' || e == '"' || e == '\\' || e == '`') {
                                word.addLiteral(String.valueOf(e), true);
                                i += 2;
                                continue;
                            }
                            word.addLiteral("\\", true);
                            i++;
                            continue;
                        }
                        if (d == '$') {
                            i = expandDollar(i, true);
                            continue;
                        }
                        word.addLiteral(String.valueOf(d), true);
                        i++;
                    }
                    if (!closed) throw new ParseException("unterminated double quote");
                    continue;
                }
                if (!inWord && c == '#') {
                    while (i < n && script.charAt(i) != '\n') i++;
                    continue;
                }
                if (c == '$') {
                    i = expandDollar(i, false);
                    inWord = true;
                    continue;
                }
                if (c == ';') {
                    flushWord();
                    tokens.add(Token.op(TokType.SEMI));
                    i++;
                    continue;
                }
                if (c == '\n') {
                    flushWord();
                    tokens.add(Token.op(TokType.NEWLINE));
                    i++;
                    continue;
                }
                if (c == '|') {
                    flushWord();
                    if (i + 1 < n && script.charAt(i + 1) == '|') {
                        tokens.add(Token.op(TokType.OR_IF));
                        i += 2;
                    } else {
                        tokens.add(Token.op(TokType.PIPE));
                        i++;
                    }
                    continue;
                }
                if (c == '&') {
                    if (i + 1 < n && script.charAt(i + 1) == '&') {
                        flushWord();
                        tokens.add(Token.op(TokType.AND_IF));
                        i += 2;
                        continue;
                    }
                    if (i + 1 < n && script.charAt(i + 1) == '>') {
                        if (pendingRedirTarget) {
                            if (inWord) flushWord();
                        } else {
                            flushWord();
                        }
                        int j = i + 1; // at '>'
                        j++;
                        boolean append = false;
                        if (j < n && script.charAt(j) == '>') {
                            append = true;
                            j++;
                        }
                        Redir redir = new Redir(append ? RedirKind.APPEND : RedirKind.OUT,
                                -1, true, append ? "&>>" : "&>");
                        tokens.add(Token.redir(redir));
                        pendingRedirTarget = true;
                        i = j;
                        continue;
                    }
                    flushWord();
                    tokens.add(Token.op(TokType.AMP));
                    i++;
                    continue;
                }
                if (c == '<' || c == '>') {
                    int fd = prepareRedirect(c == '<' ? 0 : 1);
                    if (c == '<') {
                        if (i + 1 < n && script.charAt(i + 1) == '<') {
                            throw new ParseException("here-documents are not supported");
                        }
                        if (i + 1 < n && script.charAt(i + 1) == '&') {
                            throw new ParseException("input fd duplication is not supported");
                        }
                        tokens.add(Token.redir(new Redir(RedirKind.IN, fd, false,
                                fd == 0 ? "<" : fd + "<")));
                        pendingRedirTarget = true;
                        i++;
                        continue;
                    }
                    boolean append = false;
                    boolean dup = false;
                    i++;
                    if (i < n && script.charAt(i) == '>') {
                        append = true;
                        i++;
                    } else if (i < n && script.charAt(i) == '&') {
                        dup = true;
                        i++;
                    }
                    if (dup) {
                        tokens.add(Token.redir(new Redir(RedirKind.DUP, fd, false,
                                (fd == 1 ? "" : String.valueOf(fd)) + ">&")));
                    } else {
                        tokens.add(Token.redir(new Redir(append ? RedirKind.APPEND : RedirKind.OUT,
                                fd, false,
                                (fd == 1 ? "" : String.valueOf(fd)) + (append ? ">>" : ">"))));
                    }
                    pendingRedirTarget = true;
                    continue;
                }
                if (isWhitespace(c)) {
                    flushWord();
                    i++;
                    continue;
                }
                word.addLiteral(String.valueOf(c), false);
                inWord = true;
                i++;
            }
            flushWord();
            return tokens;
        }

        private int expandDollar(int start, boolean quotedContext) {
            int n = script.length();
            int p = start + 1;
            if (p >= n) {
                word.addLiteral("$", quotedContext);
                return p;
            }
            char c = script.charAt(p);
            if (c == '{') {
                int end = script.indexOf('}', p + 1);
                if (end < 0) {
                    word.addLiteral("${", quotedContext);
                    return p + 1;
                }
                String body = script.substring(p + 1, end);
                if ("?".equals(body)) {
                    word.addVar("?");
                } else if (isValidName(body)) {
                    word.addVar(body);
                } else {
                    word.addLiteral("${" + body + "}", quotedContext);
                }
                return end + 1;
            }
            if (c == '?') {
                word.addVar("?");
                return p + 1;
            }
            if (isNameStart(c)) {
                int j = p + 1;
                while (j < n && isNamePart(script.charAt(j))) j++;
                word.addVar(script.substring(p, j));
                return j;
            }
            word.addLiteral("$", quotedContext);
            return p;
        }

        /** Resolve an operator's fd prefix / flush a completed target word. */
        private int prepareRedirect(int defaultFd) {
            if (pendingRedirTarget) {
                if (inWord) flushWord();
                return defaultFd;
            }
            if (inWord) {
                if (wordIsDigits()) {
                    int fd;
                    try {
                        fd = Integer.parseInt(word.parts.get(0).text);
                    } catch (NumberFormatException e) {
                        fd = defaultFd;
                    }
                    resetWord();
                    return fd;
                }
                flushWord();
            }
            return defaultFd;
        }

        private boolean wordIsDigits() {
            if (word.parts.size() != 1) return false;
            Part part = word.parts.get(0);
            if (part.variable || part.quoted || part.text.isEmpty()) return false;
            for (int k = 0; k < part.text.length(); k++) {
                char ch = part.text.charAt(k);
                if (ch < '0' || ch > '9') return false;
            }
            return true;
        }

        private void resetWord() {
            word = new Word();
            inWord = false;
        }

        private void flushWord() {
            if (!inWord) return;
            tokens.add(Token.word(word));
            word = new Word();
            inWord = false;
            pendingRedirTarget = false;
        }
    }

    private List<Token> lex(String script) throws ParseException {
        return new Lexer(script).lex();
    }

    // ------------------------------------------------------------------
    // Parser
    // ------------------------------------------------------------------

    private static final class Script {
        final List<Item> items = new ArrayList<Item>();
    }

    private static final class Item {
        final AndOr andOr;
        final boolean background;

        Item(AndOr andOr, boolean background) {
            this.andOr = andOr;
            this.background = background;
        }
    }

    private static final class AndOr {
        final List<Pipeline> pipelines = new ArrayList<Pipeline>();
        final List<TokType> ops = new ArrayList<TokType>();
    }

    private static final class Pipeline {
        final List<SimpleCommand> commands = new ArrayList<SimpleCommand>();
    }

    private static final class SimpleCommand {
        final List<Word> words = new ArrayList<Word>();
        final List<Redir> redirs = new ArrayList<Redir>();
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int pos;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Script parse() throws ParseException {
            Script script = new Script();
            skipSeparators();
            while (pos < tokens.size()) {
                AndOr andOr = parseAndOr();
                if (andOr == null) {
                    throw new ParseException("syntax error near '"
                            + describe(peek()) + "'");
                }
                boolean background = false;
                if (peekType() == TokType.AMP) {
                    pos++;
                    background = true;
                }
                script.items.add(new Item(andOr, background));
                if (pos >= tokens.size()) break;
                if (background) {
                    // '&' terminates the command just like ';', so the next
                    // word (if any) starts a new command without a separator.
                    if (peekType() == TokType.SEMI || peekType() == TokType.NEWLINE) {
                        skipSeparators();
                    }
                    continue;
                }
                TokType type = peekType();
                if (type == TokType.SEMI || type == TokType.NEWLINE) {
                    skipSeparators();
                    continue;
                }
                throw new ParseException("syntax error near '" + describe(peek()) + "'");
            }
            return script;
        }

        private void skipSeparators() {
            while (pos < tokens.size()
                    && (tokens.get(pos).type == TokType.SEMI
                    || tokens.get(pos).type == TokType.NEWLINE)) {
                pos++;
            }
        }

        private AndOr parseAndOr() throws ParseException {
            Pipeline first = parsePipeline();
            if (first == null) return null;
            AndOr andOr = new AndOr();
            andOr.pipelines.add(first);
            while (pos < tokens.size()
                    && (tokens.get(pos).type == TokType.AND_IF
                    || tokens.get(pos).type == TokType.OR_IF)) {
                TokType op = tokens.get(pos++).type;
                while (pos < tokens.size() && tokens.get(pos).type == TokType.NEWLINE) pos++;
                if (pos >= tokens.size()) {
                    throw new ParseException("missing command after "
                            + (op == TokType.AND_IF ? "&&" : "||"));
                }
                Pipeline next = parsePipeline();
                if (next == null) {
                    throw new ParseException("missing command after "
                            + (op == TokType.AND_IF ? "&&" : "||"));
                }
                andOr.ops.add(op);
                andOr.pipelines.add(next);
            }
            return andOr;
        }

        private Pipeline parsePipeline() throws ParseException {
            SimpleCommand first = parseSimpleCommand();
            if (first == null) return null;
            Pipeline pipeline = new Pipeline();
            pipeline.commands.add(first);
            while (pos < tokens.size() && tokens.get(pos).type == TokType.PIPE) {
                pos++;
                while (pos < tokens.size() && tokens.get(pos).type == TokType.NEWLINE) pos++;
                if (pos >= tokens.size()) throw new ParseException("missing command after |");
                SimpleCommand next = parseSimpleCommand();
                if (next == null) throw new ParseException("missing command after |");
                pipeline.commands.add(next);
            }
            return pipeline;
        }

        private SimpleCommand parseSimpleCommand() throws ParseException {
            SimpleCommand command = new SimpleCommand();
            while (pos < tokens.size()) {
                Token token = tokens.get(pos);
                if (token.type == TokType.WORD) {
                    pos++;
                    command.words.add(token.word);
                    continue;
                }
                if (token.type == TokType.REDIR) {
                    pos++;
                    Redir redir = token.redir;
                    if (pos >= tokens.size()) {
                        throw new ParseException("missing redirection target for "
                                + redir.op);
                    }
                    Token target = tokens.get(pos);
                    if (target.type != TokType.WORD) {
                        throw new ParseException("missing redirection target for "
                                + redir.op);
                    }
                    pos++;
                    redir.target = target.word;
                    command.redirs.add(redir);
                    continue;
                }
                break;
            }
            if (command.words.isEmpty() && command.redirs.isEmpty()) return null;
            return command;
        }

        private TokType peekType() {
            return pos < tokens.size() ? tokens.get(pos).type : null;
        }

        private Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        private static String describe(Token token) {
            if (token == null) return "end of input";
            if (token.type == TokType.REDIR) return token.redir.op;
            switch (token.type) {
                case SEMI: return ";";
                case NEWLINE: return "newline";
                case AND_IF: return "&&";
                case OR_IF: return "||";
                case PIPE: return "|";
                case AMP: return "&";
                default: return "word";
            }
        }
    }

    private Script parse(List<Token> tokens) throws ParseException {
        return new Parser(tokens).parse();
    }

    // ------------------------------------------------------------------
    // Execution
    // ------------------------------------------------------------------

    private int executeScript(String pkg, Script script, InputStream processIn,
                              Sink topOut, Sink topErr, Session session) {
        boolean backgroundRejected = false;
        for (Item item : script.items) {
            if (session.exitRequested) break;
            if (Thread.currentThread().isInterrupted()) break;
            if (item.background) {
                topErr.write(utf8("sh: background execution ('&') is not supported\n"));
                topErr.flush();
                session.lastExit = 2;
                backgroundRejected = true;
                continue;
            }
            executeAndOr(pkg, item.andOr, processIn, topOut, topErr, session);
            if (session.exitRequested) break;
            if (Thread.currentThread().isInterrupted()) break;
        }
        if (session.exitRequested) return session.exitCode;
        if (backgroundRejected) {
            session.lastExit = 2;
            return 2;
        }
        return session.lastExit;
    }

    private int executeAndOr(String pkg, AndOr andOr, InputStream processIn,
                             Sink topOut, Sink topErr, Session session) {
        int status = executePipeline(pkg, andOr.pipelines.get(0), processIn,
                topOut, topErr, session);
        session.lastExit = status;
        if (session.exitRequested) return session.exitCode;
        for (int i = 0; i < andOr.ops.size(); i++) {
            TokType op = andOr.ops.get(i);
            boolean run = op == TokType.AND_IF ? status == 0 : status != 0;
            if (!run) continue;
            status = executePipeline(pkg, andOr.pipelines.get(i + 1), processIn,
                    topOut, topErr, session);
            session.lastExit = status;
            if (session.exitRequested) return session.exitCode;
        }
        return status;
    }

    private int executePipeline(String pkg, Pipeline pipeline, InputStream processIn,
                                Sink topOut, Sink topErr, Session session) {
        byte[] pipeBytes = null;
        int status = 0;
        int count = pipeline.commands.size();
        for (int stage = 0; stage < count; stage++) {
            boolean last = stage == count - 1;
            ByteArrayOutputStream stageBuffer = last ? null : new ByteArrayOutputStream();
            Sink defaultOut = last ? topOut : new StreamSink(stageBuffer);
            byte[] stageInBytes = stage == 0 ? null : pipeBytes;
            InputStream stageInStream = stage == 0 ? processIn : null;
            status = executeSimple(pkg, pipeline.commands.get(stage),
                    stageInBytes, stageInStream, defaultOut, topErr, session);
            if (session.exitRequested) return session.exitCode;
            if (Thread.currentThread().isInterrupted()) break;
            if (!last) {
                pipeBytes = stageBuffer != null ? stageBuffer.toByteArray() : new byte[0];
            }
        }
        return status;
    }

    private static final class Assignment {
        final String name;
        final String value;

        Assignment(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    private static final class RedirState {
        Sink out;
        Sink err;
        byte[] inBytes;
        InputStream inStream;
        final List<Sink> owned = new ArrayList<Sink>();

        RedirState(Sink out, Sink err, byte[] inBytes, InputStream inStream) {
            this.out = out;
            this.err = err;
            this.inBytes = inBytes;
            this.inStream = inStream;
        }

        void closeOwned() {
            for (Sink sink : owned) sink.close();
            owned.clear();
        }
    }

    private int executeSimple(String pkg, SimpleCommand command, byte[] defaultInBytes,
                              InputStream defaultInStream, Sink defaultOut, Sink defaultErr,
                              Session session) {
        List<Assignment> assignments = new ArrayList<Assignment>();
        int index = 0;
        while (index < command.words.size()) {
            Word word = command.words.get(index);
            if (!word.isAssignment()) break;
            assignments.add(new Assignment(word.assignmentName(),
                    word.assignmentValue(session)));
            index++;
        }

        List<String> argvList = new ArrayList<String>();
        for (int i = index; i < command.words.size(); i++) {
            Word word = command.words.get(i);
            String value = word.expand(session);
            if (!word.quoted && value.isEmpty()) continue;
            argvList.add(value);
        }

        RedirState state = new RedirState(defaultOut, defaultErr,
                defaultInBytes, defaultInStream);
        String redirError = applyRedirections(pkg, command.redirs, session, state);
        if (redirError != null) {
            defaultErr.write(utf8(redirError));
            defaultErr.flush();
            state.closeOwned();
            session.lastExit = 1;
            return 1;
        }

        if (argvList.isEmpty()) {
            // Bare assignments and/or redirection-only command.
            for (Assignment assignment : assignments) {
                session.variables.put(assignment.name, assignment.value);
            }
            state.closeOwned();
            session.lastExit = 0;
            return 0;
        }

        Map<String, String> commandEnv = new LinkedHashMap<String, String>();
        for (String key : session.exported) {
            String value = session.variables.get(key);
            if (value != null) commandEnv.put(key, value);
        }
        for (Assignment assignment : assignments) {
            commandEnv.put(assignment.name, assignment.value);
        }

        String commandName = argvList.get(0);
        String[] argv = argvList.toArray(new String[0]);
        String[] args = argv.length > 1
                ? Arrays.copyOfRange(argv, 1, argv.length) : new String[0];
        if (isShellName(commandName)) {
            PolicyEngine.Decision decision = shell.decide(pkg, Capability.SHELL_COMMANDS,
                    Compat.join(" ", argv));
            int status;
            if (decision == PolicyEngine.Decision.DENY) {
                state.err.write(utf8("Permission denied: " + Compat.join(" ", argv) + "\n"));
                state.err.flush();
                status = 1;
            } else if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
                state.err.write(utf8("Confirmation required: " + Compat.join(" ", argv)
                        + "\n"));
                state.err.flush();
                status = 1;
            } else {
                status = runNestedShell(pkg, args, session, commandEnv, state);
            }
            state.closeOwned();
            if ((state.out.failed() || state.err.failed()) && status == 0) status = 1;
            session.lastExit = status;
            return status;
        }
        ShellCommandHandler.ShellResult result;
        if (isBuiltin(commandName)) {
            PolicyEngine.Decision decision = shell.decide(pkg, Capability.SHELL_COMMANDS,
                    Compat.join(" ", argv));
            if (decision == PolicyEngine.Decision.DENY) {
                result = ShellCommandHandler.ShellResult.error(
                        "Permission denied: " + Compat.join(" ", argv) + "\n");
            } else if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
                result = ShellCommandHandler.ShellResult.error(
                        "Confirmation required: " + Compat.join(" ", argv) + "\n");
            } else {
                result = executeBuiltin(pkg, commandName, args, session, commandEnv);
            }
        } else {
            result = shell.executeSimpleCommand(pkg, argv, state.inBytes,
                    state.inStream, session.cwd, commandEnv);
        }
        if (result == null) {
            result = new ShellCommandHandler.ShellResult(127, "",
                    "Unsupported in VirtualShizuku yet: " + commandName + "\n");
        }
        state.out.write(result.stdoutBytes);
        state.out.flush();
        state.err.write(result.stderrBytes);
        state.err.flush();
        state.closeOwned();
        int status = result.exitCode;
        if ((state.out.failed() || state.err.failed()) && status == 0) status = 1;
        session.lastExit = session.exitRequested ? session.exitCode : status;
        return status;
    }

    private static boolean isShellName(String name) {
        return "sh".equals(name) || (name != null && name.endsWith("/sh"));
    }

    /**
     * Run a nested {@code sh} invocation with its own session state, sharing
     * the outer command's resolved redirection sinks and stdin. Supports
     * {@code sh -c "<script>"} and {@code sh} reading a script from stdin.
     */
    private int runNestedShell(String pkg, String[] args, Session session,
                               Map<String, String> commandEnv, RedirState state) {
        String script;
        InputStream nestedIn;
        if (args.length >= 2 && "-c".equals(args[0])) {
            script = args[1] != null ? args[1] : "";
            nestedIn = inputStreamFor(state);
        } else if (args.length == 0) {
            try {
                byte[] scriptBytes;
                if (state.inBytes != null) {
                    scriptBytes = state.inBytes;
                } else if (state.inStream != null) {
                    scriptBytes = readAll(state.inStream);
                } else {
                    scriptBytes = new byte[0];
                }
                script = new String(scriptBytes, StandardCharsets.UTF_8);
                nestedIn = new ByteArrayInputStream(new byte[0]);
            } catch (IOException e) {
                state.err.write(utf8("sh: cannot read stdin: " + e.getMessage() + "\n"));
                state.err.flush();
                return 1;
            }
        } else if (args.length == 1 && "-c".equals(args[0])) {
            state.err.write(utf8("sh: -c requires an argument\n"));
            state.err.flush();
            return 2;
        } else {
            state.err.write(utf8("sh: unsupported arguments in the virtual shell\n"));
            state.err.flush();
            return 2;
        }
        Session child = new Session(session.cwd, commandEnv);
        SinkOutputStream nestedOut = new SinkOutputStream(state.out);
        SinkOutputStream nestedErr = new SinkOutputStream(state.err);
        return run(pkg, script, nestedIn, nestedOut, nestedErr, child);
    }

    private static InputStream inputStreamFor(RedirState state) {
        if (state.inBytes != null) return new ByteArrayInputStream(state.inBytes);
        return state.inStream;
    }

    private String applyRedirections(String pkg, List<Redir> redirs, Session session,
                                     RedirState state) {
        for (Redir redir : redirs) {
            String target = redir.target != null ? redir.target.expand(session) : "";
            if (redir.kind == RedirKind.DUP) {
                if (target.isEmpty()) {
                    return "sh: " + redir.op + ": ambiguous redirect\n";
                }
                if ("-".equals(target)) {
                    Sink nullSink = new NullSink();
                    if (redir.fd == 1) state.out = nullSink;
                    else if (redir.fd == 2) state.err = nullSink;
                    else return "sh: " + redir.op + ": unsupported file descriptor "
                                + redir.fd + "\n";
                    continue;
                }
                int targetFd;
                try {
                    targetFd = Integer.parseInt(target);
                } catch (NumberFormatException e) {
                    return "sh: " + redir.op + target + ": bad file descriptor\n";
                }
                if (redir.fd == 1 && targetFd == 2) {
                    state.out = state.err;
                } else if (redir.fd == 2 && targetFd == 1) {
                    state.err = state.out;
                } else if (redir.fd == targetFd) {
                    // no-op
                } else {
                    return "sh: " + redir.op + target + ": unsupported file descriptor\n";
                }
                continue;
            }
            if (redir.kind == RedirKind.IN) {
                if (redir.fd != 0) {
                    return "sh: " + redir.op + ": unsupported file descriptor "
                            + redir.fd + "\n";
                }
                if (target.isEmpty()) return "sh: " + redir.op + ": ambiguous redirect\n";
                String abs = ShellPaths.resolve(session.cwd, target);
                if ("/dev/null".equals(abs)) {
                    state.inBytes = new byte[0];
                    state.inStream = null;
                    continue;
                }
                PolicyEngine.Decision decision = shell.decide(pkg, Capability.FILE_ACCESS,
                        redir.op + " " + target);
                if (decision != PolicyEngine.Decision.ALLOW) {
                    return policyError(decision, redir.op + " " + target);
                }
                File file = shell.services().files.resolve(pkg, target, session.cwd);
                if (file == null) {
                    return "sh: " + target + ": Permission denied\n";
                }
                if (!file.exists()) {
                    return "sh: " + target + ": No such file or directory\n";
                }
                if (file.isDirectory()) {
                    return "sh: " + target + ": Is a directory\n";
                }
                try {
                    state.inBytes = readAll(file);
                    state.inStream = null;
                } catch (IOException e) {
                    return "sh: " + target + ": cannot read input: " + e.getMessage() + "\n";
                }
                continue;
            }
            // OUT or APPEND
            if (target.isEmpty()) return "sh: " + redir.op + ": ambiguous redirect\n";
            if (!redir.both && redir.fd != 1 && redir.fd != 2) {
                return "sh: " + redir.op + ": unsupported file descriptor "
                        + redir.fd + "\n";
            }
            String abs = ShellPaths.resolve(session.cwd, target);
            if ("/dev/null".equals(abs)) {
                Sink nullSink = new NullSink();
                if (redir.both) {
                    state.out = nullSink;
                    state.err = nullSink;
                } else if (redir.fd == 1) {
                    state.out = nullSink;
                } else {
                    state.err = nullSink;
                }
                continue;
            }
            PolicyEngine.Decision decision = shell.decide(pkg, Capability.FILE_ACCESS,
                    redir.op + " " + target);
            if (decision != PolicyEngine.Decision.ALLOW) {
                return policyError(decision, redir.op + " " + target);
            }
            File file = shell.services().files.resolve(pkg, target, session.cwd);
            if (file == null) {
                return "sh: " + target + ": Permission denied\n";
            }
            if (file.isDirectory()) {
                return "sh: " + target + ": Is a directory\n";
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                return "sh: " + target + ": No such file or directory\n";
            }
            FileSink sink;
            try {
                sink = new FileSink(file, redir.kind == RedirKind.APPEND);
            } catch (IOException e) {
                return "sh: " + target + ": cannot open: " + e.getMessage() + "\n";
            }
            state.owned.add(sink);
            if (redir.both) {
                state.out = sink;
                state.err = sink;
            } else if (redir.fd == 1) {
                state.out = sink;
            } else {
                state.err = sink;
            }
        }
        return null;
    }

    private static String policyError(PolicyEngine.Decision decision, String detail) {
        if (decision == PolicyEngine.Decision.CONFIRM_WITH_USER) {
            return "Confirmation required: " + detail + "\n";
        }
        return "Permission denied: " + detail + "\n";
    }

    private static byte[] readAll(File file) throws IOException {
        FileInputStream in = new FileInputStream(file);
        try {
            return readAll(in);
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n > 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // Builtins
    // ------------------------------------------------------------------

    private static boolean isBuiltin(String name) {
        if (name == null) return false;
        return "cd".equals(name) || "pwd".equals(name) || "exit".equals(name)
                || "echo".equals(name) || "true".equals(name) || "false".equals(name)
                || ":".equals(name) || "export".equals(name) || "unset".equals(name)
                || "env".equals(name) || "set".equals(name);
    }

    private ShellCommandHandler.ShellResult executeBuiltin(String pkg, String name,
                                                           String[] args, Session session,
                                                           Map<String, String> commandEnv) {
        if ("echo".equals(name)) return builtinEcho(args);
        if ("pwd".equals(name)) return ShellCommandHandler.ShellResult.ok(session.cwd + "\n");
        if ("cd".equals(name)) return builtinCd(pkg, args, session);
        if ("exit".equals(name)) return builtinExit(args, session);
        if ("true".equals(name) || ":".equals(name)) {
            return ShellCommandHandler.ShellResult.ok("");
        }
        if ("false".equals(name)) {
            return new ShellCommandHandler.ShellResult(1, "", "");
        }
        if ("export".equals(name)) return builtinExport(args, session);
        if ("unset".equals(name)) return builtinUnset(args, session);
        if ("env".equals(name)) return builtinEnv(session, commandEnv);
        if ("set".equals(name)) return builtinSet(args, session);
        return ShellCommandHandler.ShellResult.error("Unknown builtin: " + name + "\n");
    }

    private static ShellCommandHandler.ShellResult builtinEcho(String[] args) {
        boolean newline = true;
        boolean escapes = false;
        int i = 0;
        while (i < args.length) {
            String arg = args[i];
            if ("--".equals(arg)) {
                i++;
                break;
            }
            if (arg == null || arg.length() < 2 || arg.charAt(0) != '-') break;
            boolean valid = true;
            boolean n = false;
            boolean e = false;
            boolean bigE = false;
            for (int k = 1; k < arg.length(); k++) {
                char ch = arg.charAt(k);
                if (ch == 'n') n = true;
                else if (ch == 'e') e = true;
                else if (ch == 'E') bigE = true;
                else { valid = false; break; }
            }
            if (!valid) break;
            if (n) newline = false;
            if (e) escapes = true;
            if (bigE) escapes = false;
            i++;
        }
        StringBuilder raw = new StringBuilder();
        for (int k = i; k < args.length; k++) {
            if (k > i) raw.append(' ');
            raw.append(args[k] != null ? args[k] : "");
        }
        String text;
        if (escapes) {
            StringBuilder out = new StringBuilder();
            String s = raw.toString();
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (c == '\\' && k + 1 < s.length()) {
                    char next = s.charAt(++k);
                    switch (next) {
                        case 'n': out.append('\n'); break;
                        case 't': out.append('\t'); break;
                        case 'r': out.append('\r'); break;
                        case '\\': out.append('\\'); break;
                        case 'c': newline = false; k = s.length(); break;
                        default: out.append('\\').append(next); break;
                    }
                } else {
                    out.append(c);
                }
            }
            text = out.toString();
        } else {
            text = raw.toString();
        }
        if (newline) text = text + "\n";
        return ShellCommandHandler.ShellResult.ok(text);
    }

    private ShellCommandHandler.ShellResult builtinCd(String pkg, String[] args,
                                                      Session session) {
        String target = null;
        int i = 0;
        while (i < args.length) {
            String arg = args[i];
            if ("-L".equals(arg) || "-P".equals(arg)) {
                i++;
                continue;
            }
            if ("--".equals(arg)) {
                i++;
                if (i < args.length) target = args[i];
                break;
            }
            if ("-".equals(arg)) {
                return ShellCommandHandler.ShellResult.error("cd: OLDPWD not set\n");
            }
            target = arg;
            break;
        }
        if (target == null) {
            target = session.variables.get("HOME");
            if (target == null || target.isEmpty()) {
                return ShellCommandHandler.ShellResult.error("cd: HOME not set\n");
            }
        }
        if (target.isEmpty()) {
            return ShellCommandHandler.ShellResult.error(
                    "cd: " + target + ": No such file or directory\n");
        }
        PolicyEngine.Decision fileDecision = shell.decide(pkg, Capability.FILE_ACCESS,
                "cd " + target);
        if (fileDecision != PolicyEngine.Decision.ALLOW) {
            return ShellCommandHandler.ShellResult.error(
                    policyError(fileDecision, "cd " + target));
        }
        String abs = ShellPaths.resolve(session.cwd, target);
        File dir = shell.services().files.resolve(pkg, target, session.cwd);
        if (dir == null) {
            String real = shell.container().resolveShellPath(pkg, abs);
            if (real != null && !real.isEmpty()
                    && !shell.container().isFileCommandAllowed(pkg, real)) {
                return ShellCommandHandler.ShellResult.error(
                        "cd: " + target + ": Permission denied\n");
            }
            return ShellCommandHandler.ShellResult.error(
                    "cd: " + target + ": No such file or directory\n");
        }
        if (!dir.exists()) {
            return ShellCommandHandler.ShellResult.error(
                    "cd: " + target + ": No such file or directory\n");
        }
        if (!dir.isDirectory()) {
            return ShellCommandHandler.ShellResult.error(
                    "cd: " + target + ": Not a directory\n");
        }
        session.cwd = abs;
        return ShellCommandHandler.ShellResult.ok("");
    }

    private static ShellCommandHandler.ShellResult builtinExit(String[] args, Session session) {
        int code;
        if (args.length == 0) {
            code = session.lastExit;
        } else {
            try {
                long value = Long.parseLong(args[0]);
                code = (int) (((value % 256) + 256) % 256);
            } catch (NumberFormatException e) {
                session.exitRequested = true;
                session.exitCode = 2;
                return ShellCommandHandler.ShellResult.error(
                        "exit: Illegal number: " + args[0] + "\n");
            }
        }
        session.exitRequested = true;
        session.exitCode = code;
        return ShellCommandHandler.ShellResult.ok("");
    }

    private static ShellCommandHandler.ShellResult builtinExport(String[] args,
                                                                 Session session) {
        if (args.length == 0) {
            StringBuilder out = new StringBuilder();
            for (String key : new TreeSet<String>(session.exported)) {
                String value = session.variables.get(key);
                if (value != null) {
                    out.append("export ").append(key).append("=").append(value).append("\n");
                }
            }
            return ShellCommandHandler.ShellResult.ok(out.toString());
        }
        for (String arg : args) {
            if (arg == null) continue;
            if ("-p".equals(arg)) continue;
            int eq = arg.indexOf('=');
            if (eq >= 0) {
                String name = arg.substring(0, eq);
                if (!isValidName(name)) {
                    return ShellCommandHandler.ShellResult.error(
                            "export: " + arg + ": bad variable name\n");
                }
                session.variables.put(name, arg.substring(eq + 1));
                session.exported.add(name);
            } else {
                if (!isValidName(arg)) {
                    return ShellCommandHandler.ShellResult.error(
                            "export: " + arg + ": bad variable name\n");
                }
                session.exported.add(arg);
            }
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private static ShellCommandHandler.ShellResult builtinUnset(String[] args,
                                                                Session session) {
        for (String arg : args) {
            if (arg == null || arg.isEmpty()) continue;
            if (arg.length() > 1 && arg.charAt(0) == '-'
                    && !"-v".equals(arg) && !"-f".equals(arg)) {
                continue;
            }
            if ("-v".equals(arg) || "-f".equals(arg)) continue;
            if (!isValidName(arg)) {
                return ShellCommandHandler.ShellResult.error(
                        "unset: " + arg + ": bad variable name\n");
            }
            session.variables.remove(arg);
            session.exported.remove(arg);
        }
        return ShellCommandHandler.ShellResult.ok("");
    }

    private static ShellCommandHandler.ShellResult builtinEnv(Session session,
                                                              Map<String, String> commandEnv) {
        StringBuilder out = new StringBuilder();
        for (String key : new TreeSet<String>(commandEnv.keySet())) {
            out.append(key).append('=').append(commandEnv.get(key)).append('\n');
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    private static ShellCommandHandler.ShellResult builtinSet(String[] args, Session session) {
        if (args.length > 0) {
            // Option handling is intentionally minimal; no shell options are
            // implemented yet.
            return ShellCommandHandler.ShellResult.ok("");
        }
        StringBuilder out = new StringBuilder();
        for (String key : new TreeSet<String>(session.variables.keySet())) {
            out.append(key).append('=').append(session.variables.get(key)).append('\n');
        }
        return ShellCommandHandler.ShellResult.ok(out.toString());
    }

    // ------------------------------------------------------------------
    // Output sinks
    // ------------------------------------------------------------------

    private interface Sink {
        void write(byte[] data);
        void flush();
        void close();
        boolean failed();
    }

    /** Adapter so a nested interpreter writes directly into resolved sinks. */
    private static final class SinkOutputStream extends OutputStream {
        private final Sink sink;

        SinkOutputStream(Sink sink) {
            this.sink = sink;
        }

        @Override public void write(int b) {
            sink.write(new byte[]{(byte) b});
        }

        @Override public void write(byte[] b, int off, int len) {
            if (b == null || len <= 0) return;
            if (off == 0 && len == b.length) {
                sink.write(b);
                return;
            }
            byte[] copy = new byte[len];
            System.arraycopy(b, off, copy, 0, len);
            sink.write(copy);
        }

        @Override public void flush() {
            sink.flush();
        }

        @Override public void close() {
            // The outer command owns and closes the sink.
        }
    }

    private static final class StreamSink implements Sink {
        private final OutputStream out;
        private boolean failed;

        StreamSink(OutputStream out) {
            this.out = out;
        }

        @Override public void write(byte[] data) {
            if (data == null || data.length == 0) return;
            try {
                out.write(data);
                out.flush();
            } catch (IOException e) {
                failed = true;
            }
        }

        @Override public void flush() {
            try {
                out.flush();
            } catch (IOException e) {
                failed = true;
            }
        }

        @Override public void close() {
            // Top-level streams are owned and closed by the caller.
        }

        @Override public boolean failed() {
            return failed;
        }
    }

    private static final class FileSink implements Sink {
        private final FileOutputStream out;
        private boolean failed;

        FileSink(File file, boolean append) throws IOException {
            this.out = new FileOutputStream(file, append);
        }

        @Override public void write(byte[] data) {
            if (data == null || data.length == 0) return;
            try {
                out.write(data);
                out.flush();
            } catch (IOException e) {
                failed = true;
            }
        }

        @Override public void flush() {
            try {
                out.flush();
            } catch (IOException e) {
                failed = true;
            }
        }

        @Override public void close() {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }

        @Override public boolean failed() {
            return failed;
        }
    }

    private static final class NullSink implements Sink {
        @Override public void write(byte[] data) {}
        @Override public void flush() {}
        @Override public void close() {}
        @Override public boolean failed() { return false; }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
