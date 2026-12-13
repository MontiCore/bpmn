/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.se_rwth.commons.logging.Log;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A stored instance that names something its model does not have, e.g., after a row has been
 * changed in the database: the engine does not leave it out and go on with what is left, it
 * refuses the call.
 */
public class ProcessEngineStoredStateTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-12-05T08:00:00Z");
  
  /** What is changed in the stored instance, by the text that the refusal has to contain. */
  protected static Map<String, Consumer<BPMNInstance>> damages() {
    final Map<String, Consumer<BPMNInstance>> damages = new LinkedHashMap<>();
    // the only token of the instance gets a name with a typing mistake
    damages.put("names the activity 'Chek'", instance -> instance.setTokens(List.of(new BPMNToken(
        BPMNTokenKind.ACTIVITY, "Chek", 1, 0))));
    damages.put("names the sequence flow 'Check->Nowhere'", instance -> instance.getTokens().add(
        new BPMNToken(BPMNTokenKind.FLOW, "Check->Nowhere", 1, 0)));
    damages.put("names the event 'Paid'", instance -> instance.getTokens().add(new BPMNToken(
        BPMNTokenKind.EVENT, "Paid", 1, 0)));
    damages.put("names the event 'Sent'", instance -> instance.getLog().add(new BPMNLogEntry(
        instance.getLog().size() + 1, BPMNLogKind.EVENT_OCCURRED, "Sent", "", StateTime.of(
            START))));
    damages.put("names the data object 'discount'", instance -> instance.getValues().add(
        ProcessStateMapper.toStateValue("discount", 5)));
    damages.put("names the event 'Gone'", instance -> instance.getDeadlines().add(new BPMNDeadline(
        "Gone", StateTime.of(START.plusSeconds(3600)), 1, 3, Optional.empty())));
    return damages;
  }
  
  protected static BPMNLogEntry lastEntry(final BPMNInstance instance) {
    return instance.getLog().stream().max(Comparator.comparingInt(BPMNLogEntry::getNumber))
        .orElseThrow();
  }
  
  @Test
  public void testACallForAnInstanceThatNamesWhatItsModelDoesNotHaveIsRefused() {
    damages().forEach((named, damage) -> {
      for (BPMNStateStore store : newStores()) {
        final ProcessEngine engine = new ProcessEngine(store).withClock(new MovableClock(START));
        engine.deploy(ORDER_V1);
        final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
        final BPMNInstance sound = store.findInstance(id).orElseThrow();
        final BPMNInstance damaged = store.findInstance(id).orElseThrow();
        damage.accept(damaged);
        store.saveInstance(damaged);
        final String before = describe(store.findInstance(id).orElseThrow());
        
        final List<ProcessExecutionException> refusals = List.of(assertThrows(
            ProcessExecutionException.class, () -> engine.setVariables(id, Map.of("amount", 200)),
            named), assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id,
                "Check"), named), assertThrows(ProcessExecutionException.class, () -> engine.signal(
                    id, "NoSuchElement", Map.of()), named));
        
        for (ProcessExecutionException refusal : refusals) {
          assertTrue(refusal.getMessage().contains("0xWFE0209 The stored state of the instance '"
              + id + "' " + named + ", which version 1 of the process 'Order' (Order:1) does not"
              + " have."), refusal.getMessage());
        }
        // nothing but the three entries about the failed calls is stored; the instance has not
        // ended, in particular it is not completed because a token could not be resolved
        final BPMNInstance after = store.findInstance(id).orElseThrow();
        assertEquals(BPMNStatus.ACTIVE, after.getStatus(), named);
        for (int entry = 0; entry < refusals.size(); entry++) {
          assertEquals(BPMNLogKind.STEP_FAILED, lastEntry(after).getKind(), named);
          assertTrue(lastEntry(after).getDetail().contains("0xWFE0209"), lastEntry(after)
              .getDetail());
          after.getLog().remove(lastEntry(after));
        }
        assertEquals(before, describe(after), named);
        assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
        
        // once the row is as the engine wrote it, the instance goes on
        store.saveInstance(sound);
        assertEquals(List.of("Approve"), engine.getEnabledSignals(engine.completeTask(id, "Check")
            .getInstanceId()));
      }
    });
  }
  
  /**
   * What may be signalled is answered from the tokens and the events that occurred. A stored
   * instance that names a token or an event the model does not have gets no answer; the query
   * stores nothing.
   */
  @Test
  public void testAQueryForAnInstanceThatNamesWhatItsModelDoesNotHaveIsRefused() {
    final List<String> ofTheControlFlow = List.of("names the activity 'Chek'",
        "names the sequence flow 'Check->Nowhere'", "names the event 'Paid'",
        "names the event 'Sent'");
    damages().forEach((named, damage) -> {
      final ProcessEngine engine = new ProcessEngine(newStore());
      engine.deploy(ORDER_V1);
      final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
      final BPMNInstance damaged = engine.getStore().findInstance(id).orElseThrow();
      damage.accept(damaged);
      engine.getStore().saveInstance(damaged);
      final String before = describe(engine.getStore().findInstance(id).orElseThrow());
      
      if (ofTheControlFlow.contains(named)) {
        for (int query = 0; query < 3; query++) {
          final int which = query;
          final ProcessExecutionException refusal = assertThrows(ProcessExecutionException.class,
              () -> {
                if (which == 0) {
                  engine.getEnabledSignals(id);
                }
                else if (which == 1) {
                  engine.getOpenActivities(id);
                }
                else {
                  engine.getOpenEvents(id);
                }
              }, named);
          assertTrue(refusal.getMessage().contains("0xWFE0209") && refusal.getMessage().contains(
              named), refusal.getMessage());
        }
      }
      else {
        // a value and a deadline are no part of the answer
        assertEquals(List.of("Check"), engine.getEnabledSignals(id), named);
      }
      assertEquals(before, describe(engine.getStore().findInstance(id).orElseThrow()), named);
      // the values are read from the store as they are
      assertEquals(150, engine.getVariables(id).get("amount"));
    });
  }
  
  /**
   * A deadline whose event the model does not have cannot be executed. It fails like any deadline
   * whose step fails: an entry in the log per attempt, one retry less, and after the last retry it
   * stays with the instance with the reason.
   */
  @Test
  public void testADeadlineWhoseEventTheModelDoesNotHaveIsKeptWithTheReason() {
    final MovableClock clock = new MovableClock(START);
    final ProcessEngine engine = new ProcessEngine(newStore()).withClock(clock);
    engine.deploy(ORDER_V1);
    final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
    final BPMNInstance stored = engine.getStore().findInstance(id).orElseThrow();
    stored.getDeadlines().add(new BPMNDeadline("Gone", StateTime.of(START), 1,
        ProcessEngine.DEFAULT_RETRIES, Optional.empty()));
    engine.getStore().saveInstance(stored);
    
    for (int call = 1; call <= 5; call++) {
      assertTrue(engine.executeDueDeadlines().isEmpty());
      final BPMNInstance after = engine.findInstance(id).orElseThrow();
      assertEquals(1, after.getDeadlines().size());
      final BPMNDeadline deadline = after.getDeadlines().get(0);
      assertEquals(Math.max(0, ProcessEngine.DEFAULT_RETRIES - call), deadline.getRetries());
      assertTrue(deadline.getFailure().orElse("").contains("0xWFE0209") && deadline.getFailure()
          .orElse("").contains("names the event 'Gone'"), deadline.toString());
      assertEquals(Math.min(call, ProcessEngine.DEFAULT_RETRIES), after.getLog().stream().filter(
          entry -> entry.getKind() == BPMNLogKind.STEP_FAILED).count());
    }
    final BPMNInstance after = engine.findInstance(id).orElseThrow();
    assertSame(BPMNStatus.ACTIVE, after.getStatus());
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
  }
  
}
