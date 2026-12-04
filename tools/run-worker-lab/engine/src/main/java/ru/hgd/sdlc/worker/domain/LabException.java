package ru.hgd.sdlc.worker.domain;

public class LabException extends RuntimeException {
    private final int status;

    public LabException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }

    public static LabException conflict(String message) { return new LabException(409, message); }
    public static LabException unavailable(String message) { return new LabException(503, message); }
    public static LabException missing(String message) { return new LabException(404, message); }
}
