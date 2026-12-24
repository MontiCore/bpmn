/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import de.monticore.expressions.expressionsbasis.interpreter.ExpressionsBasisInterpreter;
import de.monticore.interpreter.util.InterpreterDataForBasicSymbols;

/**
 * The interpreter for names in expressions as the Workflow language uses it: a name can also be a
 * constant that is imported from an enumeration of a model, cf. {@link ModelObjectAccessHandler}.
 */
public class WorkflowExpressionsBasisInterpreter extends ExpressionsBasisInterpreter {
  
  public WorkflowExpressionsBasisInterpreter(final InterpreterDataForBasicSymbols iData) {
    super(iData);
    this.symbolAccessHandler = new ModelObjectAccessHandler();
  }
  
}
