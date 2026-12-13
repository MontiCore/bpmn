/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.interpreter.calculations.MICalculationInt;
import de.monticore.interpreter.frames.MIFrame;
import de.monticore.interpreter.setters.MISetterInt;

/**
 * One {@code int} slot of the frame of a process instance: its getter and its setter. Both are
 * built once, when the layout of the frame is fixed, and serve the frames of all instances.
 */
public class IntSlot {
  
  protected final MICalculationInt getter;
  
  protected final MISetterInt setter;
  
  public IntSlot(final MICalculationInt getter, final MISetterInt setter) {
    this.getter = checkNotNull(getter);
    this.setter = checkNotNull(setter);
  }
  
  public int get(final MIFrame frame) {
    return getter.calculate(frame);
  }
  
  public void set(final MIFrame frame, final int value) {
    setter.set(frame, value);
  }
  
  /**
   * Increases the value of the slot by one. A slot counts up to {@link Integer#MAX_VALUE}; one
   * more is an {@link ArithmeticException} and leaves the slot as it is, the value never wraps.
   *
   * @return the value of the slot after it has been increased by one
   */
  public int increment(final MIFrame frame) {
    final int value = Math.addExact(get(frame), 1);
    set(frame, value);
    return value;
  }
  
}
