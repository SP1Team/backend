package cz.fit.cvut.seatlock.exception;

import lombok.Getter;

@Getter
public class EventPricingException extends IllegalArgumentException {
    private final String code;

    public EventPricingException(String code, String message) {
        super(message);
        this.code = code;
    }
}
