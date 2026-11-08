package com.github.tvbox.osc.core.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable parser configuration published as one revision. */
public final class ParserConfigSnapshot {
    private final long revision;
    private final Map<String, Definition> definitions;
    private final Map<String, List<String>> configs;
    private final Set<ParserSession<?>> sessions = new HashSet<>();
    private boolean retired;

    public ParserConfigSnapshot(long revision, List<Definition> input) {
        if (input == null) throw new IllegalArgumentException("definitions == null");
        this.revision = revision;
        LinkedHashMap<String, Definition> definitionCopy = new LinkedHashMap<>();
        LinkedHashMap<String, List<String>> configCopy = new LinkedHashMap<>();
        for (Definition definition : input) {
            if (definition == null) continue;
            if (definitionCopy.put(definition.name, definition) != null) {
                throw new IllegalArgumentException("duplicate parser: " + definition.name);
            }
            for (String flag : definition.flags) {
                List<String> names = configCopy.get(flag);
                if (names == null) {
                    names = new ArrayList<>();
                    configCopy.put(flag, names);
                }
                names.add(definition.name);
            }
        }
        LinkedHashMap<String, List<String>> immutableConfigs = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : configCopy.entrySet()) {
            immutableConfigs.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<>(entry.getValue())));
        }
        this.definitions = Collections.unmodifiableMap(definitionCopy);
        this.configs = Collections.unmodifiableMap(immutableConfigs);
    }

    public long revision() {
        return revision;
    }

    public synchronized boolean isActive() {
        return !retired;
    }

    public Selection selection(String flag) {
        List<String> selected = configs.get(flag);
        LinkedHashMap<String, String> json = new LinkedHashMap<>();
        List<String> web = new ArrayList<>();
        if (selected == null || selected.isEmpty()) selected = new ArrayList<>(definitions.keySet());
        for (String name : selected) {
            Definition definition = definitions.get(name);
            if (definition == null) continue;
            if (definition.type == 1 && definition.mixedUrl.length() > 0) {
                json.put(definition.name, definition.mixedUrl);
            } else if (definition.type == 0 && definition.url.length() > 0) {
                web.add(definition.url);
            }
        }
        return new Selection(revision, json, web);
    }

    /** Exposed for reload tests and diagnostics; callers cannot mutate the snapshot. */
    public Map<String, List<String>> configs() {
        return configs;
    }

    synchronized boolean register(ParserSession<?> session) {
        if (retired) return false;
        sessions.add(session);
        return true;
    }

    synchronized void unregister(ParserSession<?> session) {
        sessions.remove(session);
    }

    public void retire() {
        List<ParserSession<?>> close;
        synchronized (this) {
            if (retired) return;
            retired = true;
            close = new ArrayList<>(sessions);
            sessions.clear();
        }
        for (ParserSession<?> session : close) session.close();
    }

    public static final class Definition {
        private final String name;
        private final int type;
        private final String url;
        private final String mixedUrl;
        private final List<String> flags;

        public Definition(String name, int type, String url, String mixedUrl, List<String> flags) {
            if (name == null || name.trim().length() == 0) throw new IllegalArgumentException("parser name empty");
            if (type != 0 && type != 1) throw new IllegalArgumentException("unsupported parser type");
            this.name = name;
            this.type = type;
            this.url = url == null ? "" : url;
            this.mixedUrl = mixedUrl == null ? "" : mixedUrl;
            this.flags = flags == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(flags));
        }
    }

    public static final class Selection {
        private final long revision;
        private final LinkedHashMap<String, String> jsonJx;
        private final List<String> webJx;

        private Selection(long revision, LinkedHashMap<String, String> jsonJx, List<String> webJx) {
            this.revision = revision;
            this.jsonJx = new LinkedHashMap<>(jsonJx);
            this.webJx = Collections.unmodifiableList(new ArrayList<>(webJx));
        }

        public long revision() {
            return revision;
        }

        public LinkedHashMap<String, String> jsonJx() {
            return new LinkedHashMap<>(jsonJx);
        }

        public List<String> webJx() {
            return webJx;
        }
    }
}
