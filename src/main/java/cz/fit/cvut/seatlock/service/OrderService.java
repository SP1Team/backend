package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.*;
import cz.fit.cvut.seatlock.domain.enums.OrderStatus;
import cz.fit.cvut.seatlock.domain.enums.TicketStatus;
import cz.fit.cvut.seatlock.dto.CheckoutResponse;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.dto.OrderSearchFilter;
import cz.fit.cvut.seatlock.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class OrderService {
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final TicketRepository ticketRepository;
    private final OfferRepository offerRepository;
    private final SeatRepository seatRepository;
    private final ActivityRepository activityRepository;

    public List<Order> getOrdersByUserId(UUID userId) {
        return orderRepository.findByUserId(userId);
    }

    public List<Order> getUpcomingOrdersByUserId(UUID userId) {
        return orderRepository.findUpcomingByUserId(userId);
    }

    public List<Order> getUpcomingOrdersByUserId(UUID userId, OrderSearchFilter filter) {
        return orderRepository.findUpcomingByUserId(userId, filter);
    }

    public List<Order> getPastOrdersByUserId(UUID userId) {
        return orderRepository.findPastByUserId(userId);
    }

    public List<Order> getPastOrdersByUserId(UUID userId, OrderSearchFilter filter) {
        return orderRepository.findPastByUserId(userId, filter);
    }

    public List<Ticket> getTicketsByOrderId(UUID orderId) {
        return ticketRepository.findByOrderId(orderId);
    }

    public OrderResponse getOrderById(UUID orderId) {
        return orderRepository.findByIdAsResponse(orderId)
                .orElseThrow(() -> new RuntimeException("Order not found"));
    }

    public OrderResponse getOrderByIdForUser(UUID orderId, UUID userId) {
        return orderRepository.findByIdAsResponseForUser(orderId, userId)
                .orElseThrow(() -> new RuntimeException("Order not found"));
    }

    @Transactional
    public CheckoutResponse checkout(UUID userId, UUID activityId, List<UUID> seatIds) {
        if (seatIds == null || seatIds.isEmpty()) {
            throw new RuntimeException("No seats selected for checkout");
        }

        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (user.getAccountStatus() == cz.fit.cvut.seatlock.domain.enums.AccountStatus.BANNED)
            throw new cz.fit.cvut.seatlock.exception.AccountBannedException();
        if (user.getRestrictionSyncedVersion() < user.getRestrictionVersion())
            throw new cz.fit.cvut.seatlock.exception.RestrictionSyncPendingException();

        if (activityRepository != null) activityRepository.lockForSale(activityId);
        List<Offer> offers = offerRepository.findByActivityId(activityId);
        Map<UUID, Offer> offerBySeatId = OfferSeatIndex.create(offers);

        Order order = new Order();
        order.setUser(user);
        order.setStatus(OrderStatus.PAID);
        order.setCreatedAt(LocalDateTime.now(java.time.ZoneOffset.UTC));
        
        java.math.BigDecimal totalPrice = java.math.BigDecimal.ZERO;
        for (UUID seatId : seatIds) {
            Offer offer = offerBySeatId.get(seatId);
            if (offer == null) {
                throw new IllegalArgumentException(
                        "One or more selected seats are no longer on sale. Return to the seat map and choose other seats."
                );
            }
            totalPrice = totalPrice.add(offer.getPrice());
        }
        order.setTotalPrice(totalPrice);
        Order savedOrder = orderRepository.save(order);

        var existingStatuses = ticketRepository.findStatusesByActivityId(activityId);

        for (UUID seatId : seatIds) {
            if (existingStatuses.get(seatId) == TicketStatus.SOLD) {
                throw new RuntimeException("Seat " + seatId + " is already sold");
            }

            Seat seat = seatRepository.findById(seatId)
                    .orElseThrow(() -> new RuntimeException("Seat not found: " + seatId));

            Offer offer = offerBySeatId.get(seatId);
            
            Ticket ticket = new Ticket();
            ticket.setOrder(savedOrder);
            ticket.setSeat(seat);
            ticket.setOffer(offer);
            ticket.setStatus(TicketStatus.SOLD);
            ticket.setPurchasePrice(offer.getPrice());
            ticketRepository.save(ticket);
        }

        return new CheckoutResponse(activityId, seatIds);
    }
}
