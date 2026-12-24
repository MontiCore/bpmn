/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import de.monticore.values.MCValueObject;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A constant of an enumeration that is defined by a model, e.g., {@code OrderStatus.PAID}.
 *
 * <p>Which Java enumeration represents the type is decided by the application, and it may as well
 * hand over a constant as a text, e.g., from JSON. The interpreter therefore only has the name of
 * the constant. It is equal to every Java constant and to every text of that name.
 */
public class EnumerationConstant extends MCValueObject {
  
  public EnumerationConstant(final String name) {
    super(name);
  }
  
  /**
   * @param type the type that a Java method expects
   * @return the constant of that name if the type is a Java enumeration that has one, the name if
   * it is {@code String}; empty for any other type, e.g., for the {@code Object} that
   * {@code List#contains} expects, because it does not tell what the list consists of
   */
  public Optional<Object> as(final Class<?> type) {
    if (type == String.class) {
      return Optional.of(value);
    }
    return type.isEnum() ? Stream.of((Object[]) type.getEnumConstants()).filter(
        constant -> ((Enum<?>) constant).name().equals(value)).findFirst() : Optional.empty();
  }
  
  @Override
  public String printType() { return "EnumerationConstant"; }
  
}
