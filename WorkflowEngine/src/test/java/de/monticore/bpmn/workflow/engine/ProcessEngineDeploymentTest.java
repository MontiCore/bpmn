/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Deployment from a file and what the engine answers when it is asked for something it does not
 * have. The texts are the ones of the existing engine.
 */
public class ProcessEngineDeploymentTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
  /** A model of the examples of the existing engine, relative to the directory of this module. */
  protected static final Path ORDER = Path.of("examples/Order.wfm");
  
  @Test
  public void testAModelIsDeployedFromAFile() throws IOException {
    final ProcessEngine engine = new ProcessEngine().withClock(Clock.fixed(START, ZoneOffset.UTC));
    
    final BPMNDefinition definition = engine.deployFile(ORDER);
    
    assertEquals("Order", definition.getProcessName());
    assertEquals(1, definition.getVersion());
    assertEquals("Order:1", definition.getId());
    assertEquals(utc(START), definition.getDeployedAt());
    // the stored version is the text of the file, from which the model can be parsed again
    assertEquals(Files.readString(ORDER), definition.getSource());
    assertEquals(Files.readString(ORDER), engine.getDefinition("Order:1").getSource());
    assertEquals("Order", engine.getProcess("Order:1").getName());
    
    final BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    assertEquals(utc(START), instance.getCreatedAt());
    engine.completeTask(instance.getInstanceId(), "Check");
    assertEquals(List.of("Approve"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  @Test
  public void testAFileThatCannotBeReadIsRejected() {
    final ProcessEngine engine = new ProcessEngine();
    final Path missing = Path.of("examples/NoSuchModel.wfm");
    
    final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> engine
        .deployFile(missing));
    
    assertEquals("The file '" + missing + "' could not be read.", e.getMessage());
    assertTrue(engine.getStore().findDefinitions().isEmpty());
  }
  
  @Test
  public void testWhatHasNotBeenDeployedOrStartedIsUnknown() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    
    assertEquals("No process 'Leave' has been deployed.", assertThrows(
        IllegalArgumentException.class, () -> engine.start("Leave")).getMessage());
    assertEquals("Version 2 of 'Order' has not been deployed.", assertThrows(
        IllegalArgumentException.class, () -> engine.startVersion("Order", 2, Map.of()))
        .getMessage());
    for (String id : List.of("Order:2", "Leave:1", "Order", "Order:one", ":1", "")) {
      assertEquals("Unknown process definition '" + id + "'.", assertThrows(
          IllegalArgumentException.class, () -> engine.getDefinition(id)).getMessage());
      assertThrows(IllegalArgumentException.class, () -> engine.getLimitations(id));
      assertThrows(IllegalArgumentException.class, () -> engine.getProcess(id));
    }
    
    final String unknown = "Unknown process instance 'no-such-instance'.";
    assertTrue(engine.findInstance("no-such-instance").isEmpty());
    assertEquals(unknown, assertThrows(IllegalArgumentException.class, () -> engine.completeTask(
        "no-such-instance", "Check")).getMessage());
    assertEquals(unknown, assertThrows(IllegalArgumentException.class, () -> engine.triggerEvent(
        "no-such-instance", "Received")).getMessage());
    assertEquals(unknown, assertThrows(IllegalArgumentException.class, () -> engine.setVariables(
        "no-such-instance", Map.of())).getMessage());
    assertEquals(unknown, assertThrows(IllegalArgumentException.class, () -> engine.getVariables(
        "no-such-instance")).getMessage());
    assertEquals(unknown, assertThrows(IllegalArgumentException.class, () -> engine
        .getEnabledSignals("no-such-instance")).getMessage());
    assertTrue(engine.getStore().findInstances().isEmpty());
  }
  
  @Test
  public void testANameTheProcessDoesNotHaveIsRejected() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
    
    assertEquals("The process has no activity 'Received'.", assertThrows(
        IllegalArgumentException.class, () -> engine.completeTask(id, "Received")).getMessage());
    assertEquals("The process has no event 'Check'.", assertThrows(IllegalArgumentException.class,
        () -> engine.triggerEvent(id, "Check")).getMessage());
    assertEquals("The process has neither an activity nor an event 'Unknown'.", assertThrows(
        IllegalArgumentException.class, () -> engine.signal(id, "Unknown", Map.of())).getMessage());
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
  }
  
}
