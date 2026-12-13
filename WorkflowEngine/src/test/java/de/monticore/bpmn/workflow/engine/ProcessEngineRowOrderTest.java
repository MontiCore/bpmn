/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The engine does not depend on the order in which a store returns its rows. A store that is
 * generated from the class diagram does not keep the order of the tokens, the values, the log
 * entries and the deadlines of an instance: after a reload they come in the order of their database
 * ids, and no order is guaranteed. What has an order therefore carries it as an attribute, and the
 * engine orders by content wherever an order matters.
 *
 * <p>Every scenario of {@link ProcessEngineRestartTest} runs here once with one engine over the
 * store in memory and, for each of several seeds, with a new engine before every call over a store
 * that shuffles whatever it hands out. Both runs are compared after every call.
 */
public class ProcessEngineRowOrderTest extends ProcessEngineRestartTest {
  
  @Override
  protected List<BPMNStateStore> newStores() {
    return shufflingStores();
  }
  
  /** Without this the other tests of this class would say nothing. */
  @Test
  public void testTheStoreOfTheseTestsReturnsItsRowsInChangingOrders() {
    for (BPMNStateStore store : newStores()) {
      final ProcessEngine engine = new ProcessEngine(store).withClock(new MovableClock(START));
      engine.deploy(ORDER_V1);
      engine.deploy(ORDER_V2);
      engine.deploy(corpus("K17TerminateProcess"));
      engine.start("Order", Map.of("amount", 150));
      engine.start("Order", Map.of("amount", 5));
      final String id = engine.start("K17TerminateProcess").getInstanceId();
      engine.triggerEvent(id, "Gate");
      final String stored = describe(engine.findInstance(id).orElseThrow());
      
      final Set<String> tokens = new HashSet<>();
      final Set<String> log = new HashSet<>();
      final Set<String> deadlines = new HashSet<>();
      final Set<String> instances = new HashSet<>();
      final Set<String> definitions = new HashSet<>();
      for (int i = 0; i < 20; i++) {
        final BPMNInstance found = store.findInstance(id).orElseThrow();
        tokens.add(String.valueOf(found.getTokens()));
        log.add(String.valueOf(found.getLog()));
        deadlines.add(String.valueOf(found.getDeadlines()));
        // the content is the same every time
        assertEquals(stored, describe(found), store.toString());
        instances.add(store.findInstances().stream().map(BPMNInstance::getInstanceId).collect(
            Collectors.joining(" ")));
        definitions.add(store.findDefinitions().stream().map(BPMNDefinition::getId).collect(
            Collectors.joining(" ")));
      }
      assertTrue(tokens.size() > 1, store + ": tokens " + tokens);
      assertTrue(log.size() > 1, store + ": log " + log);
      // the instance has two deadlines, so there are two orders
      assertEquals(2, deadlines.size(), store + ": deadlines " + deadlines);
      assertTrue(instances.size() > 1, store + ": instances " + instances);
      assertTrue(definitions.size() > 1, store + ": definitions " + definitions);
      assertTrue(((ShufflingStore) store).reordered > 0, store.toString());
    }
  }
  
}
