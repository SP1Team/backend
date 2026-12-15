package cz.fit.cvut.seatlock.service;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.mockito.Mockito.*;
class WaitingListDeliveryTest {
 @Test void temporarySqlFailureKeepsCorrectEventUnacknowledgedAndRetryAcknowledgesAfterDelivery()throws Exception{
  var changes=mock(WaitingListChanges.class);var sockets=mock(SocketAvailabilityClient.class);
  var event=new SocketAvailabilityClient.Release("5-0",UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,"EXPIRED");
  when(changes.expired()).thenReturn(List.of());when(sockets.events()).thenReturn(List.of(event));
  doThrow(new IllegalStateException("Temporary SQL failure")).doNothing().when(changes).release(event);
  var job=new WaitingListJob(changes,sockets);job.run();verify(sockets,never()).acknowledge(any());job.run();
  var order=inOrder(changes,sockets);order.verify(changes).expired();order.verify(sockets).events();order.verify(changes).release(event);order.verify(changes).expired();order.verify(sockets).events();order.verify(changes).release(event);order.verify(sockets).acknowledge("5-0");
 }
}
