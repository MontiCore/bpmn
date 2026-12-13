/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.util.Objects;
import java.util.Optional;

/**
 * The value of a data object of a process instance, cf. the class {@code BPMNValue} of the class
 * diagrams {@code BPMNState} and {@code BPMNObjectValue}.
 *
 * <p>A value has at most one of its five parts. The parts for {@code boolean}, {@code int},
 * {@code double} and texts hold the value itself. The part for objects holds a reference: an
 * object of the application is not copied, the instance only refers to it. A value without any
 * part says that the data object counts as assigned but holds nothing.
 *
 * <p>The class is the union of two diagrams. {@code BPMNState} declares the name and the four
 * parts that hold a value; a generator for a relational database can map each of them to a column.
 * {@code BPMNObjectValue} adds the reference to an object in its general form, which no generator
 * can map. An application that generates its persistence therefore replaces that second diagram by
 * one of its own with a typed reference per class of the application; its store translates between
 * those references and {@link #getObjectVal()}.
 */
public class BPMNValue {
  
  /** The name of the data object in the model. */
  protected String name;
  
  protected Optional<Boolean> booleanVal = Optional.empty();
  
  protected Optional<Integer> intVal = Optional.empty();
  
  protected Optional<Double> doubleVal = Optional.empty();
  
  protected Optional<String> stringVal = Optional.empty();
  
  /** A reference to an object of the application, cf. the class diagram {@code BPMNObjectValue}. */
  protected Optional<Object> objectVal = Optional.empty();
  
  public BPMNValue() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNValue(final String name) {
    this.name = name;
  }
  
  public String getName() { return name; }
  
  public void setName(final String name) { this.name = name; }
  
  public Optional<Boolean> getBooleanVal() { return booleanVal; }
  
  public void setBooleanVal(final Optional<Boolean> booleanVal) {
    this.booleanVal = Objects.requireNonNull(booleanVal);
  }
  
  public Optional<Integer> getIntVal() { return intVal; }
  
  public void setIntVal(final Optional<Integer> intVal) {
    this.intVal = Objects.requireNonNull(intVal);
  }
  
  public Optional<Double> getDoubleVal() { return doubleVal; }
  
  public void setDoubleVal(final Optional<Double> doubleVal) {
    this.doubleVal = Objects.requireNonNull(doubleVal);
  }
  
  public Optional<String> getStringVal() { return stringVal; }
  
  public void setStringVal(final Optional<String> stringVal) {
    this.stringVal = Objects.requireNonNull(stringVal);
  }
  
  public Optional<Object> getObjectVal() { return objectVal; }
  
  public void setObjectVal(final Optional<Object> objectVal) {
    this.objectVal = Objects.requireNonNull(objectVal);
  }
  
  /**
   * @return a value with the same attributes that is independent of this one. An object of the
   * application is not copied: the copy refers to the same object.
   */
  public BPMNValue copy() {
    final BPMNValue copy = new BPMNValue(name);
    copy.booleanVal = booleanVal;
    copy.intVal = intVal;
    copy.doubleVal = doubleVal;
    copy.stringVal = stringVal;
    copy.objectVal = objectVal;
    return copy;
  }
  
  @Override
  public String toString() {
    final StringBuilder parts = new StringBuilder();
    booleanVal.ifPresent(value -> parts.append(" boolean ").append(value));
    intVal.ifPresent(value -> parts.append(" int ").append(value));
    doubleVal.ifPresent(value -> parts.append(" double ").append(value));
    stringVal.ifPresent(value -> parts.append(" String ").append(value));
    objectVal.ifPresent(value -> parts.append(" object ").append(value));
    return "BPMNValue[" + name + (parts.length() == 0 ? " without a value" : parts) + "]";
  }
  
}
