/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static de.monticore.types3.SymTypeRelations.isChar;
import static de.monticore.types3.SymTypeRelations.isLong;

import de.monticore.interpreter.calculations.MICalculation;
import de.monticore.interpreter.calculations.MICalculationBoolean;
import de.monticore.interpreter.calculations.MICalculationInt;
import de.monticore.interpreter.calculations.MICalculationValue;
import de.monticore.interpreter.util.InterpreterVisitorOperatorCalculator;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueObject;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;

/**
 * The operators of expressions as the Workflow language uses them. They differ from the operators
 * of MontiCore where those yield a wrong value for the data of a process:
 *
 * <ul>
 * <li>{@code ==} and {@code !=} compare texts and other objects by their value. MontiCore compares
 * the identity of the Java objects. A text that an application hands over or that was read from a
 * database is never the same Java object as the text in the model, so {@code state == "approved"}
 * would never hold. A constant of an enumeration counts as its name, cf.
 * {@link EnumerationConstant}.
 * <li>A calculation in {@code long} whose result is not in the range of {@code int} fails.
 * MontiCore calculates whole numbers as {@code int} and yields a different number.
 * <li>A {@code char} in a text is the character. MontiCore calculates it as a number and puts the
 * number into the text.
 * </ul>
 */
public class WorkflowOperatorCalculator extends InterpreterVisitorOperatorCalculator {
  
  @Override
  protected MICalculationBoolean getEqualityBinaryCalc(final MICalculation leftCalc,
      final MICalculation rightCalc, final SymTypeExpression leftType,
      final SymTypeExpression rightType, final SymTypeExpression exprType, final String opStr,
      final BooleanBiPredicate opBoolean, final IntBiPredicate opInt,
      final DoubleBiPredicate opDouble, final BiPredicate<MCValue, MCValue> opObject) {
    final boolean equal = "==".equals(opStr);
    return super.getEqualityBinaryCalc(leftCalc, rightCalc, leftType, rightType, exprType, opStr,
        opBoolean, opInt, opDouble, (left, right) -> Objects.equals(comparable(left), comparable(
            right)) == equal);
  }
  
  /** @return the Java object that stands for the value when it is compared */
  protected static Object comparable(final MCValue value) {
    final Object object = value.asNativeObject();
    return object instanceof Enum<?> constant ? constant.name() : object;
  }
  
  @Override
  protected MICalculation getArithmeticBinaryCalc(final MICalculation leftCalc,
      final MICalculation rightCalc, final IntBinaryOperator opInt,
      final DoubleBinaryOperator opDouble, final SymTypeExpression leftType,
      final SymTypeExpression rightType, final SymTypeExpression exprType, final String opStr) {
    return super.getArithmeticBinaryCalc(leftCalc, rightCalc, isLong(exprType) ? exact(opStr, opInt)
        : opInt, opDouble, leftType, rightType, exprType, opStr);
  }
  
  /** @return the operation that fails if the result is not in the range of {@code int} */
  protected static IntBinaryOperator exact(final String opStr, final IntBinaryOperator opInt) {
    return switch (opStr) {
      case "+" -> Math::addExact;
      case "-" -> Math::subtractExact;
      case "*" -> Math::multiplyExact;
      case "/" -> Math::divideExact;
      default -> opInt;
    };
  }
  
  @Override
  public MICalculation handleMinusPrefix(final MICalculation innerCalc,
      final SymTypeExpression innerType, final SymTypeExpression exprType) {
    return isLong(exprType) ? handleMinus((MICalculationInt) frame -> 0, innerCalc, innerType,
        innerType, exprType) : super.handleMinusPrefix(innerCalc, innerType, exprType);
  }
  
  @Override
  protected MICalculationValue getPlusStringCalc(final MICalculation leftCalc,
      final MICalculation rightCalc, final SymTypeExpression leftType,
      final SymTypeExpression rightType) {
    return super.getPlusStringCalc(asPartOfText(leftCalc, leftType), asPartOfText(rightCalc,
        rightType), leftType, rightType);
  }
  
  protected static MICalculation asPartOfText(final MICalculation calculation,
      final SymTypeExpression type) {
    if (!isChar(type)) {
      return calculation;
    }
    final MICalculationInt character = calculation.asCalculationInt();
    return (MICalculationValue) frame -> new MCValueObject((char) character.calculate(frame));
  }
  
}
