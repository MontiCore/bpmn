/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.interpreter.frames.MIFrame;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Where the state of one activity lies in the frame of a process instance: a slot that tells
 * whether the activity is running and a slot that counts its completed iterations.
 *
 * <p>The first slot holds a sequence number, 0 if the activity is not running. The numbers
 * reproduce the order of a set that keeps its elements in the order they were added: an activity
 * gets a new number when it starts and keeps it while it is running, also when it repeats. This
 * order decides in which order running activities are offered, cancelled and stored.
 *
 * <p>An instance hands out at most {@link Integer#MAX_VALUE} sequence numbers as long as its frame
 * lives, and an activity counts at most as many iterations. One more is an
 * {@link ArithmeticException}, cf. {@link IntSlot#increment}.
 */
public class ActivityPlace {
  
  protected final ASTWFActivity activity;
  
  protected final IntSlot running;
  
  protected final IntSlot iterations;
  
  /** The source of the sequence numbers of the instance. */
  protected final IntSlot counter;
  
  public ActivityPlace(final ASTWFActivity activity, final IntSlot running,
      final IntSlot iterations, final IntSlot counter) {
    this.activity = checkNotNull(activity);
    this.running = checkNotNull(running);
    this.iterations = checkNotNull(iterations);
    this.counter = checkNotNull(counter);
  }
  
  public ASTWFActivity getActivity() { return activity; }
  
  // ----------------------------------------------------------------- running
  
  public boolean isRunning(final MIFrame frame) {
    return running.get(frame) != 0;
  }
  
  /** @return the sequence number of the start of the activity, 0 if it is not running */
  public int getRunningSequence(final MIFrame frame) {
    return running.get(frame);
  }
  
  /** Marks the activity as running; an activity that is running already keeps its position. */
  public void addRunning(final MIFrame frame) {
    if (running.get(frame) == 0) {
      running.set(frame, counter.increment(frame));
    }
  }
  
  public void removeRunning(final MIFrame frame) {
    running.set(frame, 0);
  }
  
  // ------------------------------------------------------------------- loops
  
  public int getIterations(final MIFrame frame) {
    return iterations.get(frame);
  }
  
  public void setIterations(final MIFrame frame, final int value) {
    iterations.set(frame, value);
  }
  
  public void incIterations(final MIFrame frame) {
    iterations.increment(frame);
  }
  
  public void resetIterations(final MIFrame frame) {
    iterations.set(frame, 0);
  }
  
  /**
   * @param frame the frame of an instance
   * @param places the places to look at
   * @return the places of the activities that are running, in the order they started
   */
  public static List<ActivityPlace> running(final MIFrame frame, final ActivityPlace[] places) {
    final List<ActivityPlace> result = new ArrayList<>();
    for (ActivityPlace place : places) {
      if (place.isRunning(frame)) {
        result.add(place);
      }
    }
    result.sort(Comparator.comparingInt(place -> place.running.get(frame)));
    return result;
  }
  
}
