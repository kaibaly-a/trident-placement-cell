package com.trident.placement.service.bput;

/** A CGPA could not be calculated, so nothing may be saved. The message is written for the TPO and the student. */
public class BputException extends RuntimeException {

    private final boolean unavailable;

    private BputException(String message, boolean unavailable) {
        super(message);
        this.unavailable = unavailable;
    }

    /** The BPUT website has a problem: other students will fail as well. */
    static BputException unavailable() {
        return new BputException("The BPUT results website is not responding. Try again later.", true);
    }

    /** A problem with this student's data or results only. */
    public static BputException student(String message) {
        return new BputException(message, false);
    }

    public boolean isUnavailable() {
        return unavailable;
    }
}
