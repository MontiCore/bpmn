/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFCallActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerCancel;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerCompensate;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerConditional;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerMultiple;
import de.monticore.bpmn.workflow._ast.ASTWFMILoop;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWFSubProcess;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.expressions.expressionsbasis._ast.ASTExpression;
import de.monticore.interpreter.calculations.MICalculationVoid;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.symbols.basicsymbols.interpreter.AbstractInterpreterForBasicSymbols;
import de.monticore.values.MCValue;
import de.monticore.visitor.ITraverser;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Interprets a {@link ASTWFProcess}, i.e., executes the BPMN token game of its instances. It is
 * the API of the interpreter whose calculations {@link WorkflowInterpreter} builds, and corresponds
 * to {@code StatementsInterpreter} and {@code ExpressionsInterpreter} of MontiCore.
 *
 * <p>One interpreter belongs to one process definition. All its calculations are built once, in
 * the constructor. Every instance of the process is a {@link ProcessFrame}; the same calculations
 * run on all of them. The interpreter is reactive: a step executes everything that the process
 * can do on its own and stops at every element whose completion is decided outside of the model,
 * i.e., at tasks and at catching events. The environment drives an instance forward by signalling
 * these decisions:
 *
 * <pre>
 * ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process); // phase one
 * ProcessFrame instance = interpreter.newInstance();
 * interpreter.start(instance); // token(s) behind the start event(s)
 * interpreter.complete(instance, taskA); // taskA has been completed
 * interpreter.occur(instance, message); // a message event has been caught
 * boolean done = interpreter.isFinished(instance);
 * </pre>
 *
 * <p>The values of the {@code data} objects live in the frame of the instance and are read and
 * written with {@link #setVariable(ProcessFrame, VariableSymbol, MCValue)} and
 * {@link #getVariable(ProcessFrame, VariableSymbol)}. The methods of the super class that address
 * the one frame of the interpreter are not supported, that frame is no instance.
 *
 * <p>A step changes the frame in place; {@link #copy(ProcessFrame)} keeps the state before a step.
 * A step is not atomic: if it ends with an exception, e.g., because a behavior throws, the frame
 * keeps a half-executed configuration. Its state is undefined then and the frame has to be
 * discarded. A caller that needs the state from before the step takes a copy first; an engine that
 * rebuilds the frame from stored state for every call is safe. A step is not reentrant either: a
 * behavior must not start, complete or trigger anything in the instance that executes it, such a
 * step inside a step is refused with an {@link IllegalStateException}.
 *
 * <p>The interpreter reports through {@link Log}, the one log of the JVM. A signal that is refused
 * and an expression that cannot be evaluated are errors in the log, and a step stops executing as
 * soon as the log has a new error. So a step failed if and only if it added an error to the log;
 * the caller compares the findings before and after the step. Therefore building an interpreter
 * and executing a step must not overlap with anything else that logs, e.g., with a step in another
 * thread. As the log is set up by default, an error ends the JVM. A caller switches that off for
 * the time of a step ({@code Log.enableFailQuick(false)}) and takes the errors of the step out of
 * the log before it switches it on again, as {@code ProcessEngine#guarded} does.
 *
 * <p>What does not belong to the process is answered as follows. A frame that this interpreter did
 * not create is refused by every method with an {@link IllegalArgumentException}. For a flow node,
 * a flow or a data object of another process, a signal ({@code complete}, {@code occur}) is
 * refused like one that is not enabled, with an error in the log; the methods that read the state
 * of an element ({@code countTokens}, {@code isRunning}, {@code isWaiting},
 * {@code getIterations}, {@code isAssigned}) answer 0 resp. {@code false}, {@code getScope} answers
 * empty and {@code getQualifiedName} the plain name; every other method throws an
 * {@link IllegalArgumentException}. {@code null} is a {@link NullPointerException}, except for the
 * methods that read the state of an element and {@code getScope}, which answer as for an element of
 * another process.
 *
 * <p>Embedded sub-processes are executed: starting one instantiates its inner flow, and it
 * completes on its own once nothing is left inside. Call activities and sub-processes without
 * inner nodes are opaque, the environment completes them like a task. An inclusive merge waits as
 * long as a token can still arrive on an incoming flow that is empty, unless the same token can
 * also arrive on one that carries a token; from where it can is decided when the interpreter is
 * built. At an exclusive event based gateway the first event that is triggered resp. the first
 * receive task that is completed cancels the other branches.
 *
 * <p>The behavior of a flow element (e.g., what a service task actually does) is not part of the
 * Workflow language. It is provided by the embedding application via
 * {@link #setBehavior(ASTFlowElement, MICalculationVoid)}. {@link #getLimitations()} lists the
 * constructs of the process that are executed in a simplified way.
 */
public class ProcessInterpreter extends AbstractInterpreterForBasicSymbols {
  
  protected static final String NO_INSTANCE = "The frame of the interpreter is no process instance;"
      + " use the method that takes the frame of an instance.";
  
  protected final ASTWFProcess process;
  
  protected final WorkflowInterpreterData workflowData;
  
  protected final WorkflowInterpreter workflowHandler;
  
  protected final ProcessLayout layout;
  
  /** The calculation of the process: it starts an instance. */
  protected final MICalculationVoid start;
  
  /**
   * Builds all calculations of the process.
   *
   * @param process the process
   * @param traverser the traverser with the handlers of all grammars of the Workflow language
   * @param iData the data that the handlers share
   * @param workflowHandler the handler of the Workflow grammar that is set in the traverser
   */
  public ProcessInterpreter(final ASTWFProcess process, final ITraverser traverser,
      final WorkflowInterpreterData iData, final WorkflowInterpreter workflowHandler) {
    super(traverser, iData);
    this.process = checkNotNull(process);
    this.workflowData = iData;
    this.workflowHandler = checkNotNull(workflowHandler);
    
    // the handlers execute the calculation of an expression the way this interpreter does
    iData.setCalculateWithCatch(this::calculateWithCatch);
    // phase one: every calculation is built now, none is built while instances run
    this.start = getCalculation(process).asCalculationVoid();
    this.layout = iData.getProcessLayout();
  }
  
  /* ======================================================================
   * Structure
   * ====================================================================== */
  
  public ASTWFProcess getProcess() { return process; }
  
  /** @return all flow nodes of the process, in the order the interpreter considers them */
  public List<ASTFlowElement> getNodes() {
    return layout.getNodes();
  }
  
  /** @return the data objects of the process that are available as interpreter variables */
  public List<VariableSymbol> getVariableSymbols() {
    return layout.getVariableSymbols();
  }
  
  /** @return the boundary events of the process and the activity each one is attached to */
  public Map<ASTWFEvent, ASTWFActivity> getBoundaryOwners() {
    return layout.getBoundaryOwners();
  }
  
  /** @return the sub-process that directly contains the node, empty for nodes of the process */
  public Optional<ASTWFSubProcess> getScope(final ASTFlowElement node) {
    return layout.getScope(node);
  }
  
  /**
   * The name that identifies a node within the process. A node of the process itself is identified
   * by its name, a node inside a sub-process is prefixed with the names of the sub-processes around
   * it, as it is in the model: {@code Shipping.Pack}.
   *
   * @param node a node of this process
   * @return its qualified name
   */
  public String getQualifiedName(final ASTFlowElement node) {
    return layout.getQualifiedName(node);
  }
  
  /* ======================================================================
   * Instances
   * ====================================================================== */
  
  /**
   * @return a new instance of the process: a frame of its own that holds nothing yet. It has not
   * been started, cf. {@link #isStarted(ProcessFrame)}; as it carries no token,
   * {@link #isFinished(ProcessFrame)} holds for it nevertheless.
   */
  public ProcessFrame newInstance() {
    return new ProcessFrame(layout.getFrameLayout());
  }
  
  /**
   * @param instance an instance of the process
   * @return an independent copy of it with an empty trace, cf. {@link ProcessFrame#copy()}
   */
  public ProcessFrame copy(final ProcessFrame instance) {
    return checkInstance(instance).copy();
  }
  
  /**
   * Refuses a frame that is no instance of the process of this interpreter. The calculations
   * address the slots of a frame by their index in the layout of this interpreter; on a frame with
   * another layout they would read and write slots that mean something else.
   *
   * @param instance the frame that a caller passed as an instance
   * @return the frame
   */
  protected ProcessFrame checkInstance(final ProcessFrame instance) {
    checkNotNull(instance);
    checkArgument(instance.getFrameLayout() == layout.getFrameLayout(), "The frame is no instance"
        + " of the process '%s' that this interpreter created.", process.getName());
    return instance;
  }
  
  /* ======================================================================
   * Steps
   * ====================================================================== */
  
  /**
   * Starts an instance. Start events without a trigger fire immediately. If all start events have a
   * trigger, they wait for {@link #occur(ProcessFrame, ASTWFEvent)} and the first one that occurs
   * starts the flow. A process without start events starts every flow node that has no incoming
   * flow.
   *
   * <p>If the step ends with an exception, the state of the instance is undefined, cf. the comment
   * of the class.
   *
   * @param instance an instance that has not been started; its data objects may have values
   * @throws IllegalStateException if the instance has been started already, cf.
   * {@link #isStarted(ProcessFrame)}
   */
  public void start(final ProcessFrame instance) {
    checkInstance(instance);
    checkState(!layout.isTouched(instance), "The instance of '%s' has been started already.",
        process.getName());
    step(instance, start);
  }
  
  /**
   * Signals that a running activity has been completed.
   *
   * <p>If the step ends with an exception, the state of the instance is undefined, cf. the comment
   * of the class.
   *
   * @param instance the instance
   * @param finished the activity that has been completed
   * @throws IllegalStateException if a step is being executed on the instance, i.e., if a behavior
   * calls this for the instance that executes it
   */
  public void complete(final ProcessFrame instance, final ASTWFActivity finished) {
    checkInstance(instance);
    checkNotNull(finished);
    step(instance, workflowData.isPresentElementCalculations(finished) ? workflowData
        .getElementCalculations(finished).getSignal() : workflowHandler.refuse(finished));
  }
  
  /**
   * Signals that an event has been triggered, i.e., that a message arrived, a timer elapsed, an
   * error occurred etc. This is also used to start an instance via a start event with a trigger.
   *
   * <p>If the step ends with an exception, the state of the instance is undefined, cf. the comment
   * of the class.
   *
   * @param instance the instance
   * @param event the event that has been triggered
   * @throws IllegalStateException if a step is being executed on the instance, i.e., if a behavior
   * calls this for the instance that executes it
   */
  public void occur(final ProcessFrame instance, final ASTWFEvent event) {
    checkInstance(instance);
    checkNotNull(event);
    step(instance, workflowData.isPresentElementCalculations(event) ? workflowData
        .getElementCalculations(event).getSignal() : workflowHandler.refuse(event));
  }
  
  /**
   * Executes a step on an instance. The signal of a node of the process has been built with the
   * process; the refusal of a signal for any other element is put together without a traversal, so
   * nothing is built while instances run.
   *
   * @param instance the instance
   * @param step the calculation of the step
   */
  protected void step(final ProcessFrame instance, final MICalculationVoid step) {
    instance.enterStep();
    try {
      step.calculate(instance);
    }
    finally {
      instance.leaveStep();
    }
  }
  
  /**
   * Completes the activities that the environment has to complete, always the one that started
   * first, until none is left, the instance is finished, or a step logged a finding, an error or
   * a warning. Convenience for tests and for simulating processes whose activities have no
   * externally observable duration.
   *
   * <p>Afterwards an activity can still be running: a sub-process whose inner flow is executed
   * completes on its own and is not completed here, so it stays running while its inner flow waits
   * for an event; and after a finding the remaining activities are left as they are. The method
   * does not return for an activity that repeats without end, i.e., whose loop condition stays
   * true and that has no maximum: every completion starts its next iteration without a finding.
   *
   * @param instance the instance
   */
  public void completeAllRunning(final ProcessFrame instance) {
    checkInstance(instance);
    Optional<ASTWFActivity> open = firstOpenActivity(instance);
    while (open.isPresent() && !isFinished(instance)) {
      final int findings = Log.getFindings().size();
      complete(instance, open.get());
      if (Log.getFindings().size() > findings) {
        break; // the step failed, do not try again forever
      }
      open = firstOpenActivity(instance);
    }
  }
  
  protected Optional<ASTWFActivity> firstOpenActivity(final ProcessFrame instance) {
    return layout.getOpenActivities(instance).stream().findFirst();
  }
  
  /**
   * What the environment may signal: the running activities it has to complete, the catching
   * events that wait for their trigger and the boundary events of running activities.
   *
   * @param instance the instance
   * @return the activities and events that may be passed to {@code complete} resp. {@code occur}
   */
  public Set<ASTFlowElement> getEnabledSignals(final ProcessFrame instance) {
    checkInstance(instance);
    final Set<ASTFlowElement> result = new LinkedHashSet<>();
    result.addAll(layout.getOpenActivities(instance));
    result.addAll(layout.getWaiting(instance));
    result.addAll(layout.getEnabledBoundaryEvents(instance));
    return result;
  }
  
  /**
   * @param instance the instance
   * @return whether the instance is stuck: it has not ended, but nothing can be signalled anymore,
   * e.g., because a parallel merge waits for a branch that never arrives
   */
  public boolean isDeadlocked(final ProcessFrame instance) {
    return !isFinished(instance) && getEnabledSignals(instance).isEmpty();
  }
  
  /* ======================================================================
   * Data
   * ====================================================================== */
  
  /**
   * Sets the value of a data object in an instance.
   *
   * <p>WARNING: This does not check for type correctness, it is up to the caller to ensure that the
   * value fits the data object.
   *
   * @param instance the instance
   * @param variable a data object of the process
   * @param value its value
   */
  public void setVariable(final ProcessFrame instance, final VariableSymbol variable,
      final MCValue value) {
    checkInstance(instance);
    checkNotNull(variable);
    checkNotNull(value);
    layout.getDataPlace(variable).setValue(instance, value);
  }
  
  /**
   * @param instance the instance
   * @param variable a data object of the process
   * @return the value in the slot of the data object, whether or not it counts as assigned;
   * {@code null} if the slot of an object holds nothing. A data object that counts as assigned can
   * be without a value as well: one that an expression assigns to counts as assigned as soon as the
   * expression is evaluated, also if the evaluation fails.
   */
  public MCValue getVariable(final ProcessFrame instance, final VariableSymbol variable) {
    checkInstance(instance);
    checkNotNull(variable);
    return layout.getDataPlace(variable).getValue(instance);
  }
  
  /** @return whether the data object counts as assigned in the instance */
  public boolean isAssigned(final ProcessFrame instance, final VariableSymbol variable) {
    checkInstance(instance);
    return layout.isPresentDataPlace(variable) && layout.getDataPlace(variable).isAssigned(
        instance);
  }
  
  /**
   * @param instance the instance
   * @return the current values of all data objects of the process that count as assigned, in the
   * order of {@link #getVariableSymbols()}. A value can be {@code null}, cf.
   * {@link #getVariable(ProcessFrame, VariableSymbol)}.
   */
  public Map<VariableSymbol, MCValue> snapshotVariables(final ProcessFrame instance) {
    checkInstance(instance);
    final Map<VariableSymbol, MCValue> values = new LinkedHashMap<>();
    for (VariableSymbol symbol : layout.getVariableSymbols()) {
      if (isAssigned(instance, symbol)) {
        values.put(symbol, getVariable(instance, symbol));
      }
    }
    return values;
  }
  
  /**
   * Evaluates an expression against the values of the data objects of an instance.
   *
   * <p>The expressions that the token game evaluates have been built with the process: the
   * conditions of the flows, the conditions of standard loops, and the cardinalities and the
   * completion conditions of multi-instance activities. Any other expression is built for this
   * call and nothing of it is kept, e.g., the condition of a conditional event, the guard of a
   * complex gateway or an expression that is no part of the model. Such an expression must not
   * declare variables, because the frames of the instances have been laid out before. Building it
   * writes the data that the handlers share, so the call must not overlap with another one, cf.
   * the comment of the class.
   *
   * <p>Evaluating is more than a query. A data object that the expression assigns to counts as
   * assigned from now on, whether or not the evaluation succeeds, and an assignment is executed.
   * What the type check and the handlers reported when an expression of the process was built is
   * logged at every evaluation of it that finds all data objects it reads; what they report for an
   * expression that is built for this call is logged by this call.
   *
   * @param instance the instance
   * @param expression the expression
   * @return its value; an error value if the expression cannot be evaluated, e.g., because it reads
   * a data object that has no value
   * @throws IllegalArgumentException if the expression is built for this call and declares
   * variables
   */
  public MCValue evaluate(final ProcessFrame instance, final ASTExpression expression) {
    checkInstance(instance);
    checkNotNull(expression);
    return workflowData.isPresentEvaluation(expression) ? workflowData.getEvaluation(expression)
        .calculate(instance) : workflowHandler.evaluateOnce(expression, instance);
  }
  
  /* ======================================================================
   * Reading the state of an instance
   * ====================================================================== */
  
  public int countTokens(final ProcessFrame instance, final SequenceFlow flow) {
    checkInstance(instance);
    return layout.isPresentTokenPlace(flow) ? layout.getTokenPlace(flow).countTokens(instance) : 0;
  }
  
  /** @return one entry per token, grouped by flow, the flows in the order they got a token */
  public List<SequenceFlow> getTokens(final ProcessFrame instance) {
    return layout.getTokens(checkInstance(instance));
  }
  
  /** @return the activities that are running, in the order they started */
  public Set<ASTWFActivity> getRunning(final ProcessFrame instance) {
    return layout.getRunning(checkInstance(instance));
  }
  
  public boolean isRunning(final ProcessFrame instance, final ASTWFActivity activity) {
    checkInstance(instance);
    return layout.isPresentActivityPlace(activity) && layout.getActivityPlace(activity).isRunning(
        instance);
  }
  
  /** @return the events that wait for their trigger, in the order they began to wait */
  public Set<ASTWFEvent> getWaiting(final ProcessFrame instance) {
    return layout.getWaiting(checkInstance(instance));
  }
  
  public boolean isWaiting(final ProcessFrame instance, final ASTWFEvent event) {
    checkInstance(instance);
    return layout.isPresentEventPlace(event) && layout.getEventPlace(event).isWaiting(instance);
  }
  
  /** @return the number of completed iterations of a looping activity that is running */
  public int getIterations(final ProcessFrame instance, final ASTWFActivity activity) {
    checkInstance(instance);
    return layout.isPresentActivityPlace(activity) ? layout.getActivityPlace(activity)
        .getIterations(instance) : 0;
  }
  
  /** @return the events that occurred so far, in the order they occurred */
  public List<ASTWFEvent> getThrown(final ProcessFrame instance) {
    return checkInstance(instance).getThrown();
  }
  
  /** @return what happened in the last step of the instance, in the order it happened */
  public List<ProcessTraceEntry> getTrace(final ProcessFrame instance) {
    return checkInstance(instance).getTrace();
  }
  
  public boolean isTerminated(final ProcessFrame instance) {
    return checkInstance(instance).isTerminated();
  }
  
  public boolean isFailed(final ProcessFrame instance) {
    return checkInstance(instance).isFailed();
  }
  
  /** @return why the instance ended abnormally, empty if it did not */
  public Optional<String> getFailure(final ProcessFrame instance) {
    return checkInstance(instance).getFailure();
  }
  
  /**
   * @param instance the instance
   * @return whether the instance carries no token at all anymore: no flow has a token, no activity
   * is running and no event waits. That also holds for an instance that has not been started, cf.
   * {@link #isStarted(ProcessFrame)}.
   */
  public boolean isFinished(final ProcessFrame instance) {
    return layout.isFinished(checkInstance(instance));
  }
  
  /**
   * @param instance the instance
   * @return whether the instance has been started or holds state that has been written into it;
   * {@link #start(ProcessFrame)} accepts an instance only as long as this does not hold. The values
   * of the data objects do not count.
   */
  public boolean isStarted(final ProcessFrame instance) {
    return layout.isTouched(checkInstance(instance));
  }
  
  /* ======================================================================
   * Writing the state of an instance, to restore a stored one
   * ====================================================================== */
  
  public void addToken(final ProcessFrame instance, final SequenceFlow flow) {
    checkInstance(instance);
    checkNotNull(flow);
    layout.getTokenPlace(flow).addToken(instance);
  }
  
  public void addRunning(final ProcessFrame instance, final ASTWFActivity activity) {
    checkInstance(instance);
    checkNotNull(activity);
    layout.getActivityPlace(activity).addRunning(instance);
  }
  
  public void addWaiting(final ProcessFrame instance, final ASTWFEvent event) {
    checkInstance(instance);
    checkNotNull(event);
    layout.getEventPlace(event).addWaiting(instance);
  }
  
  /**
   * Appends an event to the events that occurred in the instance.
   *
   * @param instance the instance
   * @param event an event of the process
   */
  public void addThrown(final ProcessFrame instance, final ASTWFEvent event) {
    checkInstance(instance);
    checkNotNull(event);
    checkArgument(layout.isPresentEventPlace(event), "'%s' is no event of the process '%s'.", event
        .getName(), process.getName());
    instance.addThrown(event);
  }
  
  public void setIterations(final ProcessFrame instance, final ASTWFActivity activity,
      final int iterations) {
    checkInstance(instance);
    checkNotNull(activity);
    layout.getActivityPlace(activity).setIterations(instance, iterations);
  }
  
  /**
   * Kills the instance: its tokens, its running activities, its waiting events and its iteration
   * counters are removed, nothing can be triggered anymore. The events that occurred and the data
   * objects stay. Because it clears the instance, this comes first when a terminated instance is
   * restored; what is written afterwards stays.
   *
   * @param instance the instance
   */
  public void setTerminated(final ProcessFrame instance) {
    layout.terminate(checkInstance(instance));
  }
  
  /**
   * Ends the instance abnormally: its tokens, its running activities, its waiting events and its
   * iteration counters are removed, nothing can be triggered anymore. The events that occurred and
   * the data objects stay. Because it clears the instance, this comes first when a failed instance
   * is restored; what is written afterwards stays.
   *
   * @param instance the instance
   * @param reason why the instance cannot continue
   */
  public void setFailed(final ProcessFrame instance, final String reason) {
    layout.fail(checkInstance(instance), reason);
  }
  
  /* ======================================================================
   * Behavior
   * ====================================================================== */
  
  /**
   * Attaches behavior to a flow node; a further call for the same node replaces it. The behavior
   * holds for all instances of the process and is executed whenever the node is executed: for an
   * activity at the beginning of every iteration, i.e., when it starts and whenever it repeats,
   * but not if the activity is skipped; for an event when it occurs; for a gateway when it fires.
   *
   * <p>The behavior gets the frame of the instance that executes the node, which is a
   * {@link ProcessFrame}; it reads and writes data objects with
   * {@link #getVariable(ProcessFrame, VariableSymbol)} and
   * {@link #setVariable(ProcessFrame, VariableSymbol, MCValue)}. It is executed inside a step:
   * it must not start, complete or trigger anything in that instance, and if it throws, the step
   * ends with its exception, cf. the comment of the class.
   *
   * @param element a flow node of the process
   * @param behavior the behavior, e.g.,
   * {@code frame -> interpreter.setVariable((ProcessFrame) frame, x, new MCValueInt(1))}
   * @throws IllegalArgumentException if the element is no flow node of the process, e.g., a node of
   * an AST that has been parsed again: its behavior would never be executed
   */
  public void setBehavior(final ASTFlowElement element, final MICalculationVoid behavior) {
    checkNotNull(element);
    checkNotNull(behavior);
    checkArgument(workflowData.isPresentElementCalculations(element), "'%s' is no flow node of the"
        + " process '%s', a behavior that is attached to it would never be executed.", element
            .getName(), process.getName());
    workflowData.getElementCalculations(element).setBehavior(behavior);
  }
  
  /* ======================================================================
   * The frame of the interpreter is no instance
   * ====================================================================== */
  
  /** Not supported, the data objects of the process are declared when the interpreter is built. */
  @Override
  public void addVariable(final VariableSymbol varSym) {
    throw new UnsupportedOperationException(NO_INSTANCE);
  }
  
  /** Not supported, the data objects of the process are declared when the interpreter is built. */
  @Override
  public void addVariable(final VariableSymbol varSym, final MCValue value) {
    throw new UnsupportedOperationException(NO_INSTANCE);
  }
  
  /** Not supported, cf. {@link #setVariable(ProcessFrame, VariableSymbol, MCValue)}. */
  @Override
  public void setVariable(final VariableSymbol varSym, final MCValue value) {
    throw new UnsupportedOperationException(NO_INSTANCE);
  }
  
  /** Not supported, cf. {@link #getVariable(ProcessFrame, VariableSymbol)}. */
  @Override
  public MCValue getVariable(final VariableSymbol varSym) {
    throw new UnsupportedOperationException(NO_INSTANCE);
  }
  
  /* ======================================================================
   * Limitations
   * ====================================================================== */
  
  /**
   * Lists the constructs of the process that the interpreter does not execute as BPMN defines
   * them. The process can be executed nevertheless; each entry says how the construct behaves.
   *
   * @return one message per affected construct, empty if the process is executed as modelled
   */
  public List<String> getLimitations() {
    final List<String> result = new ArrayList<>();
    for (ASTFlowElement node : layout.getNodes()) {
      final String name = "'" + getQualifiedName(node) + "'";
      if (node instanceof ASTWFCallActivity) {
        result.add("0xWFM9220 Call activity " + name + " is executed as an opaque activity: the"
            + " called process is not instantiated, the environment completes the activity.");
      }
      if (node instanceof ASTWFSubProcess subProcess && subProcess.isTransaction()) {
        result.add("0xWFM9221 Transaction " + name + " is executed like an embedded sub-process;"
            + " cancellation and compensation are not executed.");
      }
      if (node instanceof ASTWFSubProcess subProcess && subProcess.isAdHoc()) {
        result.add("0xWFM9222 Ad-hoc sub-process " + name + " is executed like an embedded"
            + " sub-process; its completion condition and its ordering are not evaluated.");
      }
      if (node instanceof ASTWFActivity activity && activity.isPresentWFLoopCharacteristic()
          && activity.getWFLoopCharacteristic() instanceof ASTWFMILoop loop && loop
              .isPresentWFMIImplicitEventBehavior()) {
        result.add("0xWFM9223 The events that the multi-instance activity " + name
            + " throws for its instances are not thrown.");
      }
      if (layout.isCompensationHandler(node)) {
        result.add("0xWFM9224 Activity " + name + " compensates another activity; compensation is"
            + " not executed, so it never starts.");
      }
      if (node instanceof ASTWFEvent event && event.isPresentTrigger()) {
        if (event.getTrigger() instanceof ASTWFEventTriggerCompensate) {
          result.add("0xWFM9225 Event " + name + " refers to compensation, which is not executed:"
              + (layout.getBoundaryOwners().containsKey(event) ? " it never occurs."
                  : " it only passes its token on."));
        }
        if (event.getTrigger() instanceof ASTWFEventTriggerCancel) {
          result.add("0xWFM9226 Event " + name + " cancels a transaction, which is not executed:"
              + " it only passes its token on.");
        }
        if (event.getTrigger() instanceof ASTWFEventTriggerConditional) {
          result.add("0xWFM9227 The condition of event " + name + " is not evaluated; the"
              + " environment has to trigger the event.");
        }
        if (event.getTrigger() instanceof ASTWFEventTriggerMultiple) {
          result.add("0xWFM9228 Event " + name + " has several triggers; it occurs as soon as the"
              + " environment triggers it once.");
        }
      }
      if (layout.isGateway(node) && layout.gatewayType(node).isComplex() && layout.gatewayType(node)
          .isPresentGuard()) {
        result.add("0xWFM9229 The guard of complex gateway " + name + " is not evaluated; it"
            + " splits like an inclusive gateway and merges after its number of activations.");
      }
    }
    return result;
  }
  
}
