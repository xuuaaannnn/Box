package com.github.tvbox.osc.core.parser;

/** Exactly one immutable terminal value is produced for a ParserSession. */
public final class ParserTerminal<T> {
    public enum Status { SUCCEEDED, ERROR, TIMED_OUT, CANCELLED }

    private final String requestId;
    private final long configRevision;
    private final Status status;
    private final T value;
    private final String errorClass;
    private final long startedAtNanos;
    private final long endedAtNanos;
    private final String dropReason;

    ParserTerminal(String requestId, long configRevision, Status status, T value,
                   String errorClass, long startedAtNanos, long endedAtNanos, String dropReason) {
        this.requestId = requestId;
        this.configRevision = configRevision;
        this.status = status;
        this.value = value;
        this.errorClass = errorClass == null ? "" : errorClass;
        this.startedAtNanos = startedAtNanos;
        this.endedAtNanos = endedAtNanos;
        this.dropReason = dropReason == null ? "" : dropReason;
    }

    public String requestId() { return requestId; }
    public long configRevision() { return configRevision; }
    public Status status() { return status; }
    public T value() { return value; }
    public String errorClass() { return errorClass; }
    public long startedAtNanos() { return startedAtNanos; }
    public long endedAtNanos() { return endedAtNanos; }
    public String dropReason() { return dropReason; }
    public boolean isSuccess() { return status == Status.SUCCEEDED && value != null; }
}
