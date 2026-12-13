/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.symbols.basicsymbols.interpreter.frames.MIFrameForBasicSymbols;
import de.monticore.symbols.basicsymbols.interpreter.frames.MIFrameLayoutForBasicSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The frame of one process instance. Everything that is known about the instance is in here, so an
 * instance can stop at a task, be stored and continue later.
 *
 * <p>The slots of the frame hold the data objects and the configuration of the token game: the
 * tokens of the sequence flows, the running activities, the waiting events and the iteration
 * counters, cf. {@link ProcessLayout}. What has no fixed size, or is no value of the model, is a
 * field of the frame: the events that occurred so far, the trace of the last step, and how the
 * instance ended.
 *
 * <p>The steps of the {@link ProcessInterpreter} change the frame in place. A caller that needs
 * the state before a step takes a {@link #copy()} first. A caller reads the frame; what changes it
 * is reserved to the interpreter, which keeps the fields and the slots consistent, cf. the methods
 * of {@link ProcessInterpreter} that write the state of an instance.
 */
public class ProcessFrame extends MIFrameForBasicSymbols {
  
  /** Log of all events that occurred so far, in the order they occurred. */
  protected final List<ASTWFEvent> thrown = new ArrayList<>();
  
  /** What happened in the last step; not part of the configuration. */
  protected List<ProcessTraceEntry> trace = new ArrayList<>();
  
  /** Set by a terminate end event; a terminated instance cannot make any further step. */
  protected boolean terminated = false;
  
  /** Why the instance ended abnormally, e.g., an error that nobody caught; absent otherwise. */
  protected String failure = null;
  
  /** Whether a step is being executed on the instance right now; not part of the configuration. */
  protected boolean stepping = false;
  
  public ProcessFrame(final MIFrameLayoutForBasicSymbols frameLayout) {
    super(frameLayout);
  }
  
  /**
   * Copies the instance. The copy has the same configuration, the same values of the data objects
   * and its own list of the events that occurred. Its trace is empty, a trace belongs to a step,
   * and no step is being executed on it. Objects that data objects refer to are not copied.
   *
   * @return an instance that is independent of this one
   */
  public ProcessFrame copy() {
    final ProcessFrame copy = new ProcessFrame(frameLayout);
    // this relies on the memory layout of MIFrame: its values are exactly these four arrays, and
    // MIFrame offers no way to copy them. If MIFrame gets a further storage, it has to be copied
    // here as well, cf. MIFrameForBasicSymbols#createExpandedCopy, which has the same four lines.
    System.arraycopy(booleans, 0, copy.booleans, 0, booleans.length);
    System.arraycopy(ints, 0, copy.ints, 0, ints.length);
    System.arraycopy(doubles, 0, copy.doubles, 0, doubles.length);
    System.arraycopy(objects, 0, copy.objects, 0, objects.length);
    copy.thrown.addAll(thrown);
    copy.terminated = terminated;
    copy.failure = failure;
    return copy;
  }
  
  // ------------------------------------------------------------------ events
  
  /** @return the events that occurred so far, in their order; the list does not change anymore */
  public List<ASTWFEvent> getThrown() {
    return List.copyOf(thrown);
  }
  
  protected void addThrown(final ASTWFEvent event) {
    thrown.add(checkNotNull(event));
  }
  
  // ------------------------------------------------------------------- trace
  
  /** @return what happened in the last step, in its order; the list does not change anymore */
  public List<ProcessTraceEntry> getTrace() {
    return List.copyOf(trace);
  }
  
  protected void record(final ProcessTraceEntry.Kind kind, final ASTFlowElement element) {
    trace.add(new ProcessTraceEntry(kind, element));
  }
  
  /** Begins a step: the trace starts empty. */
  protected void beginStep() {
    trace = new ArrayList<>();
  }
  
  /**
   * Notes that a step is being executed on the instance from now on. A step is not reentrant: the
   * instance refuses to enter one while it is in one.
   */
  protected void enterStep() {
    checkState(!stepping, "A step is being executed on the process instance. A behavior must not"
        + " start, complete or trigger anything in the instance that executes it.");
    stepping = true;
  }
  
  /** Notes that no step is being executed on the instance anymore. */
  protected void leaveStep() {
    stepping = false;
  }
  
  // --------------------------------------------------------------- lifecycle
  
  public boolean isTerminated() { return terminated; }
  
  /** Marks the instance as terminated; {@link ProcessLayout#terminate} also clears its slots. */
  protected void setTerminated() {
    terminated = true;
  }
  
  public boolean isFailed() { return failure != null; }
  
  /** @return why the instance ended abnormally, empty if it did not */
  public Optional<String> getFailure() {
    return Optional.ofNullable(failure);
  }
  
  /**
   * Marks the instance as failed; {@link ProcessLayout#fail} also clears its slots.
   *
   * @param reason why the instance cannot continue
   */
  protected void setFailure(final String reason) { failure = reason == null ? "" : reason; }
  
}
