package cz.fit.cvut.seatlock.dto;
import java.util.List;
public record WaitingListPage(List<WaitingListState> items,long totalElements,long totalPages,int page,int size) {}
