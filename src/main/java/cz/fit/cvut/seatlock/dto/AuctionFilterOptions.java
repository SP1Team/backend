package cz.fit.cvut.seatlock.dto;

import java.util.List;

/** Distinct options from all currently active or reserved auctions, before pagination. */
public record AuctionFilterOptions(List<String> cities, List<String> categories) {}
