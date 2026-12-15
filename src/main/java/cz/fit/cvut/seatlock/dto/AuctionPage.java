package cz.fit.cvut.seatlock.dto;

import java.util.List;

public record AuctionPage<T>(List<T> items, long total, int page, int size) {}
