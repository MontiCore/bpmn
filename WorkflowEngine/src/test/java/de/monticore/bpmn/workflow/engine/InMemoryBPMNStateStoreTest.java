/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The store in memory behaves like a database: it keeps a copy of what is saved and hands out
 * copies. That is what makes a call of the engine atomic: a call works on what it loaded, and
 * nothing of it is stored unless it is saved.
 */
public class InMemoryBPMNStateStoreTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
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
  
  /** An object of the application that a value refers to. */
  protected final Object applicationObject = new ArrayList<>(List.of("an", "object"));
  
  /** @return an instance with something of everything; its definition is in the store */
  protected BPMNInstance sample(final InMemoryBPMNStateStore store) {
    final BPMNDefinition definition = new BPMNDefinition("Sample", 1, "process Sample { }", utc(
        START));
    store.saveDefinition(definition);
    final BPMNInstance instance = new BPMNInstance("sample-1", definition, BPMNStatus.ACTIVE, utc(
        START));
    instance.getTokens().add(new BPMNToken(BPMNTokenKind.FLOW, "A->B", 1, 0));
    instance.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Work", 1, 2));
    final BPMNValue amount = new BPMNValue("amount");
    amount.setIntVal(Optional.of(20));
    instance.getValues().add(amount);
    final BPMNValue order = new BPMNValue("order");
    order.setObjectVal(Optional.of(applicationObject));
    instance.getValues().add(order);
    instance.getLog().add(new BPMNLogEntry(1, BPMNLogKind.INSTANCE_STARTED, "", "", utc(START)));
    instance.getDeadlines().add(new BPMNDeadline("Timeout", utc(START.plus(Duration.ofHours(1))), 1,
        3, Optional.empty()));
    return instance;
  }
  
  /** Changes everything that can be changed about an instance and what belongs to it. */
  protected void spoil(final BPMNInstance instance) {
    instance.setStatus(BPMNStatus.FAILED);
    instance.setFailure(Optional.of("spoiled"));
    instance.setUpdatedAt(utc(START.plus(Duration.ofDays(99))));
    instance.getTokens().get(0).setElement("X->Y");
    instance.getTokens().get(1).setIterations(7);
    instance.getTokens().add(new BPMNToken(BPMNTokenKind.EVENT, "Spoiled", 1, 0));
    instance.getValues().get(0).setIntVal(Optional.of(99));
    instance.getValues().remove(1);
    instance.getLog().get(0).setDetail("spoiled");
    instance.getLog().add(new BPMNLogEntry(2, BPMNLogKind.STEP_FAILED, "Spoiled", "", utc(START)));
    instance.getDeadlines().get(0).setRetries(0);
    instance.getDeadlines().add(new BPMNDeadline("Spoiled", utc(START), 1, 3, Optional.empty()));
    instance.getDefinition().setSource("spoiled");
  }
  
  @Test
  public void testWhatIsSavedIsACopy() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNInstance instance = sample(store);
    final String saved = describe(instance);
    store.saveInstance(instance);
    
    // the caller goes on with its object; the store does not follow
    spoil(instance);
    
    final BPMNInstance stored = store.findInstance("sample-1").orElseThrow();
    assertEquals(saved, describe(stored));
    assertEquals("process Sample { }", stored.getDefinition().getSource());
  }
  
  @Test
  public void testWhatIsHandedOutIsACopy() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNInstance instance = sample(store);
    final String saved = describe(instance);
    store.saveInstance(instance);
    
    final BPMNInstance first = store.findInstance("sample-1").orElseThrow();
    final BPMNInstance second = store.findInstance("sample-1").orElseThrow();
    final BPMNInstance listed = store.findInstances().get(0);
    
    // every part of an instance is an object of its own, each time
    assertNotSame(first, second);
    assertNotSame(first, listed);
    assertNotSame(first.getDefinition(), second.getDefinition());
    assertNotSame(first.getTokens().get(0), second.getTokens().get(0));
    assertNotSame(first.getValues().get(0), second.getValues().get(0));
    assertNotSame(first.getLog().get(0), second.getLog().get(0));
    assertNotSame(first.getDeadlines().get(0), second.getDeadlines().get(0));
    
    spoil(first);
    spoil(listed);
    
    assertEquals(saved, describe(second));
    assertEquals(saved, describe(store.findInstance("sample-1").orElseThrow()));
    assertEquals(saved, describe(store.findInstances().get(0)));
    assertEquals("process Sample { }", store.findDefinition("Sample", 1).orElseThrow().getSource());
  }
  
  @Test
  public void testObjectsOfTheApplicationAreNotCopied() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    store.saveInstance(sample(store));
    
    // the store keeps the reference; the object stays the one of the application
    assertSame(applicationObject, value(store.findInstance("sample-1").orElseThrow(), "order")
        .getObjectVal().orElseThrow());
    assertSame(applicationObject, value(store.findInstances().get(0), "order").getObjectVal()
        .orElseThrow());
  }
  
  @Test
  public void testDefinitionsAreCopied() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNDefinition definition = new BPMNDefinition("Sample", 1, "the source", utc(START));
    store.saveDefinition(definition);
    
    definition.setSource("changed after saving");
    store.findDefinition("Sample", 1).orElseThrow().setSource("changed after finding");
    store.findLatestDefinition("Sample").orElseThrow().setSource("changed after finding");
    store.findDefinitions().get(0).setSource("changed after finding");
    
    assertEquals("the source", store.findDefinition("Sample", 1).orElseThrow().getSource());
    assertEquals("the source", store.findLatestDefinition("Sample").orElseThrow().getSource());
    assertEquals("the source", store.findDefinitions().get(0).getSource());
  }
  
  @Test
  public void testDefinitionsAndInstancesAreFound() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    store.saveDefinition(new BPMNDefinition("Order", 1, "first", utc(START)));
    store.saveDefinition(new BPMNDefinition("Leave", 1, "other", utc(START)));
    store.saveDefinition(new BPMNDefinition("Order", 2, "second", utc(START)));
    
    assertEquals("first", store.findDefinition("Order", 1).orElseThrow().getSource());
    assertEquals("second", store.findLatestDefinition("Order").orElseThrow().getSource());
    assertEquals("other", store.findLatestDefinition("Leave").orElseThrow().getSource());
    assertTrue(store.findDefinition("Order", 3).isEmpty());
    assertTrue(store.findLatestDefinition("Unknown").isEmpty());
    assertEquals(List.of("Order:1", "Leave:1", "Order:2"), store.findDefinitions().stream().map(
        BPMNDefinition::getId).collect(Collectors.toList()));
    
    final BPMNDefinition order = store.findDefinition("Order", 1).orElseThrow();
    store.saveInstance(new BPMNInstance("b", order, BPMNStatus.ACTIVE, utc(START)));
    store.saveInstance(new BPMNInstance("a", order, BPMNStatus.ACTIVE, utc(START)));
    
    assertEquals("Order:1", store.findInstance("a").orElseThrow().getDefinition().getId());
    assertTrue(store.findInstance("c").isEmpty());
    // in the order in which they were saved first
    assertEquals(List.of("b", "a"), store.findInstances().stream().map(BPMNInstance::getInstanceId)
        .collect(Collectors.toList()));
    
    // saving again replaces the instance and keeps its place
    final BPMNInstance again = store.findInstance("b").orElseThrow();
    again.setStatus(BPMNStatus.COMPLETED);
    store.saveInstance(again);
    assertEquals(BPMNStatus.COMPLETED, store.findInstance("b").orElseThrow().getStatus());
    assertEquals(List.of("b", "a"), store.findInstances().stream().map(BPMNInstance::getInstanceId)
        .collect(Collectors.toList()));
  }
  
  @Test
  public void testAnInstanceNeedsAStoredDefinition() {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNDefinition notStored = new BPMNDefinition("Sample", 1, "the source", utc(START));
    
    assertThrows(IllegalArgumentException.class, () -> store.saveInstance(new BPMNInstance("a",
        notStored, BPMNStatus.ACTIVE, utc(START))));
    assertTrue(store.findInstances().isEmpty());
  }
  
  @Test
  public void testTheEngineReturnsAnInstanceThatIsNotTheStoredOne() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(ORDER_V1);
    final BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
    final String id = instance.getInstanceId();
    final String started = describe(instance);
    
    // what the application does with the result of a call does not reach the store
    instance.setStatus(BPMNStatus.COMPLETED);
    instance.getTokens().clear();
    instance.getValues().clear();
    instance.getLog().clear();
    
    assertEquals(started, describe(engine.findInstance(id).orElseThrow()));
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
    assertEquals(BPMNStatus.ACTIVE, engine.completeTask(id, "Check").getStatus());
  }
  
  @Test
  public void testAFailedStepLeavesTheStoredInstanceUntouched() {
    final MovableClock clock = new MovableClock(START);
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store).withClock(clock);
    engine.deploy(STRICT);
    final String id = engine.start("Strict", Map.of("amount", 20)).getInstanceId();
    final BPMNInstance before = store.findInstance(id).orElseThrow();
    final int savesBefore = store.saves;
    
    // an hour later the step fails: the gateway has no flow for the amount
    clock.now = START.plus(Duration.ofHours(1));
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Check"));
    assertTrue(e.getMessage().contains("0xWFM9208"), e.getMessage());
    
    final BPMNInstance after = store.findInstance(id).orElseThrow();
    // one entry more in the log, and it says what failed, why and when
    assertEquals(before.getLog().size() + 1, after.getLog().size());
    final BPMNLogEntry last = after.getLog().get(after.getLog().size() - 1);
    assertEquals(BPMNLogKind.STEP_FAILED, last.getKind());
    assertEquals("Check", last.getElement());
    assertTrue(last.getDetail().contains("0xWFM9208"), last.getDetail());
    assertEquals(utc(clock.now), last.getOccurredAt());
    assertEquals(before.getLog().get(before.getLog().size() - 1).getNumber() + 1, last.getNumber());
    // that entry is all: status, tokens, values, the log up to it, deadlines and both points in
    // time are what they were
    after.getLog().remove(last);
    assertEquals(describe(before), describe(after));
    assertEquals(utc(START), after.getUpdatedAt());
    assertEquals(savesBefore + 1, store.saves);
  }
  
  @Test
  public void testAFailedStepDoesNotStoreTheValuesThatCameWithIt() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(STRICT);
    final String id = engine.start("Strict", Map.of("amount", 20)).getInstanceId();
    
    // the step gets a new value and fails with it
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Check", Map.of(
        "amount", 50)));
    
    assertEquals(20, engine.getVariables(id).get("amount"));
    assertEquals(Optional.of(20), value(engine.findInstance(id).orElseThrow(), "amount")
        .getIntVal());
    assertEquals(List.of("Check"), engine.getEnabledSignals(id));
  }
  
  @Test
  public void testACallThatIsRejectedStoresNothing() {
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    engine.deploy(STRICT);
    final String id = engine.start("Strict", Map.of("amount", 20)).getInstanceId();
    final String before = describe(store.findInstance(id).orElseThrow());
    final int savesBefore = store.saves;
    
    // a mistake of the caller is no step of the instance: not even the log gets an entry
    assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Unknown"));
    assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Check", Map.of(
        "amount", "a lot")));
    assertThrows(IllegalArgumentException.class, () -> engine.setVariables(id, Map.of("unknown",
        1)));
    
    assertEquals(before, describe(store.findInstance(id).orElseThrow()));
    assertEquals(savesBefore, store.saves);
  }
  
  @Test
  public void testASuccessfulCallSavesTheInstanceOnce() {
    final CountingStore store = new CountingStore();
    final ProcessEngine engine = new ProcessEngine(store);
    engine.deploy(ORDER_V1);
    
    final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
    assertEquals(1, store.saves);
    engine.completeTask(id, "Check");
    assertEquals(2, store.saves);
    engine.setVariables(id, Map.of("amount", 7));
    assertEquals(3, store.saves);
    
    // a query saves nothing
    engine.getEnabledSignals(id);
    engine.getVariables(id);
    engine.findInstance(id);
    assertEquals(3, store.saves);
  }
  
  @Test
  public void testAFailedDeadlineOnlyChangesTheDeadlineAndTheLog() {
    final MovableClock clock = new MovableClock(START);
    final ProcessEngine engine = new ProcessEngine().withClock(clock);
    engine.deploy("""
        process Fragile {
          data ready : boolean;
          start event Start;
          event Later catch timer [after PT1H];
          split xor Ready;
          task Go;
          task Never;
          end event Done;
          Start -> Later -> Ready;
          Ready -> [ready] Go -> Done;
          Ready -> [ready && !ready] Never -> Done;
        }
        """);
    final String id = engine.start("Fragile", Map.of("ready", false)).getInstanceId();
    final BPMNInstance before = engine.findInstance(id).orElseThrow();
    
    clock.now = START.plus(Duration.ofHours(1));
    assertTrue(engine.executeDueDeadlines().isEmpty());
    
    final BPMNInstance after = engine.findInstance(id).orElseThrow();
    // the deadline has one retry less and the reason
    assertEquals(1, after.getDeadlines().size());
    final BPMNDeadline deadline = after.getDeadlines().get(0);
    assertEquals("Later", deadline.getEvent());
    assertEquals(before.getDeadlines().get(0).getDueAt(), deadline.getDueAt());
    assertEquals(ProcessEngine.DEFAULT_RETRIES - 1, deadline.getRetries());
    assertTrue(deadline.getFailure().orElse("").contains("0xWFM9208"));
    // the log has the failed step
    assertEquals(before.getLog().size() + 1, after.getLog().size());
    final BPMNLogEntry last = after.getLog().get(after.getLog().size() - 1);
    assertEquals(BPMNLogKind.STEP_FAILED, last.getKind());
    assertEquals("Later", last.getElement());
    // everything else is what it was
    after.getLog().remove(last);
    after.setDeadlines(before.getDeadlines());
    assertEquals(describe(before), describe(after));
  }
  
}
