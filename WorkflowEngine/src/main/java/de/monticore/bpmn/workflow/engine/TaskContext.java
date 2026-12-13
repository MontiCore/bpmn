/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What a {@link TaskHandler} knows about the task it performs: the instance, the process, the
 * activity and the values of the data objects. The handler hands the values that the task produces
 * back through {@link #setVariable(String, Object)}; the engine gives them to the data objects
 * when it completes the task.
 *
 * <p>The values are the ones {@link ProcessEngine#getVariables(String)} would give at this point
 * of the call: a {@code Boolean}, an {@code Integer}, a {@code Double}, a {@code String} or the
 * object of the application that the data object refers to.
 */
public class TaskContext {
  
  protected final String instanceId;
  
  protected final String processName;
  
  protected final String activityName;
  
  /** The values of the data objects when the handler is called. */
  protected final Map<String, Object> variables;
  
  /** The values the handler set, in the order it set them. */
  protected final Map<String, Object> changes = new LinkedHashMap<>();
  
  /**
   * @param instanceId the id of the instance
   * @param processName the name of its process
   * @param activityName the name of the activity in the model, qualified for an activity inside a
   * sub-process
   * @param variables the current values of the data objects that have one, by their names
   */
  public TaskContext(final String instanceId, final String processName, final String activityName,
      final Map<String, Object> variables) {
    this.instanceId = Objects.requireNonNull(instanceId);
    this.processName = Objects.requireNonNull(processName);
    this.activityName = Objects.requireNonNull(activityName);
    this.variables = new LinkedHashMap<>(variables);
  }
  
  public String getInstanceId() { return instanceId; }
  
  public String getProcessName() { return processName; }
  
  /** @return the name of the activity in the model, e.g., {@code Shipping.Pack} */
  public String getActivityName() {
    return activityName;
  }
  
  /**
   * @param name the name of a data object
   * @return its value: the one the handler set, otherwise the one it had when the handler was
   * called; {@code null} if it has none
   */
  public Object getVariable(final String name) {
    return changes.containsKey(name) ? changes.get(name) : variables.get(name);
  }
  
  /**
   * @return the values of the data objects that have one, including the ones the handler set, by
   * their names; the map cannot be changed
   */
  public Map<String, Object> getVariables() {
    final Map<String, Object> result = new LinkedHashMap<>(variables);
    result.putAll(changes);
    return Collections.unmodifiableMap(result);
  }
  
  /**
   * Hands over a value that the task produced. The engine gives it to the data object when it
   * completes the task, as if the application had passed it to {@link ProcessEngine#completeTask}.
   *
   * @param name the name of a data object of the process
   * @param value a value that fits the type of the data object
   */
  public void setVariable(final String name, final Object value) {
    changes.put(Objects.requireNonNull(name), value);
  }
  
  /** @return the values the handler set, in the order it set them; the map cannot be changed */
  public Map<String, Object> getChanges() {
    return Collections.unmodifiableMap(changes);
  }
  
}
