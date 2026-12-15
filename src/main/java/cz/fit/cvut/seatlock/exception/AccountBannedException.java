package cz.fit.cvut.seatlock.exception;

import org.springframework.security.access.AccessDeniedException;

public class AccountBannedException extends AccessDeniedException {
    public AccountBannedException() { super("Account is banned"); }
}
