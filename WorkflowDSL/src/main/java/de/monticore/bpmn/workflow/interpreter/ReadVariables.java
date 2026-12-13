/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.interpreter.frames.MIFrame;
import java.util.ArrayList;
import java.util.List;

/**
 * The data objects an expression deals with: those it needs a value of and those it assigns to. A
 * data object the expression assigns to gets its value from the expression; it is no data object
 * the expression reads, even if it occurs on the right-hand side as well.
 */
public class ReadVariables {
  
  protected final DataPlace[] read;
  
  protected final DataPlace[] targets;
  
  public ReadVariables(final List<DataPlace> read, final List<DataPlace> targets) {
    this.read = checkNotNull(read).toArray(DataPlace[]::new);
    this.targets = checkNotNull(targets).toArray(DataPlace[]::new);
  }
  
  /**
   * Looks at the data objects before the expression is evaluated. The data objects the expression
   * assigns to count as assigned from now on, whether or not the evaluation succeeds.
   *
   * @param frame the frame of an instance
   * @return the names of the data objects that the expression reads although they have no value
   */
  public List<String> missing(final MIFrame frame) {
    for (DataPlace target : targets) {
      target.markAssigned(frame);
    }
    final List<String> missing = new ArrayList<>();
    for (DataPlace place : read) {
      if (!place.isAssigned(frame)) {
        missing.add(place.getVariable().getName());
      }
    }
    return missing;
  }
  
}
