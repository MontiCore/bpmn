/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The scenarios of {@code DurableStateTest} of the existing engine. Its stored state is a JSON
 * text; here it is the objects of the class diagram, which a store keeps as rows. The scenarios
 * about the JSON text are replaced by the same statements about the rows.
 */
public class ProcessEngineDurableStateTest extends AbstractProcessEngineTest {
  
  /** Two parallel branches: after one of them, its token waits at the merge for the other one. */
  protected static final String SHIPMENT = """
      package de.monticore.bpmn.engine;
      
      process Shipment {
        start event Ordered;
        split and Fork;
        task Pack;
        task Invoice;
        merge and Join;
        end event Shipped;
      
        Ordered -> Fork;
        Fork -> Pack -> Join;
        Fork -> Invoice -> Join;
        Join -> Shipped;
      }
      """;
  
  /**
   * Simulates a restart: a new engine is built over the same store. It has no parsed model and no
   * interpreter, exactly as if the definitions had just been read from a database.
   */
  protected ProcessEngine restart(final ProcessEngine engine) {
    return new ProcessEngine(engine.getStore());
  }
  
  @Test
  public void testAnInstanceSurvivesARestartOfTheEngine() {
    final ProcessEngine before = new ProcessEngine();
    before.deploy(ORDER_V1);
    
    BPMNInstance instance = before.start("Order", Map.of("amount", 150));
    instance = before.completeTask(instance.getInstanceId(), "Check");
    final String instanceId = instance.getInstanceId();
    assertEquals(List.of("Approve"), before.getEnabledSignals(instanceId));
    
    // the engine goes down and comes up again; only the store survives
    final ProcessEngine after = restart(before);
    
    assertEquals(List.of("Approve"), after.getEnabledSignals(instanceId));
    assertEquals(150, after.getVariables(instanceId).get("amount"));
    
    final BPMNInstance continued = after.completeTask(instanceId, "Approve");
    assertEquals(BPMNStatus.COMPLETED, continued.getStatus());
  }
  
  @Test
  public void testTheStateOfAParallelInstanceSurvivesARestart() {
    final ProcessEngine before = new ProcessEngine();
    before.deploy(SHIPMENT);
    
    BPMNInstance instance = before.start("Shipment");
    instance = before.completeTask(instance.getInstanceId(), "Pack");
    // one branch is done, its token waits at the merge for the other branch
    assertEquals(List.of("Pack->Join"), tokens(instance, BPMNTokenKind.FLOW));
    assertEquals(List.of("Invoice"), before.getEnabledSignals(instance.getInstanceId()));
    
    final ProcessEngine after = restart(before);
    
    // the token that waits at the merge is restored, so the merge still synchronizes
    final BPMNInstance continued = after.completeTask(instance.getInstanceId(), "Invoice");
    assertEquals(BPMNStatus.COMPLETED, continued.getStatus());
    assertTrue(trail(continued).contains("EVENT_OCCURRED Shipped"));
  }
  
  /** Replaces {@code testTheStateIsReadableAsJson}. */
  @Test
  public void testTheStateIsReadableAsRows() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    instance = engine.completeTask(instance.getInstanceId(), "Check");
    
    final BPMNInstance stored = engine.getStore().findInstance(instance.getInstanceId())
        .orElseThrow();
    
    // the state only refers to names of the model, never to objects of a JVM
    assertEquals(1, stored.getTokens().size());
    final BPMNToken token = stored.getTokens().get(0);
    assertEquals(BPMNTokenKind.ACTIVITY, token.getKind());
    assertEquals("Approve", token.getElement());
    assertEquals(1, token.getNumber());
    assertEquals(0, token.getIterations());
    assertEquals(tokens(instance, BPMNTokenKind.FLOW), tokens(stored, BPMNTokenKind.FLOW));
    
    final BPMNValue amount = value(stored, "amount");
    assertEquals(Optional.of(150), amount.getIntVal());
    assertTrue(amount.getBooleanVal().isEmpty() && amount.getDoubleVal().isEmpty() && amount
        .getStringVal().isEmpty() && amount.getObjectVal().isEmpty());
  }
  
  /** Replaces {@code testTheJsonNamesAFlowTheWayTheStateDoes}. */
  @Test
  public void testATokenNamesItsFlowByItsEnds() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(SHIPMENT);
    
    BPMNInstance instance = engine.start("Shipment");
    instance = engine.completeTask(instance.getInstanceId(), "Pack");
    
    final BPMNInstance stored = engine.getStore().findInstance(instance.getInstanceId())
        .orElseThrow();
    final List<BPMNToken> flows = stored.getTokens().stream().filter(token -> token.getKind()
        == BPMNTokenKind.FLOW).toList();
    
    // the key of the flow is the text as it is, with the arrow
    assertEquals(1, flows.size());
    assertEquals("Pack->Join", flows.get(0).getElement());
    assertEquals(1, flows.get(0).getNumber());
  }
  
  /**
   * Replaces {@code testAStateThatWasStoredWithAnEscapedArrowIsStillRead}. There is no older form
   * of the stored state here; what corresponds to it is a state that the engine did not write
   * itself.
   */
  @Test
  public void testAStateThatWasWrittenByHandIsReadAndContinued() {
    // rows as a database holds them: a definition with its source, an instance with two tokens
    final BPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNDefinition definition = new BPMNDefinition("Shipment", 1, SHIPMENT, utc(Instant.parse(
        "2026-01-01T08:00:00Z")));
    store.saveDefinition(definition);
    final BPMNInstance written = new BPMNInstance("written-by-hand", definition, BPMNStatus.ACTIVE,
        utc(Instant.parse("2026-01-01T09:00:00Z")));
    written.getTokens().add(new BPMNToken(BPMNTokenKind.FLOW, "Pack->Join", 1, 0));
    written.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Invoice", 1, 0));
    store.saveInstance(written);
    
    final ProcessEngine engine = new ProcessEngine(store);
    
    assertEquals(List.of("Invoice"), engine.getEnabledSignals("written-by-hand"));
    final BPMNInstance continued = engine.completeTask("written-by-hand", "Invoice");
    assertEquals(BPMNStatus.COMPLETED, continued.getStatus());
    assertTrue(tokens(continued, BPMNTokenKind.FLOW).isEmpty());
  }
  
  @Test
  public void testTheDefinitionIsRebuiltFromItsSource() {
    final ProcessEngine engine = new ProcessEngine();
    final BPMNDefinition deployed = engine.deploy(ORDER_V1);
    
    // a new engine finds nothing but the source, as if it had just been read from the database
    final ProcessEngine restarted = restart(engine);
    final BPMNDefinition reloaded = restarted.getDefinition(deployed.getId());
    
    assertEquals(ORDER_V1, reloaded.getSource());
    assertEquals("Order", restarted.getProcess(deployed.getId()).getName());
    assertTrue(restarted.getLimitations(deployed.getId()).isEmpty());
  }
  
}
