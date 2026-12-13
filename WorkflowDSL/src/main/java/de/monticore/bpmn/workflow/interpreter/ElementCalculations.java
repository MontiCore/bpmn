/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.interpreter.calculations.MICalculationBoolean;
import de.monticore.interpreter.calculations.MICalculationVoid;

/**
 * The calculations of one flow node of a process.
 *
 * <p>A node has one calculation in the sense of the interpreter framework, the one its
 * {@code traverse} method puts: the signal of the environment for an activity or an event, the
 * firing for a gateway. The token game needs more of a node: whether it may fire, firing it,
 * executing it. The handler of the node registers these here, cf.
 * {@link WorkflowInterpreterData#getElementCalculations}.
 *
 * <p>The nodes of a process refer to each other in cycles, e.g., a sub-process starts its inner
 * nodes and an inner end event completes the sub-process. A calculation therefore keeps the
 * {@code ElementCalculations} of another node and reads the calculation it needs when it is
 * executed. At that time all nodes have been built.
 *
 * <p>Once the process has been traversed, the entry is sealed, cf. {@link #seal()}: its
 * calculations cannot be replaced anymore. Only the behavior stays writable, the embedding
 * application may attach it at any time.
 */
public class ElementCalculations {
  
  protected static final String NOT_BUILT = "The flow node has not been traversed yet.";
  
  protected static final String NO_EVENT = "The flow node is no event, or it has not been traversed"
      + " yet: only an event has a calculation that lets it occur.";
  
  protected static final String NO_ACTIVITY = "The flow node is no activity, or it has not been"
      + " traversed yet: only an activity has a calculation that ends an iteration of it.";
  
  protected static final String SEALED = "The process has been traversed, the calculations of its"
      + " flow nodes cannot be replaced anymore.";
  
  protected MICalculationBoolean isEnabled;
  
  protected MICalculationVoid fire;
  
  protected MICalculationVoid execute;
  
  protected MICalculationVoid signal;
  
  protected MICalculationVoid throwEvent;
  
  protected MICalculationVoid completeActivity;
  
  protected MICalculationVoid behavior = MICalculationVoid.NOOP_CALC;
  
  /** Whether the calculations are final; the behavior is not affected. */
  protected boolean sealed = false;
  
  /** @return whether the node may fire without any signal from the environment */
  public MICalculationBoolean getIsEnabled() {
    checkState(isEnabled != null, NOT_BUILT);
    return isEnabled;
  }
  
  public void setIsEnabled(final MICalculationBoolean isEnabled) {
    checkState(!sealed, SEALED);
    this.isEnabled = checkNotNull(isEnabled);
  }
  
  /** @return the calculation that consumes the tokens that enable the node and executes it */
  public MICalculationVoid getFire() {
    checkState(fire != null, NOT_BUILT);
    return fire;
  }
  
  public void setFire(final MICalculationVoid fire) {
    checkState(!sealed, SEALED);
    this.fire = checkNotNull(fire);
  }
  
  /** @return the calculation that executes the node without consuming a token */
  public MICalculationVoid getExecute() {
    checkState(execute != null, NOT_BUILT);
    return execute;
  }
  
  public void setExecute(final MICalculationVoid execute) {
    checkState(!sealed, SEALED);
    this.execute = checkNotNull(execute);
  }
  
  /**
   * @return the step that the environment triggers: an activity has been completed resp. an event
   * has been triggered. For a gateway, which the environment cannot signal, it is the firing.
   */
  public MICalculationVoid getSignal() {
    checkState(signal != null, NOT_BUILT);
    return signal;
  }
  
  public void setSignal(final MICalculationVoid signal) {
    checkState(!sealed, SEALED);
    this.signal = checkNotNull(signal);
  }
  
  /** @return for an event: the calculation that lets it occur; no other node has one */
  public MICalculationVoid getThrowEvent() {
    checkState(throwEvent != null, NO_EVENT);
    return throwEvent;
  }
  
  public void setThrowEvent(final MICalculationVoid throwEvent) {
    checkState(!sealed, SEALED);
    this.throwEvent = checkNotNull(throwEvent);
  }
  
  /**
   * @return for an activity: the calculation that ends an iteration of it; no other node has one
   */
  public MICalculationVoid getCompleteActivity() {
    checkState(completeActivity != null, NO_ACTIVITY);
    return completeActivity;
  }
  
  public void setCompleteActivity(final MICalculationVoid completeActivity) {
    checkState(!sealed, SEALED);
    this.completeActivity = checkNotNull(completeActivity);
  }
  
  /**
   * @return what the embedding application attached to the node,
   * {@link MICalculationVoid#NOOP_CALC} if there is nothing
   */
  public MICalculationVoid getBehavior() { return behavior; }
  
  /** Attaches the behavior of the node; this is possible at any time, also after sealing. */
  public void setBehavior(final MICalculationVoid behavior) {
    this.behavior = checkNotNull(behavior);
  }
  
  /**
   * Makes the calculations of the node final: from now on every setter but
   * {@link #setBehavior(MICalculationVoid)} refuses with an {@link IllegalStateException}.
   */
  public void seal() {
    sealed = true;
  }
  
}
