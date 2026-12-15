package cz.fit.cvut.seatlock.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class AuctionException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    public AuctionException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
}
