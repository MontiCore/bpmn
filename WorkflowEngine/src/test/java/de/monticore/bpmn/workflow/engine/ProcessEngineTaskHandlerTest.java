/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Tasks that the engine performs on its own: the application registers what a task does, and the
 * engine executes it and completes the task within the call that reached it.
 */
public class ProcessEngineTaskHandlerTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
  /** Three tasks for the system, then one for a person. */
  protected static final String CHAIN = """
      process Chain {
        data amount : int;
        data note : String;
        start event Start;
        task Load;
        task Compute;
        task Save;
        task Confirm;
        end event Done;
        Start -> Load -> Compute -> Save -> Confirm -> Done;
      }
      """;
  
  /** A task that is reached again and again until the data object says otherwise. */
  protected static final String RETRY = """
      process Retry {
        data ok : boolean;
        start event Start;
        task Wait;
        task Try;
        split xor Ok;
        end event Done;
        Start -> Wait -> Try -> Ok;
        Ok -> [ok] Done;
        Ok -> [_] Try;
      }
      """;
  
  @Test
  public void testAChainOfAutomaticTasksRunsInOneCall() {
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    final List<String> executed = new ArrayList<>();
    engine.withTaskHandler("Chain", "Load", context -> executed.add(context.getActivityName()))
        .withTaskHandler("Chain", "Compute", context -> executed.add(context.getActivityName()))
        .withTaskHandler("Chain", "Save", context -> executed.add(context.getActivityName()));
    engine.deploy(CHAIN);
    
    final BPMNInstance instance = engine.start("Chain");
    
    // the call that started the instance performed the three tasks and stopped at the fourth
    assertEquals(List.of("Load", "Compute", "Save"), executed);
    assertEquals(List.of("Confirm"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(BPMNStatus.ACTIVE, instance.getStatus());
    // the log tells all of it, in its order, and the instance was stored once
    assertEquals(List.of("INSTANCE_STARTED ", "EVENT_OCCURRED Start", "ACTIVITY_STARTED Load",
        "ACTIVITY_ENDED Load", "ACTIVITY_STARTED Compute", "ACTIVITY_ENDED Compute",
        "ACTIVITY_STARTED Save", "ACTIVITY_ENDED Save", "ACTIVITY_STARTED Confirm"), trail(engine,
            instance.getInstanceId()));
    assertEquals(1, store.saves);
    
    // a task without a handler stays with the application
    final BPMNInstance done = engine.completeTask(instance.getInstanceId(), "Confirm");
    assertEquals(BPMNStatus.COMPLETED, done.getStatus());
    assertEquals(List.of("Load", "Compute", "Save"), executed);
  }
  
  @Test
  public void testAnInstanceCanRunToItsEndWithinTheCallThatStartsIt() {
    final ProcessEngine engine = new ProcessEngine();
    for (String task : List.of("Load", "Compute", "Save", "Confirm")) {
      engine.withTaskHandler("Chain", task, context -> {
      });
    }
    engine.deploy(CHAIN);
    
    final BPMNInstance instance = engine.start("Chain");
    
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    final List<String> trail = trail(engine, instance.getInstanceId());
    assertEquals("INSTANCE_STARTED ", trail.get(0));
    assertEquals("INSTANCE_COMPLETED ", trail.get(trail.size() - 1));
  }
  
  @Test
  public void testAHandlerReadsAndSetsValues() {
    final ProcessEngine engine = new ProcessEngine();
    final Map<String, Object> seen = new LinkedHashMap<>();
    engine.withTaskHandler("Chain", "Load", context -> {
      seen.put("instance", context.getInstanceId());
      seen.put("process", context.getProcessName());
      seen.put("activity", context.getActivityName());
      seen.put("amount at Load", context.getVariable("amount"));
      seen.put("note at Load", context.getVariable("note"));
      seen.put("values at Load", context.getVariables());
      context.setVariable("amount", 2 * (Integer) context.getVariable("amount"));
      // what the handler set is what it reads from then on
      seen.put("amount after setting", context.getVariable("amount"));
      seen.put("values after setting", context.getVariables());
    }).withTaskHandler("Chain", "Compute", context -> {
      // the next task sees what the task before produced
      seen.put("amount at Compute", context.getVariable("amount"));
      context.setVariable("note", "computed from " + context.getVariable("amount"));
    });
    engine.deploy(CHAIN);
    
    final BPMNInstance instance = engine.start("Chain", Map.of("amount", 21));
    
    assertEquals(instance.getInstanceId(), seen.get("instance"));
    assertEquals("Chain", seen.get("process"));
    assertEquals("Load", seen.get("activity"));
    assertEquals(21, seen.get("amount at Load"));
    assertEquals(null, seen.get("note at Load"));
    assertEquals(Map.of("amount", 21), seen.get("values at Load"));
    assertEquals(42, seen.get("amount after setting"));
    assertEquals(Map.of("amount", 42), seen.get("values after setting"));
    assertEquals(42, seen.get("amount at Compute"));
    // the values are stored with the call, as if the application had completed the tasks
    assertEquals(Map.of("amount", 42, "note", "computed from 42"), engine.getVariables(instance
        .getInstanceId()));
    assertEquals(List.of("Save"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  @Test
  public void testTheValuesOfAHandlerDecideTheWayOfTheInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.withTaskHandler("Order", "Check", context -> context.setVariable("amount", 150));
    engine.deploy(ORDER_V1);
    
    // the value is set before the task is completed, so the gateway behind it reads it
    final BPMNInstance instance = engine.start("Order", Map.of("amount", 5));
    
    assertEquals(List.of("Approve"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(150, engine.getVariables(instance.getInstanceId()).get("amount"));
  }
  
  @Test
  public void testAHandlerGetsAnObjectOfTheApplicationAsItIs() {
    final ProcessEngineDataObjectTest.Checker checker = new ProcessEngineDataObjectTest.Checker(
        "c-1", false);
    final List<Object> seen = new ArrayList<>();
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(
        ProcessEngineDataObjectTest.SYMBOLS);
    engine.withTaskHandler("Stock", "Count", context -> {
      seen.add(context.getVariable("checker"));
      // the task changes the object of the application; the gateway behind the task reads it
      ((ProcessEngineDataObjectTest.Checker) context.getVariable("checker"))
          .setAllProductsAvailable(true);
    });
    engine.deploy(ProcessEngineDataObjectTest.STOCK);
    
    final BPMNInstance instance = engine.start("Stock", Map.of("order", ProcessEngineDataObjectTest
        .order(2, 50.0, false), "checker", checker));
    
    assertEquals(1, seen.size());
    assertSame(checker, seen.get(0));
    assertEquals(List.of("Ship"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  @Test
  public void testAHandlerRunsAfterEveryKindOfCall() {
    final MovableClock clock = new MovableClock(START);
    final ProcessEngine engine = new ProcessEngine().withClock(clock);
    final List<String> executed = new ArrayList<>();
    engine.withTaskHandler("Mixed", "Auto", context -> executed.add("Auto"));
    engine.deploy("""
        process Mixed {
          message go : String;
          start event Start;
          task Prepare;
          event Go catch message go;
          task Auto;
          event Later catch timer [after PT1H];
          task Auto2;
          task Finish;
          end event Done;
          Start -> Prepare -> Go -> Auto -> Later -> Auto2 -> Finish -> Done;
        }
        """);
    
    final String id = engine.start("Mixed").getInstanceId();
    engine.completeTask(id, "Prepare");
    assertTrue(executed.isEmpty());
    
    // after an event
    engine.triggerEvent(id, "Go");
    assertEquals(List.of("Auto"), executed);
    assertEquals(List.of("Later"), engine.getEnabledSignals(id));
    
    // after a deadline
    engine.withTaskHandler("Mixed", "Auto2", context -> executed.add("Auto2"));
    clock.now = START.plus(Duration.ofHours(1));
    final List<BPMNInstance> advanced = engine.executeDueDeadlines();
    assertEquals(1, advanced.size());
    assertEquals(List.of("Auto", "Auto2"), executed);
    assertEquals(List.of("Finish"), engine.getEnabledSignals(id));
    assertEquals(List.of("Finish"), tokens(advanced.get(0), BPMNTokenKind.ACTIVITY));
    
    // a handler that is registered while its task is open already: the next call performs it
    engine.withTaskHandler("Mixed", "Finish", context -> executed.add("Finish"));
    assertEquals(List.of("Finish"), engine.getEnabledSignals(id));
    final BPMNInstance done = engine.setVariables(id, Map.of());
    assertEquals(List.of("Auto", "Auto2", "Finish"), executed);
    assertEquals(BPMNStatus.COMPLETED, done.getStatus());
  }
  
  @Test
  public void testAHandlerIsFoundByThePlainAndByTheQualifiedName() {
    final String nested = """
        process Nested {
          start event Start;
          subprocess Shipping {
            start event Begin;
            task Pack;
            task Label;
            end event Packed;
            Begin -> Pack -> Label -> Packed;
          }
          task Report;
          end event Done;
          Start -> Shipping -> Report -> Done;
        }
        """;
    final ProcessEngine engine = new ProcessEngine();
    final List<String> executed = new ArrayList<>();
    engine.withTaskHandler("Nested", "Shipping.Pack", context -> executed.add(context
        .getActivityName())).withTaskHandler("Nested", "Label", context -> executed.add(context
            .getActivityName()));
    engine.deploy(nested);
    
    final BPMNInstance instance = engine.start("Nested");
    
    // the context names the activity as the model does: qualified inside a sub-process
    assertEquals(List.of("Shipping.Pack", "Shipping.Label"), executed);
    assertEquals(List.of("Report"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  @Test
  public void testAHandlerHoldsForItsProcessOnly() {
    final ProcessEngine engine = new ProcessEngine();
    final AtomicInteger executions = new AtomicInteger();
    engine.withTaskHandler("Order", "Check", context -> executions.incrementAndGet());
    engine.deploy(ORDER_V1);
    engine.deploy("""
        process Other {
          start event Start;
          task Check;
          end event Done;
          Start -> Check -> Done;
        }
        """);
    
    final BPMNInstance other = engine.start("Other");
    assertEquals(0, executions.get());
    assertEquals(List.of("Check"), engine.getEnabledSignals(other.getInstanceId()));
    
    // the handler holds for every version of its process
    engine.start("Order", Map.of("amount", 1));
    engine.deploy(ORDER_V2);
    engine.start("Order", Map.of("amount", 1));
    assertEquals(2, executions.get());
  }
  
  @Test
  public void testAHandlerThatThrowsFailsTheCall() {
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    final List<String> executed = new ArrayList<>();
    engine.withTaskHandler("Chain", "Compute", context -> {
      executed.add("Compute");
      context.setVariable("note", "computed");
    }).withTaskHandler("Chain", "Save", context -> {
      executed.add("Save");
      throw new UnsupportedOperationException("the disk is full");
    });
    engine.deploy(CHAIN);
    final String id = engine.start("Chain", Map.of("amount", 1)).getInstanceId();
    final BPMNInstance before = store.findInstance(id).orElseThrow();
    assertEquals(List.of("Load"), engine.getEnabledSignals(id));
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Load", Map.of("amount", 2)));
    
    // the application learns which handler failed and why
    assertTrue(e.getMessage().contains("0xWFE0206"), e.getMessage());
    assertTrue(e.getMessage().contains("'Save'"), e.getMessage());
    assertTrue(e.getMessage().contains("the disk is full"), e.getMessage());
    assertEquals(List.of("Compute", "Save"), executed);
    // nothing of the call is stored: not the completion of Load, not what Compute did, not the
    // value that came with the call; only the log says that the step failed
    final BPMNInstance after = store.findInstance(id).orElseThrow();
    final BPMNLogEntry last = after.getLog().get(after.getLog().size() - 1);
    assertEquals(BPMNLogKind.STEP_FAILED, last.getKind());
    assertEquals("Load", last.getElement());
    assertTrue(last.getDetail().contains("the disk is full"), last.getDetail());
    after.getLog().remove(last);
    assertEquals(describe(before), describe(after));
    assertEquals(List.of("Load"), engine.getEnabledSignals(id));
    assertEquals(Map.of("amount", 1), engine.getVariables(id));
  }
  
  @Test
  public void testAHandlerThatThrowsAtTheStartLeavesNoInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.withTaskHandler("Chain", "Load", context -> {
      throw new UnsupportedOperationException("no connection");
    });
    engine.deploy(CHAIN);
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .start("Chain"));
    
    assertTrue(e.getMessage().contains("0xWFE0206"), e.getMessage());
    assertTrue(e.getMessage().contains("no connection"), e.getMessage());
    assertTrue(engine.getStore().findInstances().isEmpty());
  }
  
  @Test
  public void testAValueOfAHandlerThatDoesNotFitFailsTheCall() {
    final ProcessEngine engine = new ProcessEngine();
    engine.withTaskHandler("Chain", "Load", context -> context.setVariable("amount", "a lot"));
    engine.deploy(CHAIN);
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .start("Chain"));
    
    // the mistake is one of the handler, not of the caller of the engine
    assertTrue(e.getMessage().contains("0xWFE0206"), e.getMessage());
    assertTrue(e.getMessage().contains("does not fit the data object 'amount'"), e.getMessage());
    assertTrue(engine.getStore().findInstances().isEmpty());
  }
  
  @Test
  public void testAHandlerMustNotSignalItsOwnInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.withTaskHandler("Chain", "Compute", context -> engine.completeTask(context
        .getInstanceId(), "Compute"));
    engine.deploy(CHAIN);
    final String id = engine.start("Chain").getInstanceId();
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Load"));
    
    assertTrue(e.getMessage().contains("0xWFE0207"), e.getMessage());
    assertEquals(List.of("Load"), engine.getEnabledSignals(id));
    // the refused call inside left no trace of its own, the failed call around it left one
    assertEquals(1, trail(engine, id).stream().filter(entry -> entry.startsWith("STEP_FAILED"))
        .count());
  }
  
  /**
   * The engines of a JVM perform one call at a time together, so the rule holds for all of them:
   * a second engine over the same store would load what is stored and the call around would
   * overwrite what it stored.
   */
  @Test
  public void testAHandlerMustNotSignalItsOwnInstanceThroughAnotherEngineEither() {
    final BPMNStateStore store = newStore();
    final ProcessEngine engine = new ProcessEngine(store);
    final ProcessEngine other = new ProcessEngine(store);
    engine.withTaskHandler("Chain", "Compute", context -> other.setVariables(context
        .getInstanceId(), Map.of("amount", 42)));
    engine.deploy(CHAIN);
    final String id = engine.start("Chain", Map.of("amount", 1)).getInstanceId();
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Load"));
    
    assertTrue(e.getMessage().contains("0xWFE0207"), e.getMessage());
    assertEquals(List.of("Load"), engine.getEnabledSignals(id));
    assertEquals(1, engine.getVariables(id).get("amount"));
    assertEquals(1, trail(engine, id).stream().filter(entry -> entry.startsWith("STEP_FAILED"))
        .count());
    
    // a handler that goes on after the refusal: the call inside stored nothing
    final List<RuntimeException> refused = new ArrayList<>();
    engine.withTaskHandler("Chain", "Compute", context -> {
      try {
        other.setVariables(context.getInstanceId(), Map.of("amount", 42));
      }
      catch (IllegalStateException refusal) {
        refused.add(refusal);
      }
    });
    engine.completeTask(id, "Load");
    assertEquals(1, refused.size());
    assertTrue(refused.get(0).getMessage().startsWith("0xWFE0207"), refused.get(0).getMessage());
    assertEquals(1, engine.getVariables(id).get("amount"));
    assertEquals(List.of("Save"), engine.getEnabledSignals(id));
    
    // another instance may be signalled from a handler, through either engine
    final String second = engine.start("Chain", Map.of("amount", 1)).getInstanceId();
    engine.withTaskHandler("Chain", "Save", context -> {
      other.setVariables(second, Map.of("amount", 7));
      engine.setVariables(second, Map.of("note", "set from a handler"));
    });
    engine.setVariables(id, Map.of());
    assertEquals(List.of("Confirm"), engine.getEnabledSignals(id));
    assertEquals(7, engine.getVariables(second).get("amount"));
    assertEquals("set from a handler", engine.getVariables(second).get("note"));
    // and after the calls nothing is left of the refusal
    other.setVariables(id, Map.of("amount", 42));
    assertEquals(42, engine.getVariables(id).get("amount"));
  }
  
  @Test
  public void testAHandlerMayUseTheEngineForOtherInstances() {
    final ProcessEngine engine = new ProcessEngine();
    final List<String> started = new ArrayList<>();
    engine.withTaskHandler("Chain", "Load", context -> started.add(engine.start("Order", Map.of(
        "amount", 150)).getInstanceId()));
    engine.deploy(CHAIN);
    engine.deploy(ORDER_V1);
    
    final BPMNInstance chain = engine.start("Chain");
    
    // both instances exist and each one is where its own call left it
    assertEquals(1, started.size());
    assertEquals(List.of("Compute"), engine.getEnabledSignals(chain.getInstanceId()));
    assertEquals(List.of("Check"), engine.getEnabledSignals(started.get(0)));
    assertEquals(2, engine.getStore().findInstances().size());
  }
  
  @Test
  public void testACallCompletesAtMostAThousandTasksOnItsOwn() {
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    final AtomicInteger executions = new AtomicInteger();
    // the handler never produces what the gateway waits for, so its task is open again each time
    engine.withTaskHandler("Retry", "Try", context -> executions.incrementAndGet());
    engine.deploy(RETRY);
    final String id = engine.start("Retry", Map.of("ok", false)).getInstanceId();
    final BPMNInstance before = store.findInstance(id).orElseThrow();
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Wait"));
    
    assertTrue(e.getMessage().contains("0xWFE0202"), e.getMessage());
    assertTrue(e.getMessage().contains("'Try'"), e.getMessage());
    assertEquals(ProcessEngine.MAX_AUTOMATIC_COMPLETIONS, executions.get());
    assertEquals(1000, ProcessEngine.MAX_AUTOMATIC_COMPLETIONS);
    // the thousand completions are dropped with the call
    final BPMNInstance after = store.findInstance(id).orElseThrow();
    final BPMNLogEntry last = after.getLog().get(after.getLog().size() - 1);
    assertEquals(BPMNLogKind.STEP_FAILED, last.getKind());
    assertTrue(last.getDetail().contains("0xWFE0202"), last.getDetail());
    after.getLog().remove(last);
    assertEquals(describe(before), describe(after));
    assertEquals(List.of("Wait"), engine.getEnabledSignals(id));
  }
  
  @Test
  public void testExactlyAThousandAutomaticCompletionsAreAllowed() {
    final ProcessEngine engine = new ProcessEngine();
    final AtomicInteger executions = new AtomicInteger();
    engine.withTaskHandler("Retry", "Try", context -> {
      if (executions.incrementAndGet() == ProcessEngine.MAX_AUTOMATIC_COMPLETIONS) {
        context.setVariable("ok", true);
      }
    });
    engine.deploy(RETRY);
    final String id = engine.start("Retry", Map.of("ok", false)).getInstanceId();
    
    // the thousandth completion lets the instance come to its end: the limit is not exceeded
    final BPMNInstance done = engine.completeTask(id, "Wait");
    
    assertEquals(BPMNStatus.COMPLETED, done.getStatus());
    assertEquals(1000, executions.get());
    assertEquals(1000, trail(done).stream().filter("ACTIVITY_ENDED Try"::equals).count());
    
    // one more would have been needed here: the call fails after a thousand
    executions.set(-1);
    final String other = engine.start("Retry", Map.of("ok", false)).getInstanceId();
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(other, "Wait"));
    assertEquals(999, executions.get());
  }
  
}
