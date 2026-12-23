/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Timers. An event with a timer gets a deadline of the instance when it is armed, and the event
 * occurs when the engine is asked to execute the deadlines that are due.
 *
 * <p>The engines of these tests keep their state in the stores of {@link #newStores()}, so a
 * subclass repeats every scenario over other stores, cf. {@link ProcessEngineTimerRowOrderTest}.
 */
public class ProcessEngineTimerJobTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
  protected static final String REMINDER = """
      package de.monticore.bpmn.workflow.engine;
      
      process Reminder {
        start event Requested;
        task SendOffer;
        event GracePeriod catch timer [after P1D];
        task CloseOffer;
        end event Closed;
      
        Requested -> SendOffer -> GracePeriod -> CloseOffer -> Closed;
      }
      """;
  
  protected ProcessEngine engineAt(final Instant now) {
    return new ProcessEngine(newStore()).withClock(Clock.fixed(now, ZoneOffset.UTC));
  }
  
  @Test
  public void testWaitingForATimerCreatesADeadline() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(REMINDER);
    
    BPMNInstance instance = engine.start("Reminder");
    assertTrue(deadlines(engine).isEmpty()); // nothing waits for a timer yet
    
    instance = engine.completeTask(instance.getInstanceId(), "SendOffer");
    
    // the instance waits for the timer and does not occupy anything but a row for the deadline
    assertEquals(List.of("GracePeriod"), engine.getEnabledSignals(instance.getInstanceId()));
    final List<BPMNDeadline> deadlines = deadlines(engine);
    assertEquals(1, deadlines.size());
    assertEquals("GracePeriod", deadlines.get(0).getEvent());
    assertEquals(utc(START.plus(Duration.ofDays(1))), deadlines.get(0).getDueAt());
  }
  
  @Test
  public void testADueDeadlineContinuesTheInstance() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(REMINDER);
    
    final BPMNInstance instance = engine.start("Reminder");
    engine.completeTask(instance.getInstanceId(), "SendOffer");
    
    // nothing is due one hour later
    assertTrue(engine.executeDueDeadlines(START.plus(Duration.ofHours(1))).isEmpty());
    assertEquals(List.of("GracePeriod"), engine.getEnabledSignals(instance.getInstanceId()));
    
    // one day later the timer elapsed
    final List<BPMNInstance> executed = engine.executeDueDeadlines(START.plus(Duration.ofDays(1)));
    assertEquals(1, executed.size());
    assertEquals(List.of("CloseOffer"), engine.getEnabledSignals(instance.getInstanceId()));
    
    // the deadline is done and has been removed
    assertTrue(deadlines(engine).isEmpty());
  }
  
  @Test
  public void testDeadlinesAreRemovedWhenTheInstanceEnds() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(REMINDER);
    
    final BPMNInstance instance = engine.start("Reminder");
    engine.completeTask(instance.getInstanceId(), "SendOffer");
    engine.triggerEvent(instance.getInstanceId(), "GracePeriod"); // triggered by hand instead
    final BPMNInstance finished = engine.completeTask(instance.getInstanceId(), "CloseOffer");
    
    assertEquals(BPMNStatus.COMPLETED, finished.getStatus());
    assertTrue(deadlines(engine, instance.getInstanceId()).isEmpty());
  }
  
  @Test
  public void testABoundaryTimerCancelsTheActivity() {
    final String withTimeout = """
        package de.monticore.bpmn.workflow.engine;
        
        process Approval {
          start event Requested;
          user task Approve {
            webservice = ##unspecified;
            boundary event Timeout catch timer [after PT2H];
          }
          task Escalate;
          end event Granted;
          end event Escalated;
        
          Requested -> Approve -> Granted;
          Timeout -> Escalate -> Escalated;
        }
        """;
    final ProcessEngine engine = engineAt(START);
    engine.deploy(withTimeout);
    
    final BPMNInstance instance = engine.start("Approval");
    // the task can be completed and its boundary timer can occur
    assertEquals(List.of("Approve", "Timeout"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(List.of("Approve"), engine.getOpenActivities(instance.getInstanceId()));
    
    // the boundary timer is armed while the activity runs
    final List<BPMNDeadline> deadlines = deadlines(engine);
    assertEquals(1, deadlines.size());
    assertEquals(utc(START.plus(Duration.ofHours(2))), deadlines.get(0).getDueAt());
    
    engine.executeDueDeadlines(START.plus(Duration.ofHours(2)));
    
    // the interrupting boundary event cancelled the activity and took the other path
    assertEquals(List.of("Escalate"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  protected static final String REMINDING = """
      package de.monticore.bpmn.workflow.engine;
      
      process Reminding {
        start event Requested;
        task Approve {
          boundary event Remind catch noninterrupt timer [after PT1H];
        }
        task SendReminder;
        end event Granted;
        end event Reminded;
      
        Requested -> Approve -> Granted;
        Remind -> SendReminder -> Reminded;
      }
      """;
  
  @Test
  public void testANonInterruptingBoundaryTimerOccursOnce() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(REMINDING);
    final BPMNInstance instance = engine.start("Reminding");
    
    assertEquals(1, engine.executeDueDeadlines(START.plus(Duration.ofHours(1))).size());
    assertEquals(List.of("Approve", "SendReminder"), engine.getOpenActivities(instance
        .getInstanceId()));
    
    // the activity still runs, but the timer has occurred and does not occur again
    assertTrue(deadlines(engine).isEmpty());
    assertTrue(engine.executeDueDeadlines(START.plus(Duration.ofHours(2))).isEmpty());
    assertTrue(engine.executeDueDeadlines(START.plus(Duration.ofDays(9))).isEmpty());
    assertEquals(List.of("Approve", "SendReminder"), engine.getOpenActivities(instance
        .getInstanceId()));
    assertEquals(1, engine.findInstance(instance.getInstanceId()).orElseThrow().getLog().stream()
        .filter(e -> e.getElement().equals("Remind")).count());
  }
  
  @Test
  public void testARepeatingTimerGetsADeadlineForEveryOccurrence() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(REMINDING.replace("after PT1H", "2 times every PT1H"));
    final BPMNInstance instance = engine.start("Reminding");
    
    assertEquals(utc(START.plus(Duration.ofHours(1))), deadlines(engine).get(0).getDueAt());
    assertEquals(1, engine.executeDueDeadlines(START.plus(Duration.ofHours(1))).size());
    
    // the second occurrence is scheduled one period after the first one
    assertEquals(utc(START.plus(Duration.ofHours(2))), deadlines(engine).get(0).getDueAt());
    engine.completeTask(instance.getInstanceId(), "SendReminder");
    assertEquals(1, engine.executeDueDeadlines(START.plus(Duration.ofHours(2))).size());
    
    // the timer was limited to two occurrences
    assertTrue(deadlines(engine).isEmpty());
    assertTrue(engine.executeDueDeadlines(START.plus(Duration.ofHours(3))).isEmpty());
  }
  
  @Test
  public void testATimerRunsAnewWhenItsActivityStartsAgain() {
    final ProcessEngine engine = new ProcessEngine(newStore());
    engine.deploy("""
        process Rework {
          data accepted : boolean;
          start event Start;
          task Work {
            boundary event Late catch noninterrupt timer [after P1D];
          }
          task Remind;
          split xor Accepted;
          end event Done;
          end event Reminded;
          Start -> Work -> Accepted;
          Accepted -> [accepted] Done;
          Accepted -> [_] Work;
          Late -> Remind -> Reminded;
        }
        """);
    final MutableClock clock = new MutableClock(START);
    engine.withClock(clock);
    final BPMNInstance instance = engine.start("Rework");
    assertEquals(utc(START.plus(Duration.ofDays(1))), deadlines(engine).get(0).getDueAt());
    
    // the activity ends and starts again in one step, half a day later
    clock.now = START.plus(Duration.ofHours(12));
    engine.completeTask(instance.getInstanceId(), "Work", Map.of("accepted", false));
    
    assertEquals(List.of("Work"), engine.getOpenActivities(instance.getInstanceId()));
    assertEquals(utc(START.plus(Duration.ofHours(36))), deadlines(engine).get(0).getDueAt());
  }
  
  /**
   * Two tokens at one event based gateway: the payment decides the race of the first one only.
   * The race of the second one begins then, and its timer runs from that moment.
   */
  @Test
  public void testATimerBehindAnEventBasedGatewayRunsAnewForTheNextToken() {
    final ProcessEngine engine = new ProcessEngine(newStore());
    engine.deploy("""
        process TwoOrders {
          message payment : String;
          start event Start;
          split and Both;
          task First;
          task Second;
          merge xor Entry;
          split receive first Wait;
          event Paid catch message payment;
          event Expired catch timer [after P7D];
          task Ship;
          task Cancel;
          end event Done;
          Start -> Both;
          Both -> First -> Entry;
          Both -> Second -> Entry;
          Entry -> Wait;
          Wait -> Paid -> Ship -> Done;
          Wait -> Expired -> Cancel -> Done;
        }
        """);
    final MutableClock clock = new MutableClock(START);
    engine.withClock(clock);
    final String id = engine.start("TwoOrders").getInstanceId();
    engine.completeTask(id, "First");
    engine.completeTask(id, "Second");
    assertEquals(1, deadlines(engine).size());
    assertEquals(utc(START.plus(Duration.ofDays(7))), deadlines(engine).get(0).getDueAt());
    
    clock.now = START.plus(Duration.ofDays(2));
    engine.triggerEvent(id, "Paid");
    
    assertEquals(List.of("Paid", "Expired"), engine.getOpenEvents(id));
    assertEquals(1, deadlines(engine).size());
    assertEquals(utc(START.plus(Duration.ofDays(9))), deadlines(engine).get(0).getDueAt());
    
    // nobody pays for the second order
    assertTrue(engine.executeDueDeadlines(START.plus(Duration.ofDays(8))).isEmpty());
    assertEquals(1, engine.executeDueDeadlines(START.plus(Duration.ofDays(9))).size());
    assertEquals(List.of(), engine.getOpenEvents(id));
    assertEquals(List.of("Ship", "Cancel"), engine.getOpenActivities(id));
    engine.completeTask(id, "Ship");
    assertEquals(BPMNStatus.COMPLETED, engine.completeTask(id, "Cancel").getStatus());
  }
  
  protected static final String FRAGILE = """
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
      """;
  
  @Test
  public void testADeadlineThatFailsIsRetriedAndThenKept() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(FRAGILE);
    final BPMNInstance instance = engine.start("Fragile", Map.of("ready", false));
    final Instant later = START.plus(Duration.ofHours(1));
    
    // the timer occurs, but the gateway behind it has no enabled flow: nothing is executed
    for (int attempt = 1; attempt <= ProcessEngine.DEFAULT_RETRIES; attempt++) {
      assertTrue(engine.executeDueDeadlines(later).isEmpty());
      assertEquals(ProcessEngine.DEFAULT_RETRIES - attempt, deadlines(engine).get(0).getRetries());
    }
    final BPMNDeadline failed = deadlines(engine).get(0);
    assertTrue(failed.getFailure().orElse("").contains("0xWFM9208"));
    assertEquals(List.of("Later"), engine.getEnabledSignals(instance.getInstanceId()));
    
    // the deadline is not tried again on its own, but the event can still be triggered
    assertTrue(engine.executeDueDeadlines(later).isEmpty());
    engine.setVariables(instance.getInstanceId(), Map.of("ready", true));
    engine.triggerEvent(instance.getInstanceId(), "Later");
    assertEquals(List.of("Go"), engine.getEnabledSignals(instance.getInstanceId()));
    assertTrue(deadlines(engine).isEmpty());
  }
  
  /**
   * The number of attempts, stated as a number: a deadline is tried three times, as the
   * description of the engine says. The other tests take the number from
   * {@link ProcessEngine#DEFAULT_RETRIES}, so they hold for every value of that constant.
   */
  @Test
  public void testADeadlineIsTriedThreeTimes() {
    final ProcessEngine engine = engineAt(START);
    engine.deploy(FRAGILE);
    final String id = engine.start("Fragile", Map.of("ready", false)).getInstanceId();
    final Instant later = START.plus(Duration.ofHours(1));
    assertEquals(3, deadlines(engine, id).get(0).getRetries());
    assertTrue(deadlines(engine, id).get(0).isExecutable());
    
    // a call tries the deadline as long as fewer than three attempts have failed; the calls after
    // that leave it alone: they take no retry and add no entry to the log
    final List<Integer> retries = new ArrayList<>();
    final List<Long> failedSteps = new ArrayList<>();
    for (int call = 1; call <= 5; call++) {
      assertTrue(engine.executeDueDeadlines(later).isEmpty());
      retries.add(deadlines(engine, id).get(0).getRetries());
      failedSteps.add(trail(engine, id).stream().filter("STEP_FAILED Later"::equals).count());
    }
    assertEquals(List.of(2, 1, 0, 0, 0), retries);
    assertEquals(List.of(1L, 2L, 3L, 3L, 3L), failedSteps);
    assertFalse(deadlines(engine, id).get(0).isExecutable());
    assertTrue(deadlines(engine, id).get(0).getFailure().orElse("").contains("0xWFM9208"));
    assertEquals(3, ProcessEngine.DEFAULT_RETRIES);
  }
  
  @Test
  public void testTimersWorkInEveryTimeZone() {
    for (ZoneId zone : List.of(ZoneOffset.UTC, ZoneOffset.ofHours(2), ZoneId.of("UTC"), ZoneId.of(
        "Europe/Berlin"))) {
      final ProcessEngine engine = new ProcessEngine(new ProcessModelLoader(), newStore(),
          new TimerCalculator(zone)).withClock(Clock.fixed(START, ZoneOffset.UTC));
      engine.deploy(REMINDER);
      final BPMNInstance instance = engine.start("Reminder");
      engine.completeTask(instance.getInstanceId(), "SendOffer");
      assertEquals(utc(START.plus(Duration.ofDays(1))), deadlines(engine).get(0).getDueAt());
    }
  }
  
  /**
   * Two events that wait for a timer and two boundary events with a timer, all due at the same
   * time. The events are armed in an order that is not the order of their names, and the boundary
   * events are declared in an order that is not the order of their names either.
   */
  protected static final String SAME_TIME = """
      package de.monticore.bpmn.workflow.engine;
      
      process SameTime {
        start event Start;
        split and Fork;
        task Work {
          boundary event Zeta catch noninterrupt timer [after PT1H];
          boundary event Eta catch noninterrupt timer [after PT1H];
        }
        event Bravo catch timer [after PT1H];
        event Alpha catch timer [after PT1H];
        task AfterZeta;
        task AfterEta;
        task AfterBravo;
        task AfterAlpha;
        end event Done;
      
        Start -> Fork;
        Fork -> Work -> Done;
        Fork -> Bravo -> AfterBravo -> Done;
        Fork -> Alpha -> AfterAlpha -> Done;
        Zeta -> AfterZeta -> Done;
        Eta -> AfterEta -> Done;
      }
      """;
  
  @Test
  public void testDeadlinesOfOneInstanceThatAreDueAtTheSameTimeAreExecutedInADefinedOrder() {
    for (BPMNStateStore store : newStores()) {
      final ProcessEngine engine = new ProcessEngine(store).withClock(Clock.fixed(START,
          ZoneOffset.UTC));
      engine.deploy(SAME_TIME);
      final String id = engine.start("SameTime").getInstanceId();
      
      // the events wait in the order in which they were armed, and all four timers end together
      assertEquals(List.of("Bravo", "Alpha"), tokens(engine.findInstance(id).orElseThrow(),
          BPMNTokenKind.EVENT), store.toString());
      assertEquals(List.of("Alpha", "Bravo", "Eta", "Zeta"), deadlines(engine, id).stream().map(
          BPMNDeadline::getEvent).sorted().collect(Collectors.toList()), store.toString());
      deadlines(engine, id).forEach(deadline -> assertEquals(utc(START.plus(Duration.ofHours(1))),
          deadline.getDueAt(), deadline.getEvent()));
      
      assertEquals(4, engine.executeDueDeadlines(START.plus(Duration.ofHours(1))).size(), store
          .toString());
      
      // first the events that wait, in the order in which they were armed; then the boundary
      // events, which no token waits for, in the order in which the model declares them, not in
      // the order of their names
      assertEquals(List.of("EVENT_OCCURRED Bravo", "EVENT_OCCURRED Alpha", "EVENT_OCCURRED Zeta",
          "EVENT_OCCURRED Eta"), trail(engine, id).stream().filter(entry -> entry.startsWith(
              "EVENT_OCCURRED") && !entry.endsWith(" Start")).collect(Collectors.toList()), store
                  .toString());
      assertEquals(List.of("Work", "AfterBravo", "AfterAlpha", "AfterZeta", "AfterEta"), engine
          .getOpenActivities(id), store.toString());
      assertTrue(deadlines(engine, id).isEmpty(), store.toString());
    }
  }
  
  /**
   * The order of deadlines that are due at the same time is looked up in the model. If the stored
   * model of an instance cannot be read anymore, its deadlines fail for that reason, one by one,
   * and the deadlines of other instances are executed nevertheless.
   */
  @Test
  public void testDeadlinesOfAnInstanceWhoseModelCannotBeReadDoNotStopTheOthers() {
    for (BPMNStateStore store : newStores()) {
      final Instant later = START.plus(Duration.ofHours(1));
      final ProcessEngine first = new ProcessEngine(store).withClock(Clock.fixed(START,
          ZoneOffset.UTC));
      first.deploy(SAME_TIME);
      first.deploy(REMINDING);
      final String unreadable = first.start("SameTime").getInstanceId();
      final String intact = first.start("Reminding").getInstanceId();
      assertEquals(1, deadlines(first, intact).size(), store.toString());
      
      // the stored model loses its end; an engine that is started now cannot build it
      final BPMNDefinition definition = store.findDefinition("SameTime", 1).orElseThrow();
      definition.setSource(definition.getSource().substring(0, definition.getSource().indexOf(
          "Start -> Fork")));
      store.saveDefinition(definition);
      final ProcessEngine second = new ProcessEngine(store).withClock(Clock.fixed(later,
          ZoneOffset.UTC));
      
      final List<BPMNInstance> executed = second.executeDueDeadlines();
      assertEquals(List.of(intact), executed.stream().map(BPMNInstance::getInstanceId).collect(
          Collectors.toList()), store.toString());
      final List<BPMNDeadline> kept = deadlines(second, unreadable);
      assertEquals(List.of("Alpha", "Bravo", "Eta", "Zeta"), kept.stream().map(
          BPMNDeadline::getEvent).sorted().collect(Collectors.toList()), store.toString());
      for (BPMNDeadline deadline : kept) {
        assertEquals(ProcessEngine.DEFAULT_RETRIES - 1, deadline.getRetries(), deadline.getEvent());
        assertTrue(deadline.getFailure().orElse("").contains("could not be parsed"), deadline
            .getFailure().toString());
      }
      assertFalse(Log.getFindings().stream().anyMatch(Finding::isError), Log.getFindings()
          .toString());
    }
  }
  
  @Test
  public void testDeadlinesOfSeveralInstancesThatAreDueAtTheSameTimeAreExecutedInADefinedOrder() {
    for (BPMNStateStore store : newStores()) {
      final MutableClock clock = new MutableClock(START);
      final ProcessEngine engine = new ProcessEngine(store).withClock(clock);
      engine.deploy(REMINDER);
      
      // one instance is started first, three more one hour later at the same time
      final String first = engine.start("Reminder").getInstanceId();
      clock.now = START.plus(Duration.ofHours(1));
      final List<String> together = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        together.add(engine.start("Reminder").getInstanceId());
      }
      // all of them begin to wait for their timer at the same time, the first one not first
      clock.now = START.plus(Duration.ofHours(2));
      engine.completeTask(together.get(2), "SendOffer");
      engine.completeTask(first, "SendOffer");
      engine.completeTask(together.get(0), "SendOffer");
      engine.completeTask(together.get(1), "SendOffer");
      
      final List<BPMNInstance> executed = engine.executeDueDeadlines(START.plus(Duration.ofHours(
          26)));
      
      // the instance that was started first comes first; those of the same time by their ids
      final List<String> expected = new ArrayList<>();
      expected.add(first);
      together.stream().sorted().forEach(expected::add);
      assertEquals(expected, executed.stream().map(BPMNInstance::getInstanceId).collect(Collectors
          .toList()), store.toString());
      executed.forEach(instance -> assertEquals(List.of("CloseOffer"), engine.getOpenActivities(
          instance.getInstanceId())));
    }
  }
  
  /** A clock that the test moves. */
  protected static class MutableClock extends Clock {
    
    protected Instant now;
    
    protected MutableClock(final Instant now) { this.now = now; }
    
    @Override
    public ZoneId getZone() { return ZoneOffset.UTC; }
    
    @Override
    public Clock withZone(final ZoneId zone) { return this; }
    
    @Override
    public Instant instant() { return now; }
    
  }
  
}
