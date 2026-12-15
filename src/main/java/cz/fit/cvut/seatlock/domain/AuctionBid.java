package cz.fit.cvut.seatlock.domain;

import cz.fit.cvut.seatlock.domain.enums.AuctionBidType;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class AuctionBid {
    @EqualsAndHashCode.Include
    private UUID id;
    private Auction auction;
    private User user;
    private BigDecimal amount;
    private LocalDateTime placedAt;
    private AuctionBidType type;
}
