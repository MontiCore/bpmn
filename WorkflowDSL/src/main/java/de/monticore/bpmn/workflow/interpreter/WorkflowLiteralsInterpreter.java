/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import de.monticore.interpreter.util.InterpreterDataForBasicSymbols;
import de.monticore.literals.mccommonliterals._ast.ASTBasicLongLiteral;
import de.monticore.literals.mccommonliterals.interpreter.MCCommonLiteralsInterpreter;

/**
 * The interpreter for literals as the Workflow language uses it: an expression with a literal such
 * as {@code 3000000000L}, which is not in the range of {@code int}, cannot be evaluated. The
 * handler of MontiCore only warns and calculates with a different number.
 */
public class WorkflowLiteralsInterpreter extends MCCommonLiteralsInterpreter {
  
  public WorkflowLiteralsInterpreter(final InterpreterDataForBasicSymbols iData) {
    super(iData);
  }
  
  @Override
  public void traverse(final ASTBasicLongLiteral node) {
    ModelObjectAccess.toInt(node.getValue());
    super.traverse(node);
  }
  
}
