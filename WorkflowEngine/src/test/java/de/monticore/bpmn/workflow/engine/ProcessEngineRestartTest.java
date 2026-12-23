/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.io.paths.MCPath;
import de.se_rwth.commons.logging.Log;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * A second engine over the same store continues the instances of the first one. The engine holds
 * nothing of an instance between two calls, so replacing it at any point must not make a
 * difference: every scenario runs twice, once with one engine and once with a new engine before
 * every call, and both runs are compared after every call.
 *
 * <p>The run with one engine always uses the store in memory. The runs with a new engine before
 * every call use the stores of {@link #newStores()}, so a subclass repeats every scenario over
 * other stores, cf. {@link ProcessEngineRowOrderTest}.
 */
public class ProcessEngineRestartTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
  /** One call of a scenario for the instance of the run. */
  @FunctionalInterface
  protected interface Call {
    
    void apply(ProcessEngine engine, String instanceId, MovableClock clock);
    
  }
  
  /** What a run of a scenario leaves behind. */
  protected static class Run {
    
    protected BPMNStateStore store;
    
    protected String instanceId;
    
    /** What could be seen of the instance after the start and after every call. */
    protected final List<String> pictures = new ArrayList<>();
    
    /** The instance as it was stored after the start and after every call. */
    protected final List<BPMNInstance> states = new ArrayList<>();
    
    protected BPMNInstance last() {
      return states.get(states.size() - 1);
    }
    
  }
  
  /**
   * Runs a scenario: deploys the model, starts an instance and performs the calls.
   *
   * @param store where the run keeps its state
   * @param restarting whether a new engine over the same store takes over before every call and
   * before every look at the instance
   */
  protected Run run(final BPMNStateStore store, final boolean restarting, final String source,
      final Map<String, Object> variables, final List<Call> calls) {
    final Run run = new Run();
    run.store = store;
    final MovableClock clock = new MovableClock(START);
    ProcessEngine engine = new ProcessEngine(run.store).withClock(clock);
    final String processName = engine.deploy(source).getProcessModelName();
    if (restarting) {
      engine = new ProcessEngine(run.store).withClock(clock);
    }
    run.instanceId = engine.start(processName, variables).getInstanceId();
    for (int i = 0; i <= calls.size(); i++) {
      if (restarting) {
        engine = new ProcessEngine(run.store).withClock(clock);
      }
      run.pictures.add(picture(engine, run.instanceId));
      run.states.add(run.store.findInstance(run.instanceId).orElseThrow());
      if (i < calls.size()) {
        if (restarting) {
          engine = new ProcessEngine(run.store).withClock(clock);
        }
        calls.get(i).apply(engine, run.instanceId, clock);
      }
    }
    return run;
  }
  
  /**
   * Runs a scenario with one engine and with a new engine before every call and makes sure that
   * nobody can tell the difference. The run with one engine uses the store in memory; the run with
   * the restarts is repeated for every store of {@link #newStores()}. The pictures that are
   * compared give the rows of an instance by their content, cf. {@link #describe(BPMNInstance)}.
   *
   * @return the last run with the restarts
   */
  protected Run runBothWays(final String source, final Map<String, Object> variables,
      final List<Call> calls) {
    final Run oneEngine = run(new InMemoryBPMNStateStore(), false, source, variables, calls);
    Run restarted = null;
    for (BPMNStateStore store : newStores()) {
      restarted = run(store, true, source, variables, calls);
      for (int i = 0; i < oneEngine.pictures.size(); i++) {
        assertEquals(oneEngine.pictures.get(i), restarted.pictures.get(i), (i == 0
            ? "after the start" : "after call " + i) + " over " + store);
      }
    }
    return restarted;
  }
  
  protected static Call complete(final String activity) {
    return (engine, id, clock) -> engine.completeTask(id, activity);
  }
  
  protected static Call complete(final String activity, final Map<String, Object> variables) {
    return (engine, id, clock) -> engine.completeTask(id, activity, variables);
  }
  
  protected static Call trigger(final String event) {
    return (engine, id, clock) -> engine.triggerEvent(id, event);
  }
  
  /** @return the rows of the tokens of one kind: element, number and iterations */
  protected static List<String> rows(final BPMNInstance instance, final BPMNTokenKind kind) {
    return instance.getTokens().stream().filter(token -> token.getKind() == kind).sorted((a,
        b) -> Integer.compare(a.getNumber(), b.getNumber())).map(token -> token.getElement() + " "
            + token.getNumber() + " " + token.getIterations()).collect(Collectors.toList());
  }
  
  @Test
  public void testSeveralTokensOnOneFlowAreContinued() {
    // three tokens reach the flow before the event; the event takes one at a time
    final Run run = runBothWays(corpus("K04TwoTokensOnOneFlow"), Map.of(), List.of(trigger("Gate"),
        trigger("Gate"), trigger("Gate"), complete("Work"), complete("Work"), complete("Work")));
    
    // after the start: one token armed the event, two wait on the same flow, as two rows
    assertEquals(List.of("Join->Gate 1 0", "Join->Gate 2 0"), rows(run.states.get(0),
        BPMNTokenKind.FLOW));
    assertEquals(List.of("Gate 1 0"), rows(run.states.get(0), BPMNTokenKind.EVENT));
    // after the third occurrence: the task runs for the first token, the two others wait behind
    assertEquals(List.of("Gate->Work 1 0", "Gate->Work 2 0"), rows(run.states.get(3),
        BPMNTokenKind.FLOW));
    assertEquals(List.of("Work 1 0"), rows(run.states.get(3), BPMNTokenKind.ACTIVITY));
    assertTrue(rows(run.states.get(3), BPMNTokenKind.EVENT).isEmpty());
    // every token arrived
    assertEquals(BPMNStatus.COMPLETED, run.last().getStatus());
    assertEquals(3, trail(run.last()).stream().filter("EVENT_OCCURRED Done"::equals).count());
    assertEquals(3, trail(run.last()).stream().filter("ACTIVITY_ENDED Work"::equals).count());
  }
  
  @Test
  public void testParallelFlowsBetweenTheSameElementsAreContinued() {
    final Run run = runBothWays(corpus("K04ParallelDuplicateFlow"), Map.of(), List.of(complete("A"),
        complete("B"), complete("C"), complete("B")));
    
    // the second flow from A to B has its own name, and its token waits while B runs
    assertEquals(List.of("C", "B"), tokens(run.states.get(1), BPMNTokenKind.ACTIVITY));
    assertTrue(tokens(run.states.get(1), BPMNTokenKind.FLOW).contains("A->B#1"), String.valueOf(
        run.states.get(1).getTokens()));
    assertEquals(BPMNStatus.COMPLETED, run.last().getStatus());
    assertEquals(2, trail(run.last()).stream().filter("ACTIVITY_ENDED B"::equals).count());
  }
  
  @Test
  public void testLoopCountersAreContinued() {
    // the condition never holds, so the loop ends by its maximum of five iterations
    final Run run = runBothWays(corpus("K18LoopUntilMax"), Map.of("shiny", false), List.of(complete(
        "Polish"), complete("Polish"), complete("Polish"), complete("Polish"), complete("Polish")));
    
    // the iterations are counted with the token of the activity, across the engines
    for (int completed = 0; completed < 5; completed++) {
      assertEquals(List.of("Polish 1 " + completed), rows(run.states.get(completed),
          BPMNTokenKind.ACTIVITY));
      assertEquals(BPMNStatus.ACTIVE, run.states.get(completed).getStatus());
    }
    assertEquals(BPMNStatus.COMPLETED, run.last().getStatus());
    assertTrue(run.last().getTokens().isEmpty());
    assertEquals(5, trail(run.last()).stream().filter("ACTIVITY_ENDED Polish"::equals).count());
  }
  
  @Test
  public void testTheOrderOfTheRunningActivitiesIsContinued() {
    final Run run = runBothWays(corpus("K18RepeatKeepsPosition"), Map.of("ok", false), List.of(
        complete("Looping"), complete("Restarting"), complete("Kill")));
    
    assertEquals(List.of("Restarting 1 0", "Looping 2 0", "Beside 3 0", "Kill 4 0"), rows(run.states
        .get(0), BPMNTokenKind.ACTIVITY));
    // an activity that repeats keeps its place and counts
    assertEquals(List.of("Restarting 1 0", "Looping 2 1", "Beside 3 0", "Kill 4 0"), rows(run.states
        .get(1), BPMNTokenKind.ACTIVITY));
    // an activity that is reached again through a gateway is the last one
    assertEquals(List.of("Looping 1 1", "Beside 2 0", "Kill 3 0", "Restarting 4 0"), rows(run.states
        .get(2), BPMNTokenKind.ACTIVITY));
    // the terminate end event cancels in that order
    assertEquals(BPMNStatus.TERMINATED, run.last().getStatus());
    assertEquals(List.of("ACTIVITY_CANCELLED Looping", "ACTIVITY_CANCELLED Beside",
        "ACTIVITY_CANCELLED Restarting"), trail(run.last()).stream().filter(entry -> entry
            .startsWith("ACTIVITY_CANCELLED")).collect(Collectors.toList()));
  }
  
  @Test
  public void testWaitingEventsAndTheirDeadlinesAreContinued() {
    final Instant nextDay = START.plus(Duration.ofDays(1));
    final Run run = runBothWays(corpus("K17TerminateProcess"), Map.of(), List.of(
        // three hours later the signal opens the gate
        (engine, id, clock) -> {
          clock.now = START.plus(Duration.ofHours(3));
          engine.triggerEvent(id, "Gate");
        },
        // the next day the first timer is due, the second one is not
        (engine, id, clock) -> {
          clock.now = nextDay;
          assertEquals(1, engine.executeDueDeadlines().size());
        }, complete("Kill")));
    
    // the events wait in the order in which they were armed, not in the order of the model
    assertEquals(List.of("FastTimer 1 0", "Gate 2 0"), rows(run.states.get(0),
        BPMNTokenKind.EVENT));
    assertEquals(List.of("FastTimer 1 0", "SlowTimer 2 0"), rows(run.states.get(1),
        BPMNTokenKind.EVENT));
    assertEquals(List.of("Earlier 1 0", "Kill 2 0", "Later 3 0"), rows(run.states.get(1),
        BPMNTokenKind.ACTIVITY));
    // each timer runs from the moment its event was armed; a deadline is identified by its event,
    // the order of the stored rows says nothing
    assertEquals(List.of("FastTimer " + utc(nextDay), "SlowTimer " + utc(START.plus(Duration
        .ofHours(51)))), run.states.get(1).getDeadlines().stream().map(deadline -> deadline
            .getEvent() + " " + deadline.getDueAt()).sorted().collect(Collectors.toList()));
    // the timer that was executed by the new engine is gone, the other one is kept
    assertEquals(List.of("SlowTimer 1 0"), rows(run.states.get(2), BPMNTokenKind.EVENT));
    assertEquals(List.of("SlowTimer"), run.states.get(2).getDeadlines().stream().map(
        BPMNDeadline::getEvent).collect(Collectors.toList()));
    assertTrue(trail(run.states.get(2)).contains("EVENT_OCCURRED FastTimer"));
    // the end takes the tokens and the deadlines with it
    assertEquals(BPMNStatus.TERMINATED, run.last().getStatus());
    assertTrue(run.last().getTokens().isEmpty());
    assertTrue(run.last().getDeadlines().isEmpty());
  }
  
  @Test
  public void testTheEventsThatOccurredComeBackFromTheLog() {
    // the model has every kind of intermediate event; many of them occur within one call
    final Run run = runBothWays(corpus("K11IntermediateEvents"), Map.of("n", 5), List.of(complete(
        "Book"), trigger("Go"), trigger("Heard"), trigger("Enough"), trigger("Later"), trigger(
            "Any"), trigger("Each")));
    
    // a call checks that its log yields the events the interpreter holds (0xWFE0203); here that
    // held for every call although each one began with what an engine read from the log
    assertEquals(BPMNStatus.COMPLETED, run.last().getStatus());
    final List<String> occurred = trail(run.last()).stream().filter(entry -> entry.startsWith(
        "EVENT_OCCURRED")).collect(Collectors.toList());
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_OCCURRED Go", "EVENT_OCCURRED Heard",
        "EVENT_OCCURRED Enough", "EVENT_OCCURRED Later", "EVENT_OCCURRED Any",
        "EVENT_OCCURRED Each", "EVENT_OCCURRED Tell", "EVENT_OCCURRED Raise", "EVENT_OCCURRED Both",
        "EVENT_OCCURRED Reached", "EVENT_OCCURRED Undo", "EVENT_OCCURRED Done"), occurred);
  }
  
  /** What a new engine does with an instance that has ended: it reads it and leaves it alone. */
  protected void assertEndedInstanceIsKept(final Run run, final BPMNStatus status) {
    final String id = run.instanceId;
    final BPMNInstance ended = run.last();
    assertEquals(status, ended.getStatus());
    final String stored = describe(ended);
    final Map<String, Object> values = new ProcessEngine(run.store).getVariables(id);
    
    final ProcessEngine engine = new ProcessEngine(run.store).withClock(new MovableClock(START.plus(
        Duration.ofDays(365))));
    assertEquals(stored, describe(engine.findInstance(id).orElseThrow()));
    assertTrue(engine.getEnabledSignals(id).isEmpty());
    assertTrue(engine.getOpenActivities(id).isEmpty());
    assertTrue(engine.getOpenEvents(id).isEmpty());
    assertEquals(values, engine.getVariables(id));
    
    final String anyName = "Anything";
    final IllegalStateException e = assertThrows(IllegalStateException.class, () -> engine
        .setVariables(id, Map.of()));
    assertEquals("The instance '" + id + "' is " + status + " and cannot be advanced.", e
        .getMessage());
    assertThrows(IllegalStateException.class, () -> engine.completeTask(id, anyName));
    assertThrows(IllegalStateException.class, () -> engine.signal(id, anyName, Map.of()));
    assertTrue(engine.executeDueDeadlines().isEmpty());
    
    // none of that changed what is stored
    assertEquals(stored, describe(run.store.findInstance(id).orElseThrow()));
  }
  
  @Test
  public void testACompletedInstanceIsKept() {
    final Run run = runBothWays(ORDER_V1, Map.of("amount", 150), List.of(complete("Check"),
        complete("Approve")));
    
    assertEndedInstanceIsKept(run, BPMNStatus.COMPLETED);
    assertTrue(run.last().getTokens().isEmpty());
    assertEquals(150, new ProcessEngine(run.store).getVariables(run.instanceId).get("amount"));
  }
  
  @Test
  public void testATerminatedInstanceIsKept() {
    final Run run = runBothWays(corpus("K17TerminateProcess"), Map.of(), List.of(complete("Kill")));
    
    assertEndedInstanceIsKept(run, BPMNStatus.TERMINATED);
    assertTrue(run.last().getTokens().isEmpty());
    assertTrue(run.last().getDeadlines().isEmpty());
    assertEquals("INSTANCE_TERMINATED ", trail(run.last()).get(trail(run.last()).size() - 1));
  }
  
  @Test
  public void testAFailedInstanceIsKept() {
    // an error that nothing catches fails the instance while a task runs and a timer waits
    final Run run = runBothWays(corpus("K15ErrorNotCaught"), Map.of(), List.of(complete("CheckData",
        Map.of("valid", false))));
    
    assertEndedInstanceIsKept(run, BPMNStatus.FAILED);
    assertTrue(run.last().getFailure().orElse("").contains("invalidInput"), String.valueOf(run
        .last().getFailure()));
    assertTrue(run.last().getTokens().isEmpty());
    assertTrue(run.last().getDeadlines().isEmpty());
    assertEquals(false, new ProcessEngine(run.store).getVariables(run.instanceId).get("valid"));
    assertTrue(trail(run.last()).contains("ACTIVITY_CANCELLED Beside"));
    assertEquals("INSTANCE_FAILED ", trail(run.last()).get(trail(run.last()).size() - 1));
  }
  
  @Test
  public void testADeadlockedInstanceIsKept() {
    final Run run = runBothWays(corpus("K24Deadlock"), Map.of("left", true), List.of(complete(
        "A")));
    
    assertEndedInstanceIsKept(run, BPMNStatus.FAILED);
    // the engine found the deadlock, not the interpreter: the token is still where it is stuck
    assertTrue(run.last().getFailure().orElse("").startsWith("Deadlock: "), String.valueOf(run
        .last().getFailure()));
    assertEquals(List.of("A->Join"), tokens(run.last(), BPMNTokenKind.FLOW));
  }
  
  @Test
  public void testAnObjectOfTheApplicationIsContinuedByReference() {
    final ProcessEngineDataObjectTest.Checker checker = new ProcessEngineDataObjectTest.Checker(
        "c-1", false);
    final ProcessEngine before = new ProcessEngine(newStore()).withSymbolPath(
        ProcessEngineDataObjectTest.SYMBOLS);
    before.deploy(ProcessEngineDataObjectTest.STOCK);
    final String id = before.start("Stock", Map.of("order", ProcessEngineDataObjectTest.order(2,
        50.0, false), "checker", checker)).getInstanceId();
    
    // the new engine needs the symbols of the class diagram as the first one did
    final ProcessEngine after = new ProcessEngine(before.getStore()).withSymbolPath(
        ProcessEngineDataObjectTest.SYMBOLS);
    assertSame(checker, after.getVariables(id).get("checker"));
    
    checker.setAllProductsAvailable(true);
    after.completeTask(id, "Count");
    assertEquals(List.of("Ship"), after.getEnabledSignals(id));
  }
  
  @Test
  public void testTheSecondEngineContinuesTheVersions() {
    final ProcessEngine before = new ProcessEngine(newStore());
    before.deploy(ORDER_V1);
    final String running = before.start("Order", Map.of("amount", 150)).getInstanceId();
    
    final ProcessEngine after = new ProcessEngine(before.getStore());
    // it starts instances of a version it did not deploy itself
    final BPMNInstance started = after.start("Order", Map.of("amount", 5));
    assertEquals("Order:1", started.getDefinition().getId());
    // its deployment gets the next version, and the instances keep theirs
    final BPMNDefinition second = after.deploy(ORDER_V2);
    assertEquals(2, second.getVersion());
    after.completeTask(running, "Check");
    assertEquals(BPMNStatus.COMPLETED, after.completeTask(running, "Approve").getStatus());
    
    final BPMNInstance newer = after.startVersion("Order", 2, Map.of("amount", 150));
    after.completeTask(newer.getInstanceId(), "Check");
    after.completeTask(newer.getInstanceId(), "Approve");
    assertEquals(List.of("Archive"), after.getEnabledSignals(newer.getInstanceId()));
    
    // the first engine is still there and sees all of it: nothing is kept in an engine
    assertEquals(List.of("Archive"), before.getEnabledSignals(newer.getInstanceId()));
    assertEquals("Order:2", before.start("Order", Map.of("amount", 1)).getDefinition().getId());
    assertEquals(4, before.getStore().findInstances().size());
  }
  
  @Test
  public void testATokenThatIsNotOfTheProcessIsNotLeftOut() {
    final ProcessEngine before = new ProcessEngine(newStore());
    before.deploy(ORDER_V1);
    final String id = before.start("Order", Map.of("amount", 150)).getInstanceId();
    final BPMNInstance stored = before.getStore().findInstance(id).orElseThrow();
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Archive", 2, 0));
    before.getStore().saveInstance(stored);
    
    final ProcessEngine after = new ProcessEngine(before.getStore());
    
    // the instance without that token would be another one than the one that is stored
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> after
        .getEnabledSignals(id));
    assertTrue(e.getMessage().contains("0xWFE0209"), e.getMessage());
    assertTrue(e.getMessage().contains("names the activity 'Archive'"), e.getMessage());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * An engine that is started without the symbol path of the first one reads the stored model
   * without the class diagram of its data objects. A call for an instance of that model keeps the
   * values of the instance.
   */
  @Test
  public void testAnEngineWithoutTheSymbolPathOfTheFirstOneKeepsTheValues() {
    final BPMNStateStore store = newStore();
    final ProcessEngine before = new ProcessEngine(store).withSymbolPath(Path.of("examples"));
    before.deploy(ProcessEngineDataObjectTest.STOCK);
    final Map<String, Object> order = new LinkedHashMap<>();
    order.put("numberOfOrderedProducts", 2);
    final Map<String, Object> checker = Map.of("allProductsAvailable", true);
    final String id = before.start("Stock", Map.of("order", order, "checker", checker))
        .getInstanceId();
    assertEquals(2, before.getVariables(id).size());
    
    // the restart: the global scope of MontiCore is new and the new engine has no symbol path
    setUp();
    WorkflowMill.globalScope().setSymbolPath(new MCPath());
    final ProcessEngine after = new ProcessEngine(store);
    after.setVariables(id, Map.of());
    
    assertSame(order, after.getVariables(id).get("order"));
    assertSame(checker, after.getVariables(id).get("checker"));
    assertEquals(2, after.getVariables(id).size());
  }
  
  @Test
  public void testTheValuesAreGivenInTheOrderOfTheirNames() {
    final Map<String, Object> values = Map.of("amount", 150, "approved", false, "ratio", 0.25,
        "code", "abc", "stock", 3);
    for (BPMNStateStore store : newStores()) {
      final ProcessEngine before = new ProcessEngine(store);
      before.deploy(corpus("K22DataTypes"));
      final String id = before.start("K22DataTypes", values).getInstanceId();
      
      // neither the order of the model (ratio before code) nor the order of the stored rows
      final ProcessEngine after = new ProcessEngine(store);
      for (int read = 0; read < 5; read++) {
        assertEquals(List.of("amount", "approved", "code", "ratio", "stock"), new ArrayList<>(after
            .getVariables(id).keySet()), store.toString());
      }
      assertEquals(values, after.getVariables(id));
    }
  }
  
}
