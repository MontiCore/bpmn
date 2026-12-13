/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.interpreter.frames.MIFrame;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Where the state of one event lies in the frame of a process instance: a slot that tells whether
 * the event holds a token and waits for its trigger.
 *
 * <p>The slot holds a sequence number, 0 if the event is not waiting. The numbers reproduce the
 * order of a set that keeps its elements in the order they were added. This order decides in which
 * order waiting events are offered, disarmed and stored.
 *
 * <p>An instance hands out at most {@link Integer#MAX_VALUE} sequence numbers as long as its frame
 * lives. One more is an {@link ArithmeticException}, cf. {@link IntSlot#increment}.
 */
public class EventPlace {
  
  protected final ASTWFEvent event;
  
  protected final IntSlot waiting;
  
  /** The source of the sequence numbers of the instance. */
  protected final IntSlot counter;
  
  public EventPlace(final ASTWFEvent event, final IntSlot waiting, final IntSlot counter) {
    this.event = checkNotNull(event);
    this.waiting = checkNotNull(waiting);
    this.counter = checkNotNull(counter);
  }
  
  public ASTWFEvent getEvent() { return event; }
  
  public boolean isWaiting(final MIFrame frame) {
    return waiting.get(frame) != 0;
  }
  
  /** Marks the event as waiting; an event that is waiting already keeps its position. */
  public void addWaiting(final MIFrame frame) {
    if (waiting.get(frame) == 0) {
      waiting.set(frame, counter.increment(frame));
    }
  }
  
  public void removeWaiting(final MIFrame frame) {
    waiting.set(frame, 0);
  }
  
  /**
   * @param frame the frame of an instance
   * @param places the places to look at
   * @return the places of the events that are waiting, in the order they began to wait
   */
  public static List<EventPlace> waiting(final MIFrame frame, final EventPlace[] places) {
    final List<EventPlace> result = new ArrayList<>();
    for (EventPlace place : places) {
      if (place.isWaiting(frame)) {
        result.add(place);
      }
    }
    result.sort(Comparator.comparingInt(place -> place.waiting.get(frame)));
    return result;
  }
  
}
