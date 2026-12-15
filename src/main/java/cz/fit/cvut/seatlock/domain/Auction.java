package cz.fit.cvut.seatlock.domain;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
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
public class Auction {
    @EqualsAndHashCode.Include
    private UUID id;
    private Ticket ticket;
    private User seller;
    private BigDecimal originalPrice;
    private BigDecimal startingPrice;
    private BigDecimal currentPrice;
    private BigDecimal maximumPrice;
    private BigDecimal minimumIncrement;
    private BigDecimal buyNowPrice;
    private LocalDateTime createdAt;
    private LocalDateTime endsAt;
    private User currentLeader;
    private User winner;
    private AuctionStatus status;
    private LocalDateTime paymentDeadline;
    private LocalDateTime completedAt;
}
