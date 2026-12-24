/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import de.monticore.expressions.assignmentexpressions.interpreter.AssignmentExpressionsInterpreter;
import de.monticore.interpreter.util.InterpreterDataForBasicSymbols;

/**
 * The interpreter for assignments as the Workflow language uses it: {@code a += b} calculates like
 * {@code a + b}, cf. {@link WorkflowOperatorCalculator}.
 */
public class WorkflowAssignmentExpressionsInterpreter extends AssignmentExpressionsInterpreter {
  
  public WorkflowAssignmentExpressionsInterpreter(final InterpreterDataForBasicSymbols iData) {
    super(iData);
    this.opCalculator = new WorkflowOperatorCalculator();
  }
  
}
