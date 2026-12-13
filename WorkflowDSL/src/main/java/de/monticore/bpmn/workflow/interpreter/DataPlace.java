/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.interpreter.calculations.MICalculationBoolean;
import de.monticore.interpreter.calculations.MICalculationValue;
import de.monticore.interpreter.frames.MIFrame;
import de.monticore.interpreter.setters.MISetter;
import de.monticore.interpreter.setters.MISetterBoolean;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValue;

/**
 * Where one data object lies in the frame of a process instance: the slot of its value and a slot
 * that tells whether it has a value. A frame has no notion of "not set", so that is a slot of its
 * own.
 */
public class DataPlace {
  
  protected final VariableSymbol variable;
  
  protected final MICalculationValue getter;
  
  protected final MISetter setter;
  
  protected final MICalculationBoolean assigned;
  
  protected final MISetterBoolean setAssigned;
  
  public DataPlace(final VariableSymbol variable, final MICalculationValue getter,
      final MISetter setter, final MICalculationBoolean assigned,
      final MISetterBoolean setAssigned) {
    this.variable = checkNotNull(variable);
    this.getter = checkNotNull(getter);
    this.setter = checkNotNull(setter);
    this.assigned = checkNotNull(assigned);
    this.setAssigned = checkNotNull(setAssigned);
  }
  
  public VariableSymbol getVariable() { return variable; }
  
  /** @return the value in the slot of the data object, whether or not it counts as assigned */
  public MCValue getValue(final MIFrame frame) {
    return getter.calculate(frame);
  }
  
  /** Writes the value of the data object; from now on it has a value. */
  public void setValue(final MIFrame frame, final MCValue value) {
    setter.set(frame, value);
    setAssigned.set(frame, true);
  }
  
  /** @return whether the data object has a value */
  public boolean isAssigned(final MIFrame frame) {
    return assigned.calculate(frame);
  }
  
  /** Lets the data object count as having a value without writing one. */
  public void markAssigned(final MIFrame frame) {
    setAssigned.set(frame, true);
  }
  
}
