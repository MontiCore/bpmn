/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The basic scenarios: an instance runs to its end, a deployment gets a version, an instance keeps
 * the version it was started with, the log is written, and instances are independent.
 */
public class ProcessEngineTest extends AbstractProcessEngineTest {
  
  @Test
  public void testRunsAnInstanceToCompletion() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    assertEquals(List.of("Check"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(BPMNStatus.ACTIVE, instance.getStatus());
    
    instance = engine.completeTask(instance.getInstanceId(), "Check");
    // amount > 100, so the process took the conditional branch
    assertEquals(List.of("Approve"), engine.getEnabledSignals(instance.getInstanceId()));
    
    instance = engine.completeTask(instance.getInstanceId(), "Approve");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    assertTrue(engine.getEnabledSignals(instance.getInstanceId()).isEmpty());
  }
  
  @Test
  public void testTakesTheDefaultBranchForOtherVariableValues() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    BPMNInstance instance = engine.start("Order", Map.of("amount", 20));
    instance = engine.completeTask(instance.getInstanceId(), "Check");
    
    assertEquals(List.of("Reject"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(20, engine.getVariables(instance.getInstanceId()).get("amount"));
  }
  
  @Test
  public void testDeploymentIncrementsTheVersion() {
    final ProcessEngine engine = new ProcessEngine();
    
    final BPMNDefinition first = engine.deploy(ORDER_V1);
    final BPMNDefinition second = engine.deploy(ORDER_V2);
    
    assertEquals(1, first.getVersion());
    assertEquals(2, second.getVersion());
    assertEquals("Order:1", first.getId());
    assertEquals(second.getId(), engine.getStore().findLatestDefinition("Order").orElseThrow()
        .getId());
  }
  
  @Test
  public void testRunningInstancesKeepTheirVersion() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    engine.deploy(ORDER_V2); // a new version is deployed while the instance runs
    
    instance = engine.completeTask(instance.getInstanceId(), "Check");
    instance = engine.completeTask(instance.getInstanceId(), "Approve");
    
    // version 1 has no Archive task, so the instance is done
    assertEquals("Order:1", instance.getDefinition().getId());
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    
    // a new instance uses the new version and stops at Archive
    final BPMNInstance newer = engine.start("Order", Map.of("amount", 150));
    assertEquals("Order:2", newer.getDefinition().getId());
    engine.completeTask(newer.getInstanceId(), "Check");
    engine.completeTask(newer.getInstanceId(), "Approve");
    assertEquals(List.of("Archive"), engine.getEnabledSignals(newer.getInstanceId()));
  }
  
  @Test
  public void testWritesAnAuditTrail() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    final BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    engine.completeTask(instance.getInstanceId(), "Check");
    engine.completeTask(instance.getInstanceId(), "Approve");
    
    final List<String> trail = trail(engine, instance.getInstanceId());
    
    assertTrue(trail.contains(BPMNLogKind.INSTANCE_STARTED + " "));
    assertTrue(trail.contains(BPMNLogKind.EVENT_OCCURRED + " Received"));
    assertTrue(trail.contains(BPMNLogKind.ACTIVITY_STARTED + " Check"));
    assertTrue(trail.contains(BPMNLogKind.ACTIVITY_ENDED + " Check"));
    assertTrue(trail.contains(BPMNLogKind.ACTIVITY_STARTED + " Approve"));
    assertTrue(trail.contains(BPMNLogKind.EVENT_OCCURRED + " Done"));
    assertTrue(trail.contains(BPMNLogKind.INSTANCE_COMPLETED + " "));
  }
  
  @Test
  public void testInstancesAreIndependent() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    final BPMNInstance approved = engine.start("Order", Map.of("amount", 150));
    final BPMNInstance rejected = engine.start("Order", Map.of("amount", 5));
    
    engine.completeTask(approved.getInstanceId(), "Check");
    engine.completeTask(rejected.getInstanceId(), "Check");
    
    assertEquals(List.of("Approve"), engine.getEnabledSignals(approved.getInstanceId()));
    assertEquals(List.of("Reject"), engine.getEnabledSignals(rejected.getInstanceId()));
    assertEquals(150, engine.getVariables(approved.getInstanceId()).get("amount"));
    assertEquals(5, engine.getVariables(rejected.getInstanceId()).get("amount"));
  }
  
}
