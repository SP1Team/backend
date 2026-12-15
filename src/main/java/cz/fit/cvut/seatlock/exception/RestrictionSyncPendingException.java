package cz.fit.cvut.seatlock.exception;

public class RestrictionSyncPendingException extends RuntimeException {
    public RestrictionSyncPendingException() { super("Account restrictions are synchronizing; try again shortly"); }
}
