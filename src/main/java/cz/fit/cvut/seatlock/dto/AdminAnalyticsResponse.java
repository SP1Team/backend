package cz.fit.cvut.seatlock.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record AdminAnalyticsResponse(Range range, Instant generatedAt, Instant trackingSince, String currency,
                                     Kpis kpis, Users users, Events events, Auctions auctions, Finance finance,
                                     List<TicketSales> ticketSales, List<Registrations> registrations, List<String> definitions) {
    public record Range(LocalDate from, LocalDate to, LocalDate previousFrom, LocalDate previousTo, String timezone) {}
    public record Metric(String value, String previousValue, String changePercent, String availability, String note) {}
    public record Kpis(Metric totalUsers, Metric ticketsSold, Metric activeAuctions, Metric commissionRevenue) {}
    public record Users(Metric total, Metric newRegistrations, Metric active, Metric blocked, long unknownRegistrationDates) {}
    public record Events(List<PopularEvent> popular, List<Ranking> categories, List<Ranking> cities,
                         Metric averageOccupancy, Metric soldOut, Metric waitingListDemand) {}
    public record PopularEvent(UUID id, String name, long primaryTickets, long secondarySales, long waitingSubscribers) {}
    public record Ranking(String name, long primaryTickets) {}
    public record Auctions(Metric total, Metric active, Metric completed, Metric unpaid, Metric noBids, Metric cancelled,
                           Metric buyNow, Metric averageBids, Metric averageSalePrice, Metric averageMarkupPercent,
                           Metric averageDurationHours, Metric successRate, List<AuctionStatusCount> statuses) {}
    public record AuctionStatusCount(String status, long count) {}
    public record Finance(Metric primaryTurnover, Metric secondaryTurnover, Metric buyNowTurnover,
                          Metric commissionRevenue, Metric sellerProceeds, Metric failedPayments, Metric confirmedPaymentIncidents) {}
    public record TicketSales(LocalDate date, long primary, long secondary) {}
    public record Registrations(LocalDate date, Long count, boolean complete) {}
}
