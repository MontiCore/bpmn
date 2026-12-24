/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static de.monticore.types3.SymTypeRelations.isBoolean;
import static de.monticore.types3.SymTypeRelations.normalize;
import static de.monticore.types3.SymTypeRelations.numericPromotion;
import static de.monticore.types3.TypeCheck3.typeOf;

import de.monticore.expressions.commonexpressions._ast.ASTConditionalExpression;
import de.monticore.expressions.commonexpressions._ast.ASTDivideExpression;
import de.monticore.expressions.commonexpressions._ast.ASTInfixExpression;
import de.monticore.expressions.commonexpressions._ast.ASTMinusExpression;
import de.monticore.expressions.commonexpressions._ast.ASTModuloExpression;
import de.monticore.expressions.commonexpressions._ast.ASTMultExpression;
import de.monticore.expressions.commonexpressions._ast.ASTPlusExpression;
import de.monticore.expressions.commonexpressions.interpreter.CommonExpressionsInterpreter;
import de.monticore.expressions.expressionsbasis._ast.ASTExpression;
import de.monticore.expressions.interpreter.util.InterpreterOperatorTraverser.BinaryOperationHandler;
import de.monticore.interpreter.calculations.MICalculation;
import de.monticore.interpreter.calculations.MICalculationBoolean;
import de.monticore.interpreter.util.InterpreterDataForBasicSymbols;
import de.monticore.types.check.SymTypeExpression;
import java.util.ArrayList;
import java.util.List;

/**
 * The interpreter for common expressions as the Workflow language uses it:
 *
 * <ul>
 * <li>Field accesses and method calls also work on objects whose type is defined by a model instead
 * of a Java class, cf. {@link ModelObjectAccessHandler}.
 * <li>The operators calculate as {@link WorkflowOperatorCalculator} describes it.
 * <li>Operators of the same priority are calculated from left to right, as the MontiCore handbook
 * defines it: "d-e+f is equal to (d-e)+f". The parser groups {@code d-e+f} as {@code d-(e+f)},
 * because it gives every operator a priority of its own. Brackets are nodes of their own, so what
 * the parser has grouped can be told from what the model groups.
 * </ul>
 */
public class WorkflowCommonExpressionsInterpreter extends CommonExpressionsInterpreter {
  
  public WorkflowCommonExpressionsInterpreter(final InterpreterDataForBasicSymbols iData) {
    super(iData);
    this.symbolAccessHandler = new ModelObjectAccessHandler();
    this.opCalculator = new WorkflowOperatorCalculator();
  }
  
  @Override
  public void traverse(final ASTPlusExpression node) {
    if (!calculatedFromLeftToRight(node)) {
      super.traverse(node);
    }
  }
  
  @Override
  public void traverse(final ASTMinusExpression node) {
    if (!calculatedFromLeftToRight(node)) {
      super.traverse(node);
    }
  }
  
  @Override
  public void traverse(final ASTMultExpression node) {
    if (!calculatedFromLeftToRight(node)) {
      super.traverse(node);
    }
  }
  
  @Override
  public void traverse(final ASTDivideExpression node) {
    if (!calculatedFromLeftToRight(node)) {
      super.traverse(node);
    }
  }
  
  @Override
  public void traverse(final ASTModuloExpression node) {
    if (!calculatedFromLeftToRight(node)) {
      super.traverse(node);
    }
  }
  
  /**
   * Calculates operators of the same priority from left to right if the parser has grouped them
   * from the right.
   *
   * @return whether that was the case
   */
  protected boolean calculatedFromLeftToRight(final ASTInfixExpression node) {
    if (!haveSamePriority(node, node.getRight())) {
      return false;
    }
    final List<ASTExpression> operands = new ArrayList<>();
    final List<ASTInfixExpression> operators = new ArrayList<>();
    collect(node, operands, operators);
    
    // all operands are numbers: a text can only be part of a chain that consists of '+' alone, and
    // the parser groups that from the left
    SymTypeExpression type = normalize(typeOf(operands.get(0)));
    MICalculation result = calculationOf(operands.get(0));
    for (int i = 0; i < operators.size(); i++) {
      final ASTExpression operand = operands.get(i + 1);
      final SymTypeExpression operandType = normalize(typeOf(operand));
      final SymTypeExpression resultType = numericPromotion(type, operandType);
      result = handlerOf(operators.get(i)).getCalc(result, calculationOf(operand), type,
          operandType, resultType);
      type = resultType;
    }
    iData.putCalculation(result);
    return true;
  }
  
  /** Collects the operands and the operators of a chain in the order of the text. */
  protected void collect(final ASTInfixExpression operator, final List<ASTExpression> operands,
      final List<ASTInfixExpression> operators) {
    collectOperand(operator, operator.getLeft(), operands, operators);
    operators.add(operator);
    collectOperand(operator, operator.getRight(), operands, operators);
  }
  
  protected void collectOperand(final ASTInfixExpression operator, final ASTExpression operand,
      final List<ASTExpression> operands, final List<ASTInfixExpression> operators) {
    if (haveSamePriority(operator, operand)) {
      collect((ASTInfixExpression) operand, operands, operators);
    }
    else {
      operands.add(operand);
    }
  }
  
  protected static boolean haveSamePriority(final ASTInfixExpression operator,
      final ASTExpression operand) {
    return isSum(operator) && isSum(operand) || isProduct(operator) && isProduct(operand);
  }
  
  protected static boolean isSum(final Object node) {
    return node instanceof ASTPlusExpression || node instanceof ASTMinusExpression;
  }
  
  protected static boolean isProduct(final Object node) {
    return node instanceof ASTMultExpression || node instanceof ASTDivideExpression
        || node instanceof ASTModuloExpression;
  }
  
  protected MICalculation calculationOf(final ASTExpression node) {
    node.accept(getTraverser());
    return iData.popCalculation();
  }
  
  protected BinaryOperationHandler handlerOf(final ASTInfixExpression operator) {
    return switch (operator) {
      case ASTPlusExpression plus -> opCalculator::handlePlus;
      case ASTMinusExpression minus -> opCalculator::handleMinus;
      case ASTMultExpression mult -> opCalculator::handleMultiply;
      case ASTDivideExpression divide -> opCalculator::handleDivide;
      default -> opCalculator::handleModulo;
    };
  }
  
  /**
   * {@code a ? b : c ? d : e} means {@code a ? b : (c ? d : e)}, but the parser groups it as
   * {@code (a ? b : c) ? d : e}. The type check accepts that only if {@code b} and {@code c} are
   * truth values; {@code d} and {@code e} have to be truth values as well then.
   */
  @Override
  public void traverse(final ASTConditionalExpression node) {
    if (!(node.getCondition() instanceof ASTConditionalExpression)) {
      super.traverse(node);
      return;
    }
    if (!isBoolean(normalize(typeOf(node)))) {
      throw new IllegalStateException("'a ? b : c ? d : e' means 'a ? b : (c ? d : e)', but only"
          + " some of the results are truth values. Brackets are missing.");
    }
    MICalculationBoolean result = calculationOf(node.getFalseExpression()).asCalculationBoolean();
    ASTExpression rest = node;
    while (rest instanceof ASTConditionalExpression group) {
      // what the parser took for the last part of the group before is the condition of this one
      final ASTExpression condition = group
          .getCondition() instanceof ASTConditionalExpression before ? before.getFalseExpression()
              : group.getCondition();
      result = conditional(calculationOf(condition).asCalculationBoolean(), calculationOf(group
          .getTrueExpression()).asCalculationBoolean(), result);
      rest = group.getCondition();
    }
    iData.putCalculation(result);
  }
  
  protected static MICalculationBoolean conditional(final MICalculationBoolean condition,
      final MICalculationBoolean ifTrue, final MICalculationBoolean ifFalse) {
    return frame -> condition.calculate(frame) ? ifTrue.calculate(frame) : ifFalse.calculate(frame);
  }
  
}
