package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.Offer;
import cz.fit.cvut.seatlock.domain.Seat;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.TicketType;
import cz.fit.cvut.seatlock.repository.ActivityRepository;
import cz.fit.cvut.seatlock.repository.OfferRepository;
import cz.fit.cvut.seatlock.repository.OrderRepository;
import cz.fit.cvut.seatlock.repository.SeatRepository;
import cz.fit.cvut.seatlock.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeatMapAvailabilityTest {

    @Test
    void seatMapKeepsUnpricedSeatsAndReturnsPricesFromTheirOwnOffers() {
        var activities = mock(ActivityRepository.class);
        var seats = mock(SeatRepository.class);
        var offers = mock(OfferRepository.class);
        var service = new ActivityService(activities, null, null, null, seats, null, offers, null, null);

        var activity = new Activity();
        activity.setHallId(UUID.randomUUID());
        var activityId = UUID.randomUUID();
        var unpriced = seat(1);
        var firstOfferSeat = seat(2);
        var secondOfferSeat = seat(3);
        when(activities.findById(activityId)).thenReturn(Optional.of(activity));
        when(seats.findByHallId(activity.getHallId())).thenReturn(List.of(unpriced, firstOfferSeat, secondOfferSeat));
        when(offers.findByActivityId(activityId)).thenReturn(List.of(offer(firstOfferSeat, 32), offer(secondOfferSeat, 64)));

        var tickets = service.getSeatMap(activityId).rows().getFirst().tickets();

        assertThat(tickets).extracting(ticket -> ticket.seat()).containsExactly(1, 2, 3);
        assertThat(tickets).extracting(ticket -> ticket.price()).containsExactly(null, 32.0, 64.0);
    }

    @Test
    void checkoutRejectsUnpricedSeatsBeforeCreatingAnOrder() {
        var orders = mock(OrderRepository.class);
        var users = mock(UserRepository.class);
        var offers = mock(OfferRepository.class);
        var service = new OrderService(orders, users, null, offers, null, null);
        var userId = UUID.randomUUID();
        var activityId = UUID.randomUUID();
        when(users.findByIdForUpdate(userId)).thenReturn(Optional.of(new User()));
        when(offers.findByActivityId(activityId)).thenReturn(List.of());

        assertThatThrownBy(() -> service.checkout(userId, activityId, List.of(UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no longer on sale");
        verifyNoInteractions(orders);
    }

    private Seat seat(int number) {
        var seat = new Seat(1, number);
        seat.setId(UUID.randomUUID());
        return seat;
    }

    private Offer offer(Seat seat, double price) {
        var offer = new Offer();
        offer.setSeats(List.of(seat));
        offer.setType(TicketType.STANDARD);
        offer.setPrice(java.math.BigDecimal.valueOf(price));
        return offer;
    }
}
