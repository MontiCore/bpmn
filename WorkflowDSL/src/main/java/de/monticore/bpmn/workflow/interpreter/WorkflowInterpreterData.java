/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.expressions.expressionsbasis._ast.ASTExpression;
import de.monticore.interpreter.calculations.MICalculation;
import de.monticore.interpreter.calculations.MICalculationValue;
import de.monticore.interpreter.calculations.MICalculationVoid;
import de.monticore.interpreter.frames.MIFrame;
import de.monticore.interpreter.util.InterpreterDataForBasicSymbols;
import de.monticore.values.MCValue;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * The data that the handlers of a Workflow interpreter share. In addition to what the expression
 * handlers of MontiCore exchange, it keeps what {@link WorkflowInterpreter} derives from the
 * process: the layout, the register of the calculations per flow node, the calculation that lets
 * the process run, and what is known about the expressions of the process. It also passes on what
 * the handler needs of the interpreter it builds for, cf. {@link #getCalculateWithCatch()}.
 *
 * <p>All of this belongs to the interpreter and is needed as long as it lives, so
 * {@link #reset()} keeps it.
 */
public class WorkflowInterpreterData extends InterpreterDataForBasicSymbols {
  
  protected static final String NOT_TRAVERSED = "The process has to be traversed first.";
  
  protected ProcessLayout processLayout;
  
  protected MICalculationVoid propagate;
  
  /** Executes a calculation the way the interpreter does that the handlers build for. */
  protected BiFunction<MICalculation, MIFrame, MCValue> calculateWithCatch;
  
  /** The register of the calculations per flow node of the process. */
  protected final Map<ASTFlowElement, ElementCalculations> elementCalculations =
      new IdentityHashMap<>();
  
  /** Whether the register is final, cf. {@link #sealElementCalculations()}. */
  protected boolean elementCalculationsSealed = false;
  
  /** The data objects an expression reads and assigns to, per expression that has been built. */
  protected final Map<ASTExpression, ReadVariables> readVariables = new IdentityHashMap<>();
  
  /** The guarded evaluation per expression that has been built. */
  protected final Map<ASTExpression, MICalculationValue> evaluations = new IdentityHashMap<>();
  
  public boolean isPresentProcessLayout() { return processLayout != null; }
  
  public ProcessLayout getProcessLayout() {
    checkState(processLayout != null, NOT_TRAVERSED);
    return processLayout;
  }
  
  public void setProcessLayout(final ProcessLayout processLayout) {
    this.processLayout = checkNotNull(processLayout);
  }
  
  /** @return the calculation that fires everything the process can execute on its own */
  public MICalculationVoid getPropagate() {
    checkState(propagate != null, NOT_TRAVERSED);
    return propagate;
  }
  
  public void setPropagate(final MICalculationVoid propagate) {
    this.propagate = checkNotNull(propagate);
  }
  
  /**
   * @return the way the interpreter executes a calculation whose failure is a value: it returns the
   * value of the calculation and, if the calculation throws, an error value. It is
   * {@code AbstractInterpreter#calculateWithCatch} of the interpreter, which a handler cannot call.
   */
  public BiFunction<MICalculation, MIFrame, MCValue> getCalculateWithCatch() {
    checkState(calculateWithCatch != null, "The interpreter has to hand its way of executing a"
        + " calculation to the shared data before the process is traversed.");
    return calculateWithCatch;
  }
  
  public void setCalculateWithCatch(
      final BiFunction<MICalculation, MIFrame, MCValue> calculateWithCatch) {
    this.calculateWithCatch = checkNotNull(calculateWithCatch);
  }
  
  // ----------------------------------------------------------- flow nodes
  
  /** Opens the entry of a flow node in the register; its handler fills it. */
  public void addElementCalculations(final ASTFlowElement node) {
    checkState(!elementCalculationsSealed, ElementCalculations.SEALED);
    elementCalculations.put(checkNotNull(node), new ElementCalculations());
  }
  
  public boolean isPresentElementCalculations(final ASTFlowElement node) {
    return elementCalculations.containsKey(node);
  }
  
  /**
   * @param node a flow node of the process
   * @return its entry in the register; it is complete once the process has been traversed
   */
  public ElementCalculations getElementCalculations(final ASTFlowElement node) {
    checkArgument(elementCalculations.containsKey(node), "'%s' is no flow node of the process.",
        node.getName());
    return elementCalculations.get(node);
  }
  
  /**
   * Makes the register final, at the end of the traversal of the process: no entry can be added
   * and no calculation of an entry can be replaced anymore. The behavior of a flow node stays
   * writable, cf. {@link ElementCalculations#seal()}.
   */
  public void sealElementCalculations() {
    elementCalculationsSealed = true;
    elementCalculations.values().forEach(ElementCalculations::seal);
  }
  
  // ------------------------------------------------------------ expressions
  
  public boolean isPresentReadVariables(final ASTExpression expression) {
    return readVariables.containsKey(expression);
  }
  
  public ReadVariables getReadVariables(final ASTExpression expression) {
    checkArgument(readVariables.containsKey(expression), "The expression has not been built.");
    return readVariables.get(expression);
  }
  
  public void putReadVariables(final ASTExpression expression, final ReadVariables read) {
    readVariables.put(checkNotNull(expression), checkNotNull(read));
  }
  
  public boolean isPresentEvaluation(final ASTExpression expression) {
    return evaluations.containsKey(expression);
  }
  
  public MICalculationValue getEvaluation(final ASTExpression expression) {
    checkArgument(evaluations.containsKey(expression), "The expression has not been built.");
    return evaluations.get(expression);
  }
  
  public void putEvaluation(final ASTExpression expression, final MICalculationValue evaluation) {
    evaluations.put(checkNotNull(expression), checkNotNull(evaluation));
  }
  
  /** Forgets what is known about an expression, so that it would be built again. */
  public void removeExpression(final ASTExpression expression) {
    readVariables.remove(expression);
    evaluations.remove(expression);
  }
  
  // ---------------------------------------------------------------- handlers
  
  /**
   * Restores what the handlers exchange to the state before a traversal that is nested in another
   * one: it forgets the calculation and the setter that the nested traversal left behind and
   * removes the frame layouts that it left on the stack. Unlike {@link #reset()} it keeps the
   * frame layouts of the traversal around it. Called before the nested traversal, with the depth
   * the stack has then, it only forgets a calculation and a setter.
   *
   * <p>This is the one place that depends on the inner workings of the data object of the
   * framework, which offers no way to drop a pending setter or to end a nested traversal.
   *
   * @param depth the size of the stack of the frame layouts before the nested traversal
   */
  public void restore(final int depth) {
    calculation = null;
    setter = null;
    checkState(frameLayoutStack.size() >= depth, "A nested traversal removed a frame layout of the"
        + " traversal around it: %s are left of %s. The interpreter is misconfigured.",
        frameLayoutStack.size(), depth);
    frameLayoutStack.setSize(depth);
  }
  
}
