/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.util.List;
import java.util.Optional;

/**
 * Where the engine keeps its state, i.e., the objects of the class diagram {@code BPMNState}: the
 * deployed versions of the process models and the process instances.
 *
 * <p>The engine holds no state between two calls, everything it needs is in the store. That is
 * what makes the state durable: an engine can be replaced by a new one over the same store at any
 * point and the instances continue where they were. Replace the store to keep the state in a
 * database; {@link InMemoryBPMNStateStore} is the default.
 *
 * <p>An instance is stored together with what belongs to it, i.e., its tokens, its values, its log
 * and its deadlines, and with a reference to its definition. The engine saves an instance once per
 * call: after a call that succeeded the instance as it is now, after a call that failed the
 * instance as it was stored with one further log entry. A store that keeps the state in a database
 * makes one save one transaction.
 *
 * <p>What a store hands out must be independent of what it holds: the engine changes an instance
 * that it found and only {@link #saveInstance(BPMNInstance)} makes the change permanent. Otherwise
 * a call that fails would leave its traces in the stored state. An object of the application that a
 * value refers to is the exception: the store keeps and hands out the reference.
 *
 * <p>A store keeps rows, not lists. It need not hand out the tokens, the values, the log and the
 * deadlines of an instance in the order in which they were saved, and the engine does not rely on
 * the order in which {@link #findInstances()} and {@link #findDefinitions()} return their results.
 * What has an order carries it as an attribute, cf. {@link BPMNInstance}.
 */
public interface BPMNStateStore {
  
  /**
   * Stores a version of a process model; a version that is stored already is replaced.
   *
   * @param definition the version, identified by the name of its process and its version
   */
  void saveDefinition(BPMNDefinition definition);
  
  /**
   * @param processName the name of a process
   * @param version one of its versions
   * @return that version, empty if it has not been stored
   */
  Optional<BPMNDefinition> findDefinition(String processName, int version);
  
  /**
   * @param processName the name of a process
   * @return the version of the process with the highest number, empty if there is none
   */
  Optional<BPMNDefinition> findLatestDefinition(String processName);
  
  /** @return all versions of all processes, in an order that is up to the store */
  List<BPMNDefinition> findDefinitions();
  
  /**
   * Stores an instance with its tokens, its values, its log and its deadlines; an instance that is
   * stored already is replaced as a whole.
   *
   * @param instance the instance, identified by its id; its definition has been stored before
   */
  void saveInstance(BPMNInstance instance);
  
  /**
   * @param instanceId the id of an instance
   * @return the instance as it has been saved the last time, empty if there is none
   */
  Optional<BPMNInstance> findInstance(String instanceId);
  
  /** @return all instances, in an order that is up to the store */
  List<BPMNInstance> findInstances();
  
}
