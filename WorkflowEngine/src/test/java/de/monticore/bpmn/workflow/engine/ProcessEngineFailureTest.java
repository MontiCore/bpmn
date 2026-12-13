/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.se_rwth.commons.logging.Log;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What the engine does when something goes wrong: nothing silently. The scenarios of {@code
 * FailureTest} of the existing engine.
 */
public class ProcessEngineFailureTest extends AbstractProcessEngineTest {
  
  /** A gateway without a default flow: for amounts up to 100 no outgoing flow is enabled. */
  protected static final String STRICT = """
      process Strict {
        data amount : int;
        start event Start;
        task Check;
        split xor Decision;
        task Approve;
        task Audit;
        end event Done;
        Start -> Check -> Decision;
        Decision -> [amount > 100] Approve -> Done;
        Decision -> [amount > 100000] Audit -> Done;
      }
      """;
  
  @Test
  public void testAStepThatLosesItsTokenFailsAndChangesNothing() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(STRICT);
    final BPMNInstance instance = engine.start("Strict", Map.of("amount", 20));
    final String id = instance.getInstanceId();
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Check"));
    assertTrue(e.getMessage().contains("0xWFM9208"));
    
    // the instance is exactly where it was and is still active
    final BPMNInstance unchanged = engine.findInstance(id).orElseThrow();
    assertEquals(BPMNStatus.ACTIVE, unchanged.getStatus());
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
    final List<BPMNLogEntry> log = unchanged.getLog();
    assertEquals(BPMNLogKind.STEP_FAILED, log.get(log.size() - 1).getKind());
    
    // once the cause is removed, the same step succeeds
    engine.setVariables(id, Map.of("amount", 500));
    assertEquals(List.of("Approve"), engine.getEnabledSignals(engine.completeTask(id, "Check")
        .getInstanceId()));
  }
  
  @Test
  public void testReadingADataObjectWithoutAValueFails() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(STRICT);
    final BPMNInstance instance = engine.start("Strict");
    final String id = instance.getInstanceId();
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Check"));
    assertTrue(e.getMessage().contains("0xWFM9214"));
    assertTrue(e.getMessage().contains("amount"));
    
    // the value can come with the completion of the task
    final BPMNInstance next = engine.completeTask(id, "Check", Map.of("amount", 150));
    assertEquals(List.of("Approve"), engine.getEnabledSignals(next.getInstanceId()));
    assertEquals(150, engine.getVariables(id).get("amount"));
  }
  
  @Test
  public void testAProcessThatCannotStartLeavesNoInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Blocked {
          data ready : boolean;
          start event Start;
          split xor Decision;
          task Go;
          task Never;
          end event Done;
          Start -> Decision;
          Decision -> [ready] Go -> Done;
          Decision -> [ready && !ready] Never -> Done;
        }
        """);
    
    assertThrows(ProcessExecutionException.class, () -> engine.start("Blocked", Map.of("ready",
        false)));
    assertTrue(engine.getStore().findInstances().isEmpty());
  }
  
  @Test
  public void testSignalsTheInstanceDoesNotWaitForAreRejected() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    final BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    final String id = instance.getInstanceId();
    
    // an activity that is not running, an unknown name, a value that does not fit
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Approve"));
    assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Unknown"));
    assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Check", Map.of(
        "amount", "a lot")));
    assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Check", Map.of(
        "unknown", 1)));
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
    
    // an instance that has ended cannot be advanced
    engine.completeTask(id, "Check");
    engine.completeTask(id, "Approve");
    assertThrows(IllegalStateException.class, () -> engine.completeTask(id, "Check"));
  }
  
  @Test
  public void testADeadlockFailsTheInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Stuck {
          data fast : boolean;
          start event Start;
          split xor Choose;
          task A;
          task B;
          merge and Join;
          end event Done;
          Start -> Choose;
          Choose -> [fast] A -> Join;
          Choose -> [_] B -> Join;
          Join -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Stuck", Map.of("fast", true));
    instance = engine.completeTask(instance.getInstanceId(), "A");
    
    // the parallel merge waits for a branch that was never activated
    assertEquals(BPMNStatus.FAILED, instance.getStatus());
    assertTrue(instance.getFailure().orElse("").contains("A->Join"));
    assertFalse(instance.isActive());
  }
  
  @Test
  public void testAModelWithErrorsIsNotDeployed() {
    final ProcessEngine engine = new ProcessEngine();
    
    // a flow to an element that does not exist
    final ProcessDeploymentException e = assertThrows(ProcessDeploymentException.class, () -> engine
        .deploy("""
            process Broken {
              start event Start;
              task A;
              Start -> A -> Nowhere;
            }
            """));
    assertFalse(e.getErrors().isEmpty());
    assertTrue(engine.getStore().findLatestDefinition("Broken").isEmpty());
    
    assertThrows(ProcessDeploymentException.class, () -> engine.deploy("this is no model"));
  }
  
  @Test
  public void testAnErrorDoesNotEndTheJvm() {
    // by default the log of MontiCore ends the JVM on the first error
    Log.enableFailQuick(true);
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(STRICT);
    final BPMNInstance instance = engine.start("Strict", Map.of("amount", 20));
    
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(instance
        .getInstanceId(), "Check"));
    // the setting of the application is as it was
    assertTrue(Log.isFailQuickEnabled());
    Log.enableFailQuick(false);
  }
  
  @Test
  public void testConstructsThatAreSimplifiedAreReported() {
    final ProcessEngine engine = new ProcessEngine();
    final BPMNDefinition definition = engine.deploy("""
        process Limited {
          data n : int;
          start event Start;
          task Work;
          event Enough catch when [n > 3];
          end event Done;
          Start -> Work -> Enough -> Done;
        }
        """);
    
    final List<String> limitations = engine.getLimitations(definition.getId());
    assertEquals(1, limitations.size());
    assertTrue(limitations.get(0).startsWith("0xWFM9227"));
    assertTrue(engine.getLimitations(engine.deploy(ORDER_V1).getId()).isEmpty());
  }
  
}
