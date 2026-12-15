package cz.fit.cvut.seatlock.domain;

import cz.fit.cvut.seatlock.domain.enums.OrderHistorySection;

import cz.fit.cvut.seatlock.domain.enums.OrderStatus;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Order {

    @EqualsAndHashCode.Include
    private UUID id;

    private java.math.BigDecimal totalPrice;

    public String getTotalPriceExact() {
        return totalPrice == null ? null : totalPrice.toPlainString();
    }

    private OrderStatus status;

    private OrderHistorySection historySection;

    private Integer totalTicketCount;

    private Integer ownedTicketCount;

    private Integer transferredTicketCount;

    private LocalDateTime createdAt;

    private User user;

    private List<Ticket> tickets = new ArrayList<>();
}
