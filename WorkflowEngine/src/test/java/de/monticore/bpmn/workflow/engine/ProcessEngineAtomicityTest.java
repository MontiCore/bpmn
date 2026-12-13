/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.se_rwth.commons.logging.Log;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A call is atomic also when the store fails: of a call that failed only the entry about the
 * failure is stored, the caller gets the reason, the engine works on afterwards, and the log of
 * MontiCore is as it was before the call.
 */
public class ProcessEngineAtomicityTest extends AbstractProcessEngineTest {
  
  /** A store whose next saves of an instance fail. */
  protected static class FailingStore extends InMemoryBPMNStateStore {
    
    protected int failures;
    
    @Override
    public synchronized void saveInstance(final BPMNInstance instance) {
      if (failures > 0) {
        failures--;
        throw new IllegalStateException("the database is gone");
      }
      super.saveInstance(instance);
    }
    
  }
  
  protected static long failedSteps(final BPMNInstance instance) {
    return instance.getLog().stream().filter(entry -> entry.getKind() == BPMNLogKind.STEP_FAILED)
        .count();
  }
  
  @Test
  public void testAStoreThatFailsLeavesTheInstanceAsItWasAndTheEngineWorksOn() {
    final FailingStore store = new FailingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    engine.deploy(ORDER_V1);
    final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
    
    // the save of the call fails; the entry about the failure can be stored
    store.failures = 1;
    final ProcessExecutionException once = assertThrows(ProcessExecutionException.class,
        () -> engine.completeTask(id, "Check"));
    
    assertTrue(once.getMessage().contains("the database is gone"), once.getMessage());
    assertEquals(0, once.getSuppressed().length);
    BPMNInstance after = store.findInstance(id).orElseThrow();
    assertEquals(BPMNStatus.ACTIVE, after.getStatus());
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
    assertEquals(List.of("INSTANCE_STARTED ", "EVENT_OCCURRED Received", "ACTIVITY_STARTED Check",
        "STEP_FAILED Check"), trail(after));
    // the engine works on
    assertEquals(List.of("Approve"), engine.getEnabledSignals(engine.completeTask(id, "Check")
        .getInstanceId()));
    
    // both saves fail: the caller still gets the reason, with the reason why it was not recorded,
    // and the instance is exactly as it was
    final String stored = describe(store.findInstance(id).orElseThrow());
    store.failures = 2;
    final ProcessExecutionException twice = assertThrows(ProcessExecutionException.class,
        () -> engine.completeTask(id, "Approve"));
    
    assertTrue(twice.getMessage().contains("the database is gone"), twice.getMessage());
    assertEquals(1, twice.getSuppressed().length);
    assertEquals(stored, describe(store.findInstance(id).orElseThrow()));
    assertEquals(BPMNStatus.COMPLETED, engine.completeTask(id, "Approve").getStatus());
    after = store.findInstance(id).orElseThrow();
    assertEquals(1, failedSteps(after), trail(after).toString());
  }
  
  @Test
  public void testAStoreThatFailsAtTheStartLeavesNoInstance() {
    final FailingStore store = new FailingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    engine.deploy(ORDER_V1);
    
    store.failures = 1;
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .start("Order", Map.of("amount", 1)));
    
    assertTrue(e.getMessage().contains("the database is gone"), e.getMessage());
    assertTrue(store.findInstances().isEmpty());
    assertEquals(1, engine.start("Order", Map.of("amount", 1)).getLog().stream().filter(
        entry -> entry.getKind() == BPMNLogKind.INSTANCE_STARTED).count());
    assertEquals(1, store.findInstances().size());
  }
  
  /** A log that fails quickly does so again after a call that failed, and holds no error of it. */
  @Test
  public void testTheLogOfMontiCoreIsAsItWasAfterACallThatFailed() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    final String id = engine.start("Order").getInstanceId();
    Log.enableFailQuick(true);
    try {
      // amount has no value: the condition behind Check cannot be evaluated
      assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Check"));
      assertTrue(Log.isFailQuickEnabled());
      assertEquals(0, Log.getFindings().stream().filter(finding -> finding.isError()).count());
      assertThrows(ProcessDeploymentException.class, () -> engine.deploy("process {"));
      assertTrue(Log.isFailQuickEnabled());
      assertEquals(0, Log.getFindings().stream().filter(finding -> finding.isError()).count());
    }
    finally {
      Log.enableFailQuick(false);
    }
    // and a log that does not fail quickly does not start to
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Check"));
    assertTrue(!Log.isFailQuickEnabled());
  }
  
}
