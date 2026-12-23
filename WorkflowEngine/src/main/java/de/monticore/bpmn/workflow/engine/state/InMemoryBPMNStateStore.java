/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Keeps the state of the engine in memory. It is the default and sufficient for tests and for an
 * engine without a database.
 *
 * <p>The store behaves like a database as far as the engine can tell: it stores a copy of what is
 * saved and hands out a copy of what it stores. So nobody changes the stored state by changing an
 * object, and a call of the engine that fails leaves the stored state as it was. An object of the
 * application that a value refers to is not copied, the store only keeps the reference.
 *
 * <p>In one respect it does more than a database: it returns the instances, the definitions and
 * the parts of an instance in the order in which they were saved. {@link BPMNStateStore} does not
 * promise that, and the engine does not rely on it.
 *
 * <p>Its methods are synchronized, so that it can be read while another thread uses the engine.
 */
public class InMemoryBPMNStateStore implements BPMNStateStore {
  
  /** The stored versions by their id, in the order they were stored first. */
  protected final Map<String, BPMNDefinition> definitions = new LinkedHashMap<>();
  
  /** The stored instances by their id, in the order they were stored first. */
  protected final Map<String, BPMNInstance> instances = new LinkedHashMap<>();
  
  @Override
  public synchronized void saveDefinition(final BPMNDefinition definition) {
    Objects.requireNonNull(definition.getProcessModelName());
    definitions.put(definition.getId(), definition.copy());
  }
  
  @Override
  public synchronized Optional<BPMNDefinition> findDefinition(final String processName,
      final int version) {
    return Optional.ofNullable(definitions.get(processName + ":" + version)).map(
        BPMNDefinition::copy);
  }
  
  @Override
  public synchronized Optional<BPMNDefinition> findLatestDefinition(final String processName) {
    return definitions.values().stream().filter(definition -> definition.getProcessModelName()
        .equals(processName)).max(Comparator.comparingInt(BPMNDefinition::getVersion)).map(
            BPMNDefinition::copy);
  }
  
  @Override
  public synchronized List<BPMNDefinition> findDefinitions() {
    final List<BPMNDefinition> result = new ArrayList<>();
    definitions.values().forEach(definition -> result.add(definition.copy()));
    return result;
  }
  
  /**
   * {@inheritDoc}
   *
   * @throws IllegalArgumentException if the definition of the instance has not been stored
   */
  @Override
  public synchronized void saveInstance(final BPMNInstance instance) {
    Objects.requireNonNull(instance.getInstanceId());
    Objects.requireNonNull(instance.getDefinition(), "An instance refers to its definition.");
    final String definitionId = instance.getDefinition().getId();
    if (!definitions.containsKey(definitionId)) {
      throw new IllegalArgumentException("The definition '" + definitionId + "' of the instance '"
          + instance.getInstanceId() + "' has not been stored.");
    }
    final BPMNInstance copy = instance.copy();
    // the stored instance refers to the stored definition, not to an object of the caller
    copy.setDefinition(definitions.get(definitionId));
    instances.put(copy.getInstanceId(), copy);
  }
  
  @Override
  public synchronized Optional<BPMNInstance> findInstance(final String instanceId) {
    return Optional.ofNullable(instances.get(instanceId)).map(this::handOut);
  }
  
  @Override
  public synchronized List<BPMNInstance> findInstances() {
    final List<BPMNInstance> result = new ArrayList<>();
    instances.values().forEach(instance -> result.add(handOut(instance)));
    return result;
  }
  
  /**
   * @param stored an instance as the store holds it
   * @return a copy of it that refers to a copy of its definition as the store holds it now
   */
  protected BPMNInstance handOut(final BPMNInstance stored) {
    final BPMNInstance copy = stored.copy();
    // looked up again, because the definition can have been saved anew since the instance was
    copy.setDefinition(definitions.get(stored.getDefinition().getId()).copy());
    return copy;
  }
  
}
