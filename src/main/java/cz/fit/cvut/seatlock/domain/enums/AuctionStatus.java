package cz.fit.cvut.seatlock.domain.enums;

public enum AuctionStatus {
    ACTIVE,
    AWAITING_PAYMENT,
    BUY_NOW_PENDING,
    COMPLETED,
    EXPIRED,
    CANCELLED,
    PAYMENT_EXPIRED;

    public boolean locksTicket() {
        return this == ACTIVE || this == AWAITING_PAYMENT || this == BUY_NOW_PENDING;
    }
}
