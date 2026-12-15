package cz.fit.cvut.seatlock.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import cz.fit.cvut.seatlock.domain.enums.AutoBidStatus;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Internal bidding configuration. Never use as a public participant response. */
@Getter
@Setter
@NoArgsConstructor
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class AutoBid {
    @EqualsAndHashCode.Include
    private UUID id;
    private Auction auction;
    private User user;
    @JsonIgnore
    private BigDecimal maximumAmount;
    private AutoBidStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
