/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.bpmn.types3.WorkflowTypeCheck3;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTConstantsWorkflow;
import de.monticore.bpmn.workflow._ast.ASTFlowCondition;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTGatewayType;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFCallActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerNotification;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerTerminate;
import de.monticore.bpmn.workflow._ast.ASTWFGateway;
import de.monticore.bpmn.workflow._ast.ASTWFInlineGateway;
import de.monticore.bpmn.workflow._ast.ASTWFLoopCardinality;
import de.monticore.bpmn.workflow._ast.ASTWFMILoop;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWFStandardLoop;
import de.monticore.bpmn.workflow._ast.ASTWFSubProcess;
import de.monticore.bpmn.workflow._ast.ASTWFTask;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.bpmn.workflow._visitor.WorkflowInheritanceHandler;
import de.monticore.bpmn.workflow._visitor.WorkflowTraverser;
import de.monticore.bpmn.workflow.interpreter.ProcessTraceEntry.Kind;
import de.monticore.expressions.assignmentexpressions._ast.ASTAssignmentExpression;
import de.monticore.expressions.assignmentexpressions._visitor.AssignmentExpressionsVisitor2;
import de.monticore.expressions.expressionsbasis._ast.ASTExpression;
import de.monticore.expressions.expressionsbasis._ast.ASTNameExpression;
import de.monticore.expressions.expressionsbasis._visitor.ExpressionsBasisVisitor2;
import de.monticore.interpreter.calculations.MICalculation;
import de.monticore.interpreter.calculations.MICalculationBoolean;
import de.monticore.interpreter.calculations.MICalculationInt;
import de.monticore.interpreter.calculations.MICalculationValue;
import de.monticore.interpreter.calculations.MICalculationVoid;
import de.monticore.interpreter.frames.MIFrame;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.symbols.basicsymbols.interpreter.frames.MIFrameLayoutForBasicSymbols;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueError;
import de.se_rwth.commons.SourcePosition;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * The interpreter handler of the Workflow grammar: it turns the control flow of a process into
 * calculations, the way the expression handlers of MontiCore turn expressions into calculations.
 *
 * <p>Phase one. The process is traversed once. {@link #traverse(ASTWFProcess)} fixes where the
 * state of an instance lies in a frame, cf. {@link ProcessLayout}, and then lets every flow node
 * build its calculations: the node is accepted, so the traverser picks the {@code traverse} method
 * of its kind. Everything that does not depend on runtime values is decided here: the kind of a
 * node, its flows, the slots of its tokens, the members of a level, the calculations of its
 * conditions.
 *
 * <p>Phase two. A calculation is executed on the {@link ProcessFrame} of an instance. It runs to
 * its end, i.e., it is one step: it fires until nothing can fire without a signal of the
 * environment. Where the instance stands between two steps is in the frame only, not in the Java
 * call stack.
 *
 * <p>Every AST node has one calculation, as the framework intends it:
 * <ul>
 * <li>the calculation of a process starts an instance,
 * <li>the calculation of an activity is the signal that the activity has been completed,
 * <li>the calculation of an event is the signal that the event has been triggered,
 * <li>the calculation of a gateway fires the gateway.
 * </ul>
 * The further calculations of a flow node are registered in the shared data, cf.
 * {@link ElementCalculations}.
 *
 * <p>What the token game does with the constructs of the language is described in
 * {@code ProcessInterpreter.md}, next to this class.
 */
public class WorkflowInterpreter extends WorkflowInheritanceHandler {
  
  /** Guards against models that are not sound, e.g., a livelock of gateways. */
  protected static final int MAX_PROPAGATION_STEPS = 10000;
  
  /**
   * What the framework says about a traversal that left no calculation or a further frame layout
   * behind; the position of the node follows. Cf. {@link #buildCalculation(ASTExpression)}.
   */
  protected static final String STACK_NOT_CLEAN = "0xF1111 internal error: Interpreter stack is not"
      + " clean after traversal. The interpreter is misconfigured. ";
  
  protected final WorkflowInterpreterData iData;
  
  public WorkflowInterpreter(final WorkflowInterpreterData iData) {
    this.iData = checkNotNull(iData);
  }
  
  /* ======================================================================
   * The calculations of the AST nodes
   * ====================================================================== */
  
  /**
   * The calculation of a process starts an instance of it. All calculations of its flow nodes are
   * built on the way.
   */
  @Override
  public void traverse(final ASTWFProcess node) {
    checkState(!iData.isPresentProcessLayout(), "An interpreter belongs to one process.");
    // the layout of the frame is captured once; an expression may push further layouts meanwhile
    final ProcessLayout layout = new ProcessLayout(node, iData.getFrameLayoutStack().peek());
    iData.setProcessLayout(layout);
    layout.getNodes().forEach(iData::addElementCalculations);
    iData.setPropagate(propagate(node));
    
    // exactly the collected flow nodes are visited, each one builds its own calculations
    for (ASTFlowElement flowNode : layout.getNodes()) {
      flowNode.accept(getTraverser());
      iData.getElementCalculations(flowNode).setSignal(iData.popCalculation().asCalculationVoid());
    }
    
    // phase one ends here for the flow nodes: their calculations are final from now on
    iData.sealElementCalculations();
    
    final MICalculationVoid instantiate = instantiate(null);
    final MICalculationVoid propagate = iData.getPropagate();
    final MICalculationVoid start = frame -> {
      instance(frame).beginStep();
      instantiate.calculate(frame);
      propagate.calculate(frame);
    };
    iData.putCalculation(start);
  }
  
  /** The calculation of a task is the signal that the task has been completed. */
  @Override
  public void traverse(final ASTWFTask node) {
    activity(node);
  }
  
  /**
   * The calculation of a sub-process is the signal that the sub-process has been completed. The
   * inner nodes of the sub-process are flow nodes of the process and build their calculations
   * themselves; transactions and ad-hoc sub-processes are sub-processes like any other.
   */
  @Override
  public void traverse(final ASTWFSubProcess node) {
    activity(node);
  }
  
  /**
   * The calculation of a call activity is the signal that the activity has been completed. The
   * called process is not instantiated, the environment completes the activity like a task.
   */
  @Override
  public void traverse(final ASTWFCallActivity node) {
    activity(node);
  }
  
  /** The calculation of an event is the signal that the event has been triggered. */
  @Override
  public void traverse(final ASTWFEvent node) {
    final MICalculationVoid throwEvent = throwEvent(node);
    // executing a catching event lets it wait for its trigger, any other event occurs
    register(node, isEnabled(node), isCatching(node) && !node.isStart() ? arm(node) : throwEvent)
        .setThrowEvent(throwEvent);
    iData.putCalculation(interpret(node));
  }
  
  /** The calculation of a gateway fires it. */
  @Override
  public void traverse(final ASTWFGateway node) {
    gateway(node);
  }
  
  /** The calculation of an inline gateway fires it. */
  @Override
  public void traverse(final ASTWFInlineGateway node) {
    gateway(node);
  }
  
  /** Builds the calculations of an activity, whatever its kind. */
  protected void activity(final ASTWFActivity node) {
    // executing an activity starts it
    register(node, isEnabled(node), startActivity(node)).setCompleteActivity(completeActivity(
        node));
    iData.putCalculation(interpret(node));
  }
  
  /** Builds the calculations of a gateway, named or inline. */
  protected void gateway(final ASTFlowElement node) {
    // executing a gateway routes its token
    iData.putCalculation(register(node, isGatewayEnabled(node), executeGateway(node)).getFire());
  }
  
  /**
   * Registers what the token game needs of a flow node: whether it may fire, executing it, and
   * firing it, which consumes the enabling tokens and then executes it.
   *
   * @param node a flow node of the process
   * @param isEnabled whether the node may fire without any signal from the environment
   * @param execute the execution of the node, its incoming tokens have been consumed
   * @return the entry of the node in the register
   */
  protected ElementCalculations register(final ASTFlowElement node,
      final MICalculationBoolean isEnabled, final MICalculationVoid execute) {
    final ElementCalculations calculations = iData.getElementCalculations(node);
    calculations.setIsEnabled(isEnabled);
    calculations.setExecute(execute);
    calculations.setFire(consumeEnablingTokens(node).getChainedBefore(execute));
    return calculations;
  }
  
  /* ======================================================================
   * Behavior
   * ====================================================================== */
  
  /**
   * Runs the behavior that the embedding application attached to the element. It is looked up when
   * the element is executed, because it may be attached after the calculations have been built.
   */
  protected MICalculationVoid runBehavior(final ASTFlowElement element) {
    final ElementCalculations calculations = iData.getElementCalculations(element);
    return frame -> calculations.getBehavior().calculate(frame);
  }
  
  /* ======================================================================
   * Expressions
   * ====================================================================== */
  
  /**
   * Evaluates an expression of the model against the values in the frame of an instance. The
   * calculation is built here, once; whatever goes wrong while it is built shows when the
   * expression is evaluated, not before. The calculation is executed by the interpreter the
   * handlers build for, cf. {@link WorkflowInterpreterData#getCalculateWithCatch()}: whatever it
   * throws becomes an error value.
   *
   * @param expression the expression
   * @return the calculation of its value; the value is an error value if the expression cannot be
   * evaluated, e.g., because it reads a data object that has no value
   */
  protected MICalculationValue evaluate(final ASTExpression expression) {
    if (!iData.isPresentEvaluation(expression)) {
      final ReadVariables read = readVariables(expression);
      final int logged = Log.getFindings().size();
      final MICalculation calculation = buildCalculation(expression);
      // what building logged belongs to the evaluation, not to the construction of the interpreter
      final List<Finding> findings = takeFindings(logged);
      // whatever the calculation throws is a value; what that covers is up to the interpreter
      final BiFunction<MICalculation, MIFrame, MCValue> calculateWithCatch = iData
          .getCalculateWithCatch();
      iData.putEvaluation(expression, frame -> {
        final List<String> missing = read.missing(frame);
        if (!missing.isEmpty()) {
          return new MCValueError("The data object '" + missing.get(0) + "' has no value.");
        }
        findings.forEach(this::report);
        final MCValue value = calculateWithCatch.apply(calculation, frame);
        return value == null ? new MCValueError("The expression has no value.") : value;
      });
    }
    return iData.getEvaluation(expression);
  }
  
  /**
   * Evaluates an expression that has not been built with the process. Its calculation is built for
   * this one evaluation and nothing of it is kept, so evaluating ever new expressions does not make
   * the interpreter grow. The data objects are looked at first, the calculation is built only if
   * all that the expression reads have a value, and what building it logs is logged by this
   * evaluation.
   *
   * <p>This is a traversal while instances run. It uses the data that the handlers share, which no
   * calculation of the token game reads anymore, and it does not touch the calculations of the
   * process.
   *
   * @param expression an expression that has not been built with the process
   * @param frame the frame of an instance
   * @return its value; an error value if the expression cannot be evaluated, e.g., because it reads
   * a data object that has no value
   * @throws IllegalArgumentException if building the expression declared variables: the frames of
   * the instances have been laid out before, they have no room for them
   */
  protected MCValue evaluateOnce(final ASTExpression expression, final MIFrame frame) {
    checkArgument(!iData.isPresentEvaluation(expression), "The expression has been built with the"
        + " process.");
    final ProcessLayout layout = iData.getProcessLayout();
    final MIFrameLayoutForBasicSymbols frameLayout = layout.getFrameLayout();
    final int slots = countSlots(frameLayout);
    final MICalculation calculation;
    iData.reset();
    iData.getFrameLayoutStack().push(frameLayout);
    try {
      final List<String> missing = readVariables(expression).missing(frame);
      if (!missing.isEmpty()) {
        return new MCValueError("The data object '" + missing.get(0) + "' has no value.");
      }
      calculation = buildCalculation(expression);
    }
    finally {
      iData.reset();
      iData.removeExpression(expression);
    }
    checkArgument(countSlots(frameLayout) == slots, "The expression declares variables, it cannot"
        + " be evaluated on the instances of '%s'. %s", layout.getProcess().getName(), expression
            .get_SourcePositionStart());
    final MCValue value = iData.getCalculateWithCatch().apply(calculation, frame);
    return value == null ? new MCValueError("The expression has no value.") : value;
  }
  
  /** @return the number of slots that the frame layout has declared so far */
  protected int countSlots(final MIFrameLayoutForBasicSymbols frameLayout) {
    return frameLayout.sizeBooleans() + frameLayout.sizeIntegers() + frameLayout.sizeDoubles()
        + frameLayout.sizeObjects();
  }
  
  /**
   * Builds the calculation of an expression with the expression handlers of MontiCore. This is a
   * traversal nested in the traversal of the process, so it must not leave anything behind in the
   * shared data, whether it succeeds or not: no calculation, no setter, no frame layout of a
   * lambda expression.
   *
   * <p>The expression handlers of MontiCore do not build a calculation for every expression of the
   * grammar: none of them handles a {@code null} literal, so the traversal of an expression that
   * consists of nothing else ends without a calculation. The framework reports that with an
   * exception, cf. {@code AbstractInterpreterForBasicSymbols#getCalculationWithoutCaching}. Here
   * that becomes an error value with the text of the framework.
   *
   * @param expression the expression
   * @return its calculation: a calculation without value for a statement, a calculation of a value
   * otherwise; if it cannot be built, a calculation that yields the error
   */
  protected MICalculation buildCalculation(final ASTExpression expression) {
    final int depth = iData.getFrameLayoutStack().size();
    iData.restore(depth);
    try {
      // assure the types are known, the expression handlers pick their calculations based on them
      WorkflowTypeCheck3.typeOf(expression);
      expression.accept(getTraverser());
      if (!iData.isPresentCalculation() || iData.getFrameLayoutStack().size() != depth) {
        throw new IllegalStateException(STACK_NOT_CLEAN + expression.get_SourcePositionStart());
      }
      final MICalculation calculation = iData.popCalculation();
      // the calculation of the value is derived once, not at every evaluation
      return calculation.isCalculationVoid() ? calculation : calculation.asCalculationValue();
    }
    catch (RuntimeException | LinkageError e) {
      // raised while the calculation is built, e.g., for a member that cannot be accessed
      final MCValue error = new MCValueError(e);
      return (MICalculationValue) frame -> error;
    }
    finally {
      iData.restore(depth);
    }
  }
  
  /** Takes out of the log what has been logged since it had the given number of findings. */
  protected List<Finding> takeFindings(final int since) {
    final List<Finding> all = Log.getFindings();
    final List<Finding> logged = all.subList(Math.min(since, all.size()), all.size());
    final List<Finding> taken = new ArrayList<>(logged);
    logged.clear();
    return taken;
  }
  
  /** Logs a finding again that has been taken out of the log. */
  protected void report(final Finding finding) {
    final SourcePosition start = finding.getSourcePosition().orElse(null);
    final SourcePosition end = finding.getSourcePositionEnd().orElse(null);
    if (finding.isWarning()) {
      Log.warn(finding.getMsg(), start, end);
    }
    else if (finding.isUserError()) {
      Log.errorUser(finding.getMsg(), start, end);
    }
    else {
      Log.error(finding.getMsg(), start, end);
    }
  }
  
  /** Finds the data objects an expression needs a value of and those it assigns to. */
  protected ReadVariables readVariables(final ASTExpression expression) {
    if (!iData.isPresentReadVariables(expression)) {
      final Set<String> names = new LinkedHashSet<>();
      final Set<String> targets = new LinkedHashSet<>();
      final WorkflowTraverser traverser = WorkflowMill.traverser();
      traverser.add4ExpressionsBasis(new ExpressionsBasisVisitor2() {
        
        @Override
        public void visit(final ASTNameExpression node) {
          names.add(node.getName());
        }
        
      });
      traverser.add4AssignmentExpressions(new AssignmentExpressionsVisitor2() {
        
        @Override
        public void visit(final ASTAssignmentExpression node) {
          if (node.getLeft() instanceof ASTNameExpression target) {
            targets.add(target.getName());
          }
        }
        
      });
      expression.accept(traverser);
      
      final ProcessLayout layout = iData.getProcessLayout();
      final List<DataPlace> read = new ArrayList<>();
      final List<DataPlace> assigned = new ArrayList<>();
      for (VariableSymbol variable : layout.getVariableSymbols()) {
        if (targets.contains(variable.getName())) {
          assigned.add(layout.getDataPlace(variable));
        }
        else if (names.contains(variable.getName())) {
          read.add(layout.getDataPlace(variable));
        }
      }
      iData.putReadVariables(expression, new ReadVariables(read, assigned));
    }
    return iData.getReadVariables(expression);
  }
  
  /** Reports the data objects that an expression reads although they have no value. */
  protected MICalculationBoolean isReadable(final ASTExpression expression) {
    final ReadVariables read = readVariables(expression);
    final SourcePosition position = expression.get_SourcePositionStart();
    return frame -> {
      final List<String> missing = read.missing(frame);
      if (!missing.isEmpty()) {
        Log.error("0xWFM9214 An expression reads the data object(s) " + missing
            + ", which have no value.", position);
      }
      return missing.isEmpty();
    };
  }
  
  /**
   * @return the calculation of the truth value of the expression; it yields {@code false} and logs
   * an error if the expression cannot be evaluated or has no boolean value
   */
  protected MICalculationBoolean evaluateAsBoolean(final ASTExpression expression) {
    final MICalculationBoolean isReadable = isReadable(expression);
    final MICalculationValue evaluate = evaluate(expression);
    final SourcePosition position = expression.get_SourcePositionStart();
    return frame -> {
      if (!isReadable.calculate(frame)) {
        return false;
      }
      final MCValue value = evaluate.calculate(frame);
      if (value.isError()) {
        Log.error("0xWFM9201 Evaluation of an expression failed: " + value.asError(), position);
        return false;
      }
      if (!value.isBoolean()) {
        Log.error("0xWFM9202 Expected a boolean value but got '" + value.printType() + "'.",
            position);
        return false;
      }
      return value.asBoolean();
    };
  }
  
  /**
   * @return the calculation of the integer value of the expression; it yields 0 and logs an error
   * if the expression cannot be evaluated or has no integer value
   */
  protected MICalculationInt evaluateAsInt(final ASTExpression expression) {
    final MICalculationBoolean isReadable = isReadable(expression);
    final MICalculationValue evaluate = evaluate(expression);
    final SourcePosition position = expression.get_SourcePositionStart();
    return frame -> {
      if (!isReadable.calculate(frame)) {
        return 0;
      }
      final MCValue value = evaluate.calculate(frame);
      if (value.isError()) {
        Log.error("0xWFM9201 Evaluation of an expression failed: " + value.asError(), position);
        return 0;
      }
      if (!value.isInt()) {
        Log.error("0xWFM9209 Expected an integer value but got '" + value.printType() + "'.",
            position);
        return 0;
      }
      return value.asInt();
    };
  }
  
  /** @return whether all conditions of the flow hold; a flow without conditions is always taken */
  protected MICalculationBoolean isFlowEnabled(final SequenceFlow flow) {
    final MICalculationBoolean[] conditions = flow.getConditions().stream().filter(
        ASTFlowCondition::isPresentExpression).map(condition -> evaluateAsBoolean(condition
            .getExpression())).toArray(MICalculationBoolean[]::new);
    return frame -> {
      for (MICalculationBoolean condition : conditions) {
        if (!condition.calculate(frame)) {
          return false;
        }
      }
      return true;
    };
  }
  
  /* ======================================================================
   * Stepping API
   * ====================================================================== */
  
  /** The signal that a running activity has been completed. */
  protected MICalculationVoid interpret(final ASTWFActivity finished) {
    final ProcessLayout layout = iData.getProcessLayout();
    final String name = finished.getName();
    final MICalculationVoid complete;
    if (layout.isExecutedInside(finished)) {
      complete = frame -> Log.error("0xWFM9211 Sub-process '" + name
          + "' completes on its own as soon as its inner flow has ended, it cannot be completed"
          + " from outside.");
    }
    else {
      complete = cancelEventBasedAlternatives(finished).getChainedBefore(iData
          .getElementCalculations(finished).getCompleteActivity()).getChainedBefore(iData
              .getPropagate());
    }
    return completeIfRunning(finished, layout.getActivityPlace(finished)::isRunning, complete);
  }
  
  /**
   * The signal for an activity that is no flow node of the process. Such an activity is never
   * running, so the signal is refused the way {@link #interpret(ASTWFActivity)} refuses one for an
   * activity that is not running. Nothing is traversed for it, so it can be built while instances
   * run.
   */
  protected MICalculationVoid refuse(final ASTWFActivity activity) {
    return completeIfRunning(activity, frame -> false, MICalculationVoid.NOOP_CALC);
  }
  
  /**
   * The step that the signal for an activity triggers: it begins the step and refuses the signal
   * if the instance has ended or the activity is not running.
   *
   * @param activity the activity that the environment reports as completed
   * @param isRunning whether the activity is running
   * @param complete what completing the activity does
   */
  protected MICalculationVoid completeIfRunning(final ASTWFActivity activity,
      final MICalculationBoolean isRunning, final MICalculationVoid complete) {
    final MICalculationBoolean checkStepAllowed = checkStepAllowed(activity);
    final String name = activity.getName();
    return frame -> {
      instance(frame).beginStep();
      if (!checkStepAllowed.calculate(frame)) {
        return;
      }
      if (!isRunning.calculate(frame)) {
        Log.error("0xWFM9204 Activity '" + name + "' is not running.");
        return;
      }
      complete.calculate(frame);
    };
  }
  
  /**
   * The signal that an event has been triggered, i.e., that a message arrived, a timer elapsed, an
   * error occurred etc.
   */
  protected MICalculationVoid interpret(final ASTWFEvent event) {
    final ProcessLayout layout = iData.getProcessLayout();
    final MICalculationBoolean checkStepAllowed = checkStepAllowed(event);
    final MICalculationVoid propagate = iData.getPropagate();
    if (layout.getBoundaryOwners().containsKey(event)) {
      final MICalculationBoolean triggerBoundaryEvent = triggerBoundaryEvent(event);
      return frame -> {
        instance(frame).beginStep();
        if (checkStepAllowed.calculate(frame) && triggerBoundaryEvent.calculate(frame)) {
          propagate.calculate(frame);
        }
      };
    }
    final EventPlace place = layout.getEventPlace(event);
    final MICalculationVoid cancelEventBasedAlternatives = cancelEventBasedAlternatives(event);
    final MICalculationVoid cancelAlternativeStartEvents = cancelAlternativeStartEvents(event);
    final MICalculationVoid throwEvent = iData.getElementCalculations(event).getThrowEvent();
    final MICalculationVoid occur = frame -> {
      place.removeWaiting(frame);
      cancelEventBasedAlternatives.calculate(frame);
      cancelAlternativeStartEvents.calculate(frame);
      throwEvent.calculate(frame);
      propagate.calculate(frame);
    };
    return occurIfWaiting(event, place::isWaiting, occur);
  }
  
  /**
   * The signal for an event that is no flow node of the process. Such an event is never waiting,
   * so the signal is refused the way {@link #interpret(ASTWFEvent)} refuses one for an event that
   * is not waiting. Nothing is traversed for it, so it can be built while instances run.
   */
  protected MICalculationVoid refuse(final ASTWFEvent event) {
    return occurIfWaiting(event, frame -> false, MICalculationVoid.NOOP_CALC);
  }
  
  /**
   * The step that the signal for an event triggers that is no boundary event: it begins the step
   * and refuses the signal if the instance has ended or the event is not waiting.
   *
   * @param event the event that the environment reports as triggered
   * @param isWaiting whether the event is waiting
   * @param occur what the event does when it occurs
   */
  protected MICalculationVoid occurIfWaiting(final ASTWFEvent event,
      final MICalculationBoolean isWaiting, final MICalculationVoid occur) {
    final ProcessLayout layout = iData.getProcessLayout();
    final MICalculationBoolean checkStepAllowed = checkStepAllowed(event);
    final String name = event.getName();
    return frame -> {
      final ProcessFrame instance = instance(frame);
      instance.beginStep();
      if (!checkStepAllowed.calculate(frame)) {
        return;
      }
      if (!isWaiting.calculate(frame)) {
        Log.error("0xWFM9205 Event '" + name + "' is not enabled in state " + layout.printState(
            instance) + ".");
        return;
      }
      occur.calculate(frame);
    };
  }
  
  /**
   * @return the calculation that tells whether the instance still takes signals; it logs an error
   * if the instance has been terminated or has failed
   */
  protected MICalculationBoolean checkStepAllowed(final ASTFlowElement element) {
    final String name = element.getName();
    return frame -> {
      final ProcessFrame instance = instance(frame);
      if (instance.isTerminated() || instance.isFailed()) {
        Log.error("0xWFM9206 The process instance has been terminated, '" + name
            + "' cannot be signalled anymore.");
        return false;
      }
      return true;
    };
  }
  
  /* ======================================================================
   * Token game
   * ====================================================================== */
  
  /**
   * Starts the flow of one level: of the process or of a sub-process.
   *
   * @param scope the sub-process to start the inner flow of, {@code null} for the process
   */
  protected MICalculationVoid instantiate(final ASTWFSubProcess scope) {
    final ProcessLayout layout = iData.getProcessLayout();
    final List<ASTFlowElement> level = layout.getLevel(scope);
    final List<ASTWFEvent> startEvents = level.stream().filter(
        node -> node instanceof ASTWFEvent event && event.isStart()).map(node -> (ASTWFEvent) node)
        .toList();
    if (startEvents.isEmpty()) {
      final ElementCalculations[] implicitStarts = level.stream().filter(this::isImplicitStart).map(
          iData::getElementCalculations).toArray(ElementCalculations[]::new);
      return frame -> {
        for (ElementCalculations node : implicitStarts) {
          node.getExecute().calculate(frame);
        }
      };
    }
    final List<ASTWFEvent> untriggered = startEvents.stream().filter(event -> !event
        .isPresentTrigger()).toList();
    if (untriggered.isEmpty()) {
      // every start event waits for its trigger; the first one that occurs starts the flow
      MICalculationVoid armAll = MICalculationVoid.NOOP_CALC;
      for (ASTWFEvent event : startEvents) {
        armAll = armAll.getChainedBefore(arm(event));
      }
      return armAll;
    }
    final ElementCalculations[] occurring = untriggered.stream().map(iData::getElementCalculations)
        .toArray(ElementCalculations[]::new);
    return frame -> {
      for (ElementCalculations event : occurring) {
        event.getThrowEvent().calculate(frame);
      }
    };
  }
  
  /** @return whether a node starts on its own in a level that has no start event */
  protected boolean isImplicitStart(final ASTFlowElement node) {
    final ProcessLayout layout = iData.getProcessLayout();
    return node.isEmptyIncomings() && !layout.getBoundaryOwners().containsKey(node) && !layout
        .isCompensationHandler(node);
  }
  
  /** Fires every element that the process can execute on its own until none is enabled anymore. */
  protected MICalculationVoid propagate(final ASTWFProcess process) {
    final ProcessLayout layout = iData.getProcessLayout();
    final ElementCalculations[] nodes = layout.getNodes().stream().map(
        iData::getElementCalculations).toArray(ElementCalculations[]::new);
    // the sub-processes whose inner flow is executed end on their own
    final List<ASTWFSubProcess> executedInside = layout.getNodes().stream().filter(
        node -> node instanceof ASTWFSubProcess subProcess && layout.isExecutedInside(subProcess))
        .map(node -> (ASTWFSubProcess) node).toList();
    final ActivityPlace[] subProcesses = executedInside.stream().map(layout::getActivityPlace)
        .toArray(ActivityPlace[]::new);
    final MICalculationBoolean[] isScopeActive = executedInside.stream().map(this::isScopeActive)
        .toArray(MICalculationBoolean[]::new);
    final ElementCalculations[] ending = executedInside.stream().map(iData::getElementCalculations)
        .toArray(ElementCalculations[]::new);
    final String name = process.getName();
    return frame -> {
      final ProcessFrame instance = instance(frame);
      final long errors = Log.getErrorCount();
      int steps = 0;
      boolean progress = true;
      // an error leaves the step incomplete; going on would only produce consequential errors
      while (progress && !instance.isTerminated() && !instance.isFailed() && Log.getErrorCount()
          == errors) {
        progress = false;
        for (ElementCalculations node : nodes) {
          if (node.getIsEnabled().calculate(frame)) {
            node.getFire().calculate(frame);
            progress = true;
            break;
          }
        }
        if (!progress) {
          // nothing moves anymore: a sub-process without anything left inside has ended;
          // of several ones the one that started first
          int ended = -1;
          for (int i = 0; i < subProcesses.length; i++) {
            if (subProcesses[i].isRunning(frame) && !isScopeActive[i].calculate(frame) && (ended < 0
                || subProcesses[i].getRunningSequence(frame) < subProcesses[ended]
                    .getRunningSequence(frame))) {
              ended = i;
            }
          }
          if (ended >= 0) {
            ending[ended].getCompleteActivity().calculate(frame);
            progress = true;
          }
        }
        if (++steps > MAX_PROPAGATION_STEPS) {
          Log.error("0xWFM9203 The process '" + name + "' did not stabilize within "
              + MAX_PROPAGATION_STEPS + " steps. Is the model sound?");
          return;
        }
      }
    };
  }
  
  /** @return whether an activity may fire without any signal from the environment */
  protected MICalculationBoolean isEnabled(final ASTWFActivity activity) {
    final ActivityPlace place = iData.getProcessLayout().getActivityPlace(activity);
    final MICalculationBoolean hasIncomingToken = hasIncomingToken(activity);
    return frame -> !place.isRunning(frame) && hasIncomingToken.calculate(frame);
  }
  
  /** @return whether an event may fire without any signal from the environment */
  protected MICalculationBoolean isEnabled(final ASTWFEvent event) {
    final ProcessLayout layout = iData.getProcessLayout();
    if (event.isStart() || layout.getBoundaryOwners().containsKey(event)) {
      return frame -> false; // fired by instantiate() resp. by triggering the event
    }
    final MICalculationBoolean hasIncomingToken = hasIncomingToken(event);
    if (isCatching(event)) {
      final EventPlace place = layout.getEventPlace(event);
      return frame -> !place.isWaiting(frame) && hasIncomingToken.calculate(frame);
    }
    return hasIncomingToken;
  }
  
  /** @return whether one of the incoming flows of the node carries a token */
  protected MICalculationBoolean hasIncomingToken(final ASTFlowElement node) {
    final TokenPlace[] incoming = iData.getProcessLayout().getTokenPlaces(node.getIncomingsList());
    return frame -> {
      for (TokenPlace place : incoming) {
        if (place.hasToken(frame)) {
          return true;
        }
      }
      return false;
    };
  }
  
  /**
   * Consumes the tokens that enabled the node: a parallel, inclusive or complex merge takes one
   * token from every incoming flow that carries one, any other node takes one token from the first
   * incoming flow that carries one.
   */
  protected MICalculationVoid consumeEnablingTokens(final ASTFlowElement node) {
    final ProcessLayout layout = iData.getProcessLayout();
    final TokenPlace[] incoming = layout.getTokenPlaces(node.getIncomingsList());
    if (layout.isGateway(node) && layout.isMerging(node) && !layout.gatewayType(node).isExclusive()
        && !layout.gatewayType(node).isExclusiveEventBased()) {
      // parallel, inclusive and complex merges synchronize all branches that carry a token
      return frame -> {
        for (TokenPlace place : incoming) {
          place.removeToken(frame);
        }
      };
    }
    return frame -> {
      for (TokenPlace place : incoming) {
        if (place.hasToken(frame)) {
          place.removeToken(frame);
          return;
        }
      }
    };
  }
  
  /** Produces one token on every outgoing flow. */
  protected MICalculationVoid produceTokens(final ASTFlowElement node) {
    return produceTokens(node.getOutgoingsList());
  }
  
  /** Produces one token on every one of the flows. */
  protected MICalculationVoid produceTokens(final List<SequenceFlow> flows) {
    final TokenPlace[] places = iData.getProcessLayout().getTokenPlaces(flows);
    return frame -> {
      for (TokenPlace place : places) {
        place.addToken(frame);
      }
    };
  }
  
  /**
   * Passes the token of an activity or an event on. Without conditions every outgoing flow gets a
   * token. With conditions the element behaves like an inclusive split: every flow whose condition
   * holds is taken, the default flow if none of them holds.
   */
  protected MICalculationVoid leave(final ASTFlowElement node) {
    final List<SequenceFlow> outgoing = node.getOutgoingsList();
    if (outgoing.stream().noneMatch(flow -> flow.isConditional() || flow.isDefault())) {
      return produceTokens(node);
    }
    final List<SequenceFlow> candidates = outgoing.stream().filter(flow -> !flow.isDefault())
        .toList();
    final MICalculationBoolean[] isFlowEnabled = candidates.stream().map(this::isFlowEnabled)
        .toArray(MICalculationBoolean[]::new);
    final TokenPlace[] places = iData.getProcessLayout().getTokenPlaces(candidates);
    final boolean[] conditional = new boolean[candidates.size()];
    for (int i = 0; i < conditional.length; i++) {
      conditional[i] = candidates.get(i).isConditional();
    }
    final boolean hasDefault = outgoing.stream().anyMatch(SequenceFlow::isDefault);
    final MICalculationVoid takeDefaultFlow = takeDefaultFlow(node);
    return frame -> {
      boolean conditionTaken = false;
      boolean anyTaken = false;
      for (int i = 0; i < places.length; i++) {
        if (isFlowEnabled[i].calculate(frame)) {
          places[i].addToken(frame);
          anyTaken = true;
          conditionTaken = conditionTaken || conditional[i];
        }
      }
      if (!conditionTaken && (!anyTaken || hasDefault)) {
        takeDefaultFlow.calculate(frame);
      }
    };
  }
  
  /* ======================================================================
   * Sub-processes
   * ====================================================================== */
  
  /** @return whether anything is left inside the sub-process: a token, an activity, an event */
  protected MICalculationBoolean isScopeActive(final ASTWFSubProcess subProcess) {
    final ProcessLayout layout = iData.getProcessLayout();
    return isAnyActive(layout.getTokenPlacesInside(subProcess), layout.getActivityPlacesInside(
        subProcess), layout.getEventPlacesInside(subProcess));
  }
  
  /**
   * @return whether one of the flows carries a token, one of the activities is running or one of
   * the events is waiting
   */
  protected MICalculationBoolean isAnyActive(final TokenPlace[] tokens,
      final ActivityPlace[] activities, final EventPlace[] events) {
    return frame -> {
      for (TokenPlace place : tokens) {
        if (place.hasToken(frame)) {
          return true;
        }
      }
      for (ActivityPlace place : activities) {
        if (place.isRunning(frame)) {
          return true;
        }
      }
      for (EventPlace place : events) {
        if (place.isWaiting(frame)) {
          return true;
        }
      }
      return false;
    };
  }
  
  /**
   * Removes everything that is left inside a sub-process: the tokens silently, then the running
   * activities in the order they started, then the waiting events in the order they began to wait.
   */
  protected MICalculationVoid cancelScope(final ASTWFSubProcess subProcess) {
    final ProcessLayout layout = iData.getProcessLayout();
    final TokenPlace[] tokens = layout.getTokenPlacesInside(subProcess);
    final ActivityPlace[] activities = layout.getActivityPlacesInside(subProcess);
    final EventPlace[] events = layout.getEventPlacesInside(subProcess);
    return frame -> {
      for (TokenPlace place : tokens) {
        place.removeAllTokens(frame);
      }
      for (ActivityPlace place : ActivityPlace.running(frame, activities)) {
        place.removeRunning(frame);
        place.resetIterations(frame);
        record(frame, Kind.ACTIVITY_CANCELLED, place.getActivity());
      }
      for (EventPlace place : EventPlace.waiting(frame, events)) {
        disarm(frame, place);
      }
    };
  }
  
  /** Interrupts a running activity and, for a sub-process, everything inside it. */
  protected MICalculationVoid cancelActivity(final ASTWFActivity activity) {
    final ActivityPlace place = iData.getProcessLayout().getActivityPlace(activity);
    final MICalculationVoid cancelScope = activity instanceof ASTWFSubProcess subProcess
        ? cancelScope(subProcess) : MICalculationVoid.NOOP_CALC;
    return frame -> {
      cancelScope.calculate(frame);
      place.removeRunning(frame);
      place.resetIterations(frame);
      record(frame, Kind.ACTIVITY_CANCELLED, activity);
    };
  }
  
  /**
   * Interrupts everything that is active in the instance: it records the running activities in the
   * order they started and then the waiting events in the order they began to wait. It removes
   * nothing, that is left to what ends the instance.
   */
  protected MICalculationVoid cancelAll() {
    final ProcessLayout layout = iData.getProcessLayout();
    final ActivityPlace[] activities = layout.getActivityPlaces();
    final EventPlace[] events = layout.getEventPlaces();
    return frame -> {
      for (ActivityPlace place : ActivityPlace.running(frame, activities)) {
        record(frame, Kind.ACTIVITY_CANCELLED, place.getActivity());
      }
      for (EventPlace place : EventPlace.waiting(frame, events)) {
        record(frame, Kind.EVENT_DISARMED, place.getEvent());
      }
    };
  }
  
  /* ======================================================================
   * Activities
   * ====================================================================== */
  
  /**
   * Starts an activity: it is running from now on and its first iteration begins. An activity that
   * is skipped is not started, it passes its token on at once; behind an event based gateway that
   * decides the race, because its branch goes on.
   */
  protected MICalculationVoid startActivity(final ASTWFActivity activity) {
    final ActivityPlace place = iData.getProcessLayout().getActivityPlace(activity);
    final MICalculationBoolean isSkipped = isSkipped(activity);
    final MICalculationVoid cancelEventBasedAlternatives = cancelEventBasedAlternatives(activity);
    final MICalculationVoid leave = leave(activity);
    final MICalculationVoid beginIteration = beginIteration(activity);
    return frame -> {
      place.resetIterations(frame);
      if (isSkipped.calculate(frame)) {
        cancelEventBasedAlternatives.calculate(frame);
        leave.calculate(frame); // the activity is not executed at all
        return;
      }
      place.addRunning(frame);
      record(frame, Kind.ACTIVITY_STARTED, activity);
      beginIteration.calculate(frame);
    };
  }
  
  /**
   * Begins an iteration of an activity: its behavior runs and, for a sub-process whose inner flow
   * is executed, that flow starts.
   */
  protected MICalculationVoid beginIteration(final ASTWFActivity activity) {
    final MICalculationVoid runBehavior = runBehavior(activity);
    if (iData.getProcessLayout().isExecutedInside(activity)) {
      return runBehavior.getChainedBefore(instantiate((ASTWFSubProcess) activity));
    }
    return runBehavior;
  }
  
  /**
   * Completes an iteration of an activity. If the activity repeats, its next iteration begins and
   * it stays running; otherwise it is completed and passes its token on.
   */
  protected MICalculationVoid completeActivity(final ASTWFActivity activity) {
    final ActivityPlace place = iData.getProcessLayout().getActivityPlace(activity);
    final MICalculationBoolean repeats = repeats(activity);
    final MICalculationVoid beginIteration = beginIteration(activity);
    final MICalculationVoid leave = leave(activity);
    return frame -> {
      place.incIterations(frame);
      if (repeats.calculate(frame)) {
        record(frame, Kind.ACTIVITY_REPEATED, activity);
        beginIteration.calculate(frame); // stays running, i.e., the next iteration has started
        return;
      }
      place.removeRunning(frame);
      place.resetIterations(frame);
      record(frame, Kind.ACTIVITY_COMPLETED, activity);
      leave.calculate(frame);
    };
  }
  
  /** @return whether the activity is not entered: a false {@code while} or no instance at all */
  protected MICalculationBoolean isSkipped(final ASTWFActivity activity) {
    final Optional<ASTWFStandardLoop> standardLoop = getStandardLoop(activity);
    if (standardLoop.isPresent()) {
      if (standardLoop.get().getLoopForm() != ASTConstantsWorkflow.WHILE) {
        return frame -> false; // an 'until' condition is not evaluated before the first iteration
      }
      final MICalculationBoolean condition = evaluateAsBoolean(standardLoop.get()
          .getLoopCondition());
      return frame -> !condition.calculate(frame);
    }
    final Optional<ASTWFMILoop> multiInstance = getMultiInstanceLoop(activity);
    if (multiInstance.isPresent()) {
      final MICalculationInt cardinality = cardinality(multiInstance.get());
      return frame -> cardinality.calculate(frame) <= 0;
    }
    return frame -> false;
  }
  
  /**
   * @return whether the activity is executed once more; the calculation reads the number of
   * completed iterations, the current one included.
   */
  protected MICalculationBoolean repeats(final ASTWFActivity activity) {
    final ActivityPlace place = iData.getProcessLayout().getActivityPlace(activity);
    final Optional<ASTWFStandardLoop> standardLoop = getStandardLoop(activity);
    if (standardLoop.isPresent()) {
      return repeatsLoop(standardLoop.get(), place);
    }
    final Optional<ASTWFMILoop> multiInstance = getMultiInstanceLoop(activity);
    if (multiInstance.isPresent()) {
      return repeatsMultiInstance(multiInstance.get(), place);
    }
    return frame -> false;
  }
  
  /**
   * A standard loop repeats as long as its condition holds ({@code while}) resp. until it holds
   * ({@code until}), but not more often than its maximum allows.
   *
   * @param loop the loop marker of an activity
   * @param place where the iterations of that activity are counted
   */
  protected MICalculationBoolean repeatsLoop(final ASTWFStandardLoop loop,
      final ActivityPlace place) {
    final MICalculationBoolean condition = evaluateAsBoolean(loop.getLoopCondition());
    // 'while' repeats as long as the condition holds, 'until' repeats until it holds
    final MICalculationBoolean repeats = loop.getLoopForm() == ASTConstantsWorkflow.WHILE
        ? condition : frame -> !condition.calculate(frame);
    if (!loop.isPresentLoopMaximum()) {
      return repeats;
    }
    final int maximum = loop.getLoopMaximum().getValue();
    return frame -> place.getIterations(frame) < maximum && repeats.calculate(frame);
  }
  
  /**
   * A multi-instance activity stays active until all its instances have been completed. The
   * instances cannot be told apart from outside, so parallel instances are completed one after the
   * other like sequential ones.
   *
   * @param loop the multi-instance marker of an activity
   * @param place where the completed instances of that activity are counted
   */
  protected MICalculationBoolean repeatsMultiInstance(final ASTWFMILoop loop,
      final ActivityPlace place) {
    final MICalculationInt cardinality = cardinality(loop);
    if (!loop.isPresentCompletionCondition()) {
      return frame -> place.getIterations(frame) < cardinality.calculate(frame);
    }
    final MICalculationBoolean completionCondition = evaluateAsBoolean(loop
        .getCompletionCondition());
    return frame -> {
      if (completionCondition.calculate(frame)) {
        return false; // the remaining instances are not needed anymore
      }
      return place.getIterations(frame) < cardinality.calculate(frame);
    };
  }
  
  /** @return the number of instances of a multi-instance activity */
  protected MICalculationInt cardinality(final ASTWFMILoop loop) {
    final ASTWFLoopCardinality cardinality = loop.getWFLoopCardinality();
    if (cardinality.isPresentCount()) {
      final int count = cardinality.getCount().getValue();
      return frame -> count;
    }
    if (cardinality.isPresentExpression()) {
      return evaluateAsInt(cardinality.getExpression());
    }
    // one instance per element of a collection-valued data object
    final ProcessLayout layout = iData.getProcessLayout();
    final String name = cardinality.getCollection();
    final Optional<DataPlace> collection = layout.getVariableSymbols().stream().filter(
        variable -> variable.getName().equals(name)).findFirst().map(layout::getDataPlace);
    final MICalculationInt noValue = frame -> {
      Log.error("0xWFM9212 The data object '" + name
          + "' that determines the number of instances has no value.");
      return 0;
    };
    if (collection.isEmpty()) {
      return noValue; // the name refers to no data object of the process
    }
    final DataPlace place = collection.get();
    return frame -> {
      if (!place.isAssigned(frame)) {
        return noValue.calculate(frame);
      }
      final Object value = place.getValue(frame).asNativeObject();
      if (value instanceof Collection<?> elements) {
        return elements.size();
      }
      if (value instanceof Map<?, ?> entries) {
        return entries.size();
      }
      if (value != null && value.getClass().isArray()) {
        return Array.getLength(value);
      }
      Log.error("0xWFM9213 The data object '" + name
          + "' that determines the number of instances is not a collection.");
      return 0;
    };
  }
  
  /** @return the standard loop marker of the activity, if it has one */
  protected Optional<ASTWFStandardLoop> getStandardLoop(final ASTWFActivity activity) {
    if (activity.isPresentWFLoopCharacteristic() && activity
        .getWFLoopCharacteristic() instanceof ASTWFStandardLoop loop) {
      return Optional.of(loop);
    }
    return Optional.empty();
  }
  
  /** @return the multi-instance marker of the activity, if it has one */
  protected Optional<ASTWFMILoop> getMultiInstanceLoop(final ASTWFActivity activity) {
    if (activity.isPresentWFLoopCharacteristic() && activity
        .getWFLoopCharacteristic() instanceof ASTWFMILoop loop) {
      return Optional.of(loop);
    }
    return Optional.empty();
  }
  
  /* ======================================================================
   * Events
   * ====================================================================== */
  
  /** @return whether the event catches a trigger and is no end event */
  protected boolean isCatching(final ASTWFEvent event) {
    return event.isCatch() && !event.isEnd();
  }
  
  /** @return whether the event is a terminate event */
  protected boolean isTerminating(final ASTWFEvent event) {
    return event.isPresentTrigger() && event.getTrigger() instanceof ASTWFEventTriggerTerminate;
  }
  
  /** @return the name of the error an end event throws resp. a boundary event catches */
  protected Optional<String> errorOf(final ASTWFEvent event) {
    if (event.isPresentTrigger() && event
        .getTrigger() instanceof ASTWFEventTriggerNotification notification && notification
            .getKind() == ASTConstantsWorkflow.ERROR) {
      return Optional.of(notification.getName());
    }
    return Optional.empty();
  }
  
  /** Lets an event wait for its trigger. */
  protected MICalculationVoid arm(final ASTWFEvent event) {
    final EventPlace place = iData.getProcessLayout().getEventPlace(event);
    return frame -> {
      place.addWaiting(frame);
      record(frame, Kind.EVENT_ARMED, event);
    };
  }
  
  /** Lets an event that is waiting stop waiting. */
  protected void disarm(final MIFrame frame, final EventPlace place) {
    place.removeWaiting(frame);
    record(frame, Kind.EVENT_DISARMED, place.getEvent());
  }
  
  /** Executes an event: it is recorded, its behavior runs and it passes its token on. */
  protected MICalculationVoid throwEvent(final ASTWFEvent event) {
    final MICalculationVoid runBehavior = runBehavior(event);
    final MICalculationVoid proceed;
    if (isTerminating(event)) {
      proceed = terminate(event);
    }
    else if (event.isEnd() && errorOf(event).isPresent()) {
      proceed = raiseError(event, errorOf(event).get());
    }
    else {
      proceed = leave(event);
    }
    return frame -> {
      instance(frame).addThrown(event);
      record(frame, Kind.EVENT_OCCURRED, event);
      runBehavior.calculate(frame);
      proceed.calculate(frame);
    };
  }
  
  /**
   * A terminate event ends the level it is on: inside a sub-process only that sub-process, which
   * then completes regularly, on the level of the process the whole instance.
   */
  protected MICalculationVoid terminate(final ASTWFEvent event) {
    final ProcessLayout layout = iData.getProcessLayout();
    final Optional<ASTWFSubProcess> scope = layout.getScope(event);
    if (scope.isPresent()) {
      return cancelScope(scope.get());
    }
    final MICalculationVoid cancelAll = cancelAll();
    return frame -> {
      cancelAll.calculate(frame);
      layout.terminate(instance(frame));
    };
  }
  
  /**
   * An error end event interrupts the sub-process it is in. The error is caught by the boundary
   * event of that sub-process that refers to the same error; without one it is passed on to the
   * level around. An error that nobody catches ends the instance abnormally. Which levels the
   * error passes and who catches it is known when the calculation is built.
   */
  protected MICalculationVoid raiseError(final ASTWFEvent source, final String error) {
    final ProcessLayout layout = iData.getProcessLayout();
    MICalculationVoid interrupt = MICalculationVoid.NOOP_CALC;
    Optional<ASTWFSubProcess> scope = layout.getScope(source);
    while (scope.isPresent()) {
      final ASTWFSubProcess interrupted = scope.get();
      final Optional<ASTWFEvent> handler = layout.getBoundaryOwners().entrySet().stream().filter(
          entry -> entry.getValue() == interrupted && errorOf(entry.getKey()).filter(error::equals)
              .isPresent()).map(Map.Entry::getKey).findFirst();
      interrupt = interrupt.getChainedBefore(cancelActivity(interrupted));
      if (handler.isPresent()) {
        // the handler occurs: it is recorded, its behavior runs and it passes its token on
        final ElementCalculations caught = iData.getElementCalculations(handler.get());
        final MICalculationVoid throwEvent = frame -> caught.getThrowEvent().calculate(frame);
        return interrupt.getChainedBefore(throwEvent);
      }
      scope = layout.getScope(interrupted);
    }
    final MICalculationVoid cancelAll = cancelAll();
    final String reason = "The error '" + error + "' thrown by the end event '" + layout
        .getQualifiedName(source) + "' has not been caught.";
    final MICalculationVoid fail = frame -> {
      cancelAll.calculate(frame);
      layout.fail(instance(frame), reason);
    };
    return interrupt.getChainedBefore(fail);
  }
  
  /**
   * @param event the boundary event that has been triggered
   * @return the calculation that lets the event occur and tells whether it did
   */
  protected MICalculationBoolean triggerBoundaryEvent(final ASTWFEvent event) {
    final ProcessLayout layout = iData.getProcessLayout();
    final ASTWFActivity owner = layout.getBoundaryOwners().get(event);
    final ActivityPlace ownerPlace = layout.getActivityPlace(owner);
    final String name = event.getName();
    final String ownerName = owner.getName();
    final MICalculationBoolean occur;
    if (layout.isCompensation(event)) {
      occur = frame -> {
        Log.error("0xWFM9210 Boundary event '" + name
            + "' cannot be triggered, compensation is not supported.");
        return false;
      };
    }
    else {
      // interrupting: the activity is cancelled
      final MICalculationVoid cancelActivity = event.isNoninterrupt() ? MICalculationVoid.NOOP_CALC
          : cancelActivity(owner);
      final MICalculationVoid throwEvent = iData.getElementCalculations(event).getThrowEvent();
      occur = frame -> {
        cancelActivity.calculate(frame);
        throwEvent.calculate(frame);
        return true;
      };
    }
    return frame -> {
      if (!ownerPlace.isRunning(frame)) {
        Log.error("0xWFM9207 Boundary event '" + name + "' cannot be triggered, '" + ownerName
            + "' is not running.");
        return false;
      }
      return occur.calculate(frame);
    };
  }
  
  /**
   * Decides a race at an exclusive event based gateway: the alternatives that lost it are
   * withdrawn, so that exactly one branch goes on. Which gateways the winner follows and which
   * alternatives they have is known when the calculation is built; where an alternative stands is
   * read when it is executed.
   *
   * <p>Every token that arrives at the gateway is a race of its own. If a race is still open when
   * the next token arrives, the tokens of the next one wait in front of the alternatives, and they
   * stay there when the open race is decided: then the next one begins. An activity that repeats
   * wins with its first completion. It goes on with its other iterations while the next race runs,
   * and their completions decide nothing.
   *
   * @param winner the event that has been triggered or the activity that has been completed; the
   * completion is not counted yet
   */
  protected MICalculationVoid cancelEventBasedAlternatives(final ASTFlowElement winner) {
    final ProcessLayout layout = iData.getProcessLayout();
    final List<ASTFlowElement> gateways = getEventBasedGateways(winner);
    if (gateways.isEmpty()) {
      return MICalculationVoid.NOOP_CALC;
    }
    MICalculationVoid withdrawOthers = MICalculationVoid.NOOP_CALC;
    for (ASTFlowElement gateway : gateways) {
      for (SequenceFlow alternative : getAlternatives(gateway)) {
        if (alternative.getTarget() != winner) {
          withdrawOthers = withdrawOthers.getChainedBefore(withdrawAlternative(alternative));
        }
      }
    }
    if (!(winner instanceof ASTWFActivity activity)) {
      return withdrawOthers;
    }
    final ActivityPlace place = layout.getActivityPlace(activity);
    final MICalculationVoid decide = withdrawOthers;
    return frame -> {
      if (place.getIterations(frame) == 0) {
        decide.calculate(frame);
      }
    };
  }
  
  /**
   * Withdraws an alternative from a race that is decided. One that takes part is stopped. One that
   * does not take part yet has the token of the race still in front of it, and that token is
   * removed; this holds for an activity that repeats, i.e., that has won an earlier race.
   *
   * @param alternative the flow from the event based gateway to the alternative
   */
  protected MICalculationVoid withdrawAlternative(final SequenceFlow alternative) {
    final ProcessLayout layout = iData.getProcessLayout();
    final TokenPlace token = layout.getTokenPlace(alternative);
    if (alternative.getTarget() instanceof ASTWFEvent event) {
      final EventPlace place = layout.getEventPlace(event);
      return frame -> {
        if (place.isWaiting(frame)) {
          disarm(frame, place);
        }
        else {
          token.removeToken(frame);
        }
      };
    }
    if (alternative.getTarget() instanceof ASTWFActivity activity) {
      final ActivityPlace place = layout.getActivityPlace(activity);
      final MICalculationVoid cancelActivity = cancelActivity(activity);
      // completed iterations mean that it has won, but not for a sub-process whose inner flow is
      // executed: that one completes on its own, which decides nothing
      final boolean decides = !layout.isExecutedInside(activity);
      return frame -> {
        final boolean hasWonBefore = decides && place.getIterations(frame) > 0;
        if (place.isRunning(frame) && !hasWonBefore) {
          cancelActivity.calculate(frame);
        }
        else {
          token.removeToken(frame);
        }
      };
    }
    return token::removeToken;
  }
  
  /**
   * @return the flows from an exclusive event based gateway to its alternatives, one flow per
   * alternative: an element to which several flows lead takes part in a race once
   */
  protected List<SequenceFlow> getAlternatives(final ASTFlowElement gateway) {
    final Set<ASTFlowElement> targets = new HashSet<>();
    return gateway.getOutgoingsList().stream().filter(flow -> targets.add(flow.getTarget()))
        .toList();
  }
  
  /** @return the exclusive event based gateways that have the node as an alternative */
  protected List<ASTFlowElement> getEventBasedGateways(final ASTFlowElement node) {
    return node.getIncomingsList().stream().map(SequenceFlow::getSource).filter(
        this::isExclusiveEventBased).distinct().toList();
  }
  
  protected boolean isExclusiveEventBased(final ASTFlowElement node) {
    final ProcessLayout layout = iData.getProcessLayout();
    return layout.isGateway(node) && layout.gatewayType(node).isExclusiveEventBased();
  }
  
  /** Start events are alternatives: once one occurred, the others do not start this instance. */
  protected MICalculationVoid cancelAlternativeStartEvents(final ASTWFEvent event) {
    if (!event.isStart()) {
      return MICalculationVoid.NOOP_CALC;
    }
    final ProcessLayout layout = iData.getProcessLayout();
    final EventPlace[] startEvents = layout.getLevel(layout.getScope(event).orElse(null)).stream()
        .filter(node -> node instanceof ASTWFEvent other && other.isStart()).map(node -> layout
            .getEventPlace((ASTWFEvent) node)).toArray(EventPlace[]::new);
    return frame -> {
      for (EventPlace other : EventPlace.waiting(frame, startEvents)) {
        disarm(frame, other);
      }
    };
  }
  
  /* ======================================================================
   * Gateways
   * ====================================================================== */
  
  /**
   * @return whether a gateway may fire: a split as soon as a token arrives, a parallel merge when
   * every incoming flow carries a token, a complex merge when as many incoming flows carry a token
   * as it waits for, an inclusive merge when a token has arrived and no further one can arrive, an
   * exclusive merge as soon as a token arrives
   */
  protected MICalculationBoolean isGatewayEnabled(final ASTFlowElement node) {
    final ProcessLayout layout = iData.getProcessLayout();
    final List<SequenceFlow> incoming = node.getIncomingsList();
    if (incoming.isEmpty()) {
      return frame -> false; // instantiating event based gateways are not supported yet
    }
    if (!layout.isMerging(node)) {
      return hasIncomingToken(node); // one token is enough to split
    }
    final ASTGatewayType type = layout.gatewayType(node);
    final TokenPlace[] places = layout.getTokenPlaces(incoming);
    if (type.isParallel() || type.isParallelEventBased()) {
      return frame -> {
        for (TokenPlace place : places) {
          if (!place.hasToken(frame)) {
            return false; // synchronizes all branches
          }
        }
        return true;
      };
    }
    if (type.isComplex()) {
      final int required = layout.getActivationCount(node).orElse(incoming.size());
      return frame -> {
        int arrived = 0;
        for (TokenPlace place : places) {
          if (place.hasToken(frame)) {
            arrived++;
          }
        }
        return arrived >= required;
      };
    }
    if (type.isInclusive()) {
      // synchronizes the branches that were activated: waits as long as another token may arrive
      final MICalculationBoolean hasIncomingToken = hasIncomingToken(node);
      final MICalculationBoolean expectsFurtherTokens = expectsFurtherTokens(node);
      return frame -> hasIncomingToken.calculate(frame) && !expectsFurtherTokens.calculate(frame);
    }
    // exclusive merges pass the token on as soon as a branch arrives
    return hasIncomingToken(node);
  }
  
  /**
   * Decides whether an inclusive merge has to wait (BPMN 2.0.2, table 13.3): it does as long as a
   * token somewhere else in the instance can still get onto one of its incoming flows that carry
   * no token yet, unless the sequence flows can lead the same token to an incoming flow that
   * carries one already.
   *
   * <p>The standard only knows paths along sequence flows. A token can also leave an activity via a
   * boundary event, so the merge waits for what may arrive that way, too. But that a boundary event
   * leads to a flow with a token is no reason not to wait: a merge behind a task and the reminder
   * of that task still waits for the task when the reminder has arrived.
   *
   * <p>Which incoming flows can be reached from a node is decided when the calculation is built,
   * cf. {@link ProcessLayout#getTokenPlacesReachedFrom}; it only looks where the tokens are.
   */
  protected MICalculationBoolean expectsFurtherTokens(final ASTFlowElement merge) {
    final MICalculationBoolean[] waitsForTokenAt = iData.getProcessLayout().getNodes().stream()
        .filter(node -> node != merge).map(node -> waitsForTokenAt(node, merge)).flatMap(
            Optional::stream).toArray(MICalculationBoolean[]::new);
    return frame -> {
      for (MICalculationBoolean waits : waitsForTokenAt) {
        if (waits.calculate(frame)) {
          return true;
        }
      }
      return false;
    };
  }
  
  /**
   * @param node another node than the merge
   * @param merge an inclusive merge
   * @return whether the merge has to wait for a token at the node; empty if no way leads from there
   * to the merge
   */
  protected Optional<MICalculationBoolean> waitsForTokenAt(final ASTFlowElement node,
      final ASTFlowElement merge) {
    final ProcessLayout layout = iData.getProcessLayout();
    final TokenPlace[] reached = layout.getTokenPlacesReachedFrom(node, merge, true);
    if (reached.length == 0) {
      return Optional.empty();
    }
    final TokenPlace[] reachedAlongFlows = layout.getTokenPlacesReachedFrom(node, merge, false);
    final MICalculationBoolean isTokenAt = isTokenAt(node);
    return Optional.of(frame -> {
      if (!isTokenAt.calculate(frame)) {
        return false;
      }
      for (TokenPlace place : reachedAlongFlows) {
        if (place.hasToken(frame)) {
          return false; // the token may as well arrive where one has arrived already
        }
      }
      for (TokenPlace place : reached) {
        if (!place.hasToken(frame)) {
          return true;
        }
      }
      return false;
    });
  }
  
  /**
   * @return whether a token is at the node: on a flow that leads to it, in a running activity or in
   * a waiting event. The token of an open race is at the event based gateway, from where it can
   * still take every branch, and not at the alternatives.
   */
  protected MICalculationBoolean isTokenAt(final ASTFlowElement node) {
    final MICalculationBoolean hasIncomingToken = hasIncomingToken(node);
    if (isExclusiveEventBased(node)) {
      final MICalculationBoolean[] isInOpenRace = getAlternatives(node).stream().map(
          flow -> isInOpenRace(flow.getTarget())).toArray(MICalculationBoolean[]::new);
      return frame -> {
        for (MICalculationBoolean isOpen : isInOpenRace) {
          if (isOpen.calculate(frame)) {
            return true;
          }
        }
        return hasIncomingToken.calculate(frame);
      };
    }
    final ProcessLayout layout = iData.getProcessLayout();
    final boolean isAlternative = !getEventBasedGateways(node).isEmpty();
    if (node instanceof ASTWFActivity activity) {
      final ActivityPlace place = layout.getActivityPlace(activity);
      if (isAlternative) {
        // it has won its race and goes on with its other iterations
        return frame -> place.isRunning(frame) && place.getIterations(frame) > 0;
      }
      return frame -> place.isRunning(frame) || hasIncomingToken.calculate(frame);
    }
    if (node instanceof ASTWFEvent event) {
      final EventPlace place = layout.getEventPlace(event);
      return isAlternative ? frame -> false : frame -> place.isWaiting(frame) || hasIncomingToken
          .calculate(frame);
    }
    return hasIncomingToken;
  }
  
  /**
   * @param alternative an alternative of an exclusive event based gateway
   * @return whether the alternative takes part in a race that is not decided yet or has the token
   * of one in front of it
   */
  protected MICalculationBoolean isInOpenRace(final ASTFlowElement alternative) {
    final ProcessLayout layout = iData.getProcessLayout();
    final MICalculationBoolean hasIncomingToken = hasIncomingToken(alternative);
    if (alternative instanceof ASTWFActivity activity) {
      final ActivityPlace place = layout.getActivityPlace(activity);
      return frame -> place.isRunning(frame) && place.getIterations(frame) == 0 || hasIncomingToken
          .calculate(frame);
    }
    if (alternative instanceof ASTWFEvent event) {
      final EventPlace place = layout.getEventPlace(event);
      return frame -> place.isWaiting(frame) || hasIncomingToken.calculate(frame);
    }
    return hasIncomingToken;
  }
  
  /**
   * Executes a gateway; its incoming tokens have been consumed. A merge and a parallel split
   * produce a token on every outgoing flow, an exclusive split takes one flow, an inclusive and a
   * complex split take every flow whose condition holds. An event based split produces a token for
   * every one of its branches: all of them are armed, the events decide how the instance
   * continues.
   */
  protected MICalculationVoid executeGateway(final ASTFlowElement node) {
    final ProcessLayout layout = iData.getProcessLayout();
    final MICalculationVoid runBehavior = runBehavior(node);
    if (layout.isMerging(node)) {
      return runBehavior.getChainedBefore(produceTokens(node));
    }
    final ASTGatewayType type = layout.gatewayType(node);
    if (type.isParallel()) {
      return runBehavior.getChainedBefore(produceTokens(node));
    }
    if (type.isExclusive()) {
      return runBehavior.getChainedBefore(splitExclusive(node));
    }
    if (type.isInclusive() || type.isComplex()) {
      return runBehavior.getChainedBefore(splitInclusive(node));
    }
    // event based: all branches are armed, the events decide how the instance continues
    return runBehavior.getChainedBefore(type.isExclusiveEventBased() ? produceTokens(
        getAlternatives(node)) : produceTokens(node));
  }
  
  /** Takes the first outgoing flow whose condition holds, the default flow otherwise. */
  protected MICalculationVoid splitExclusive(final ASTFlowElement node) {
    final List<SequenceFlow> candidates = node.getOutgoingsList().stream().filter(flow -> !flow
        .isDefault()).toList();
    final MICalculationBoolean[] isFlowEnabled = candidates.stream().map(this::isFlowEnabled)
        .toArray(MICalculationBoolean[]::new);
    final TokenPlace[] places = iData.getProcessLayout().getTokenPlaces(candidates);
    final MICalculationVoid takeDefaultFlow = takeDefaultFlow(node);
    return frame -> {
      for (int i = 0; i < places.length; i++) {
        if (isFlowEnabled[i].calculate(frame)) {
          places[i].addToken(frame);
          return;
        }
      }
      takeDefaultFlow.calculate(frame);
    };
  }
  
  /** Takes every outgoing flow whose condition holds, the default flow if none holds. */
  protected MICalculationVoid splitInclusive(final ASTFlowElement node) {
    final List<SequenceFlow> candidates = node.getOutgoingsList().stream().filter(flow -> !flow
        .isDefault()).toList();
    final MICalculationBoolean[] isFlowEnabled = candidates.stream().map(this::isFlowEnabled)
        .toArray(MICalculationBoolean[]::new);
    final TokenPlace[] places = iData.getProcessLayout().getTokenPlaces(candidates);
    final MICalculationVoid takeDefaultFlow = takeDefaultFlow(node);
    return frame -> {
      boolean taken = false;
      for (int i = 0; i < places.length; i++) {
        if (isFlowEnabled[i].calculate(frame)) {
          places[i].addToken(frame);
          taken = true;
        }
      }
      if (!taken) {
        takeDefaultFlow.calculate(frame);
      }
    };
  }
  
  /**
   * Puts a token on the default flow of the node. A node without a default flow loses its token,
   * which is an error.
   */
  protected MICalculationVoid takeDefaultFlow(final ASTFlowElement node) {
    final Optional<SequenceFlow> defaultFlow = node.getOutgoingsList().stream().filter(
        SequenceFlow::isDefault).findFirst();
    if (defaultFlow.isPresent()) {
      final TokenPlace place = iData.getProcessLayout().getTokenPlace(defaultFlow.get());
      return place::addToken;
    }
    final String name = node.getName();
    return frame -> Log.error("0xWFM9208 No outgoing flow of '" + name
        + "' is enabled and there is no default flow. The token is lost.");
  }
  
  /* ======================================================================
   * The frame of the instance
   * ====================================================================== */
  
  /**
   * @param frame the frame a calculation of the token game is executed on
   * @return the frame as the instance it is; the token game never runs on any other frame
   */
  protected ProcessFrame instance(final MIFrame frame) {
    return (ProcessFrame) frame;
  }
  
  protected void record(final MIFrame frame, final Kind kind, final ASTFlowElement element) {
    instance(frame).record(kind, element);
  }
  
}
