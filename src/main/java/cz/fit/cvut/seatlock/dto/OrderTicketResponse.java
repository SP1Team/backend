package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

public record OrderTicketResponse(
        UUID id,
        int seatNumber,
        int rowNumber,
        boolean transferred
) {
    public OrderTicketResponse(UUID id,int seatNumber,int rowNumber) { this(id,seatNumber,rowNumber,false); }
}
