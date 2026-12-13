/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * A call of {@link ProcessEngine#executeDueDeadlines(Instant)} considers the deadlines that are due
 * when it begins. Executing one of them can disarm the event of another one or arm it again; such
 * a deadline is stale when its turn comes and must not be executed.
 */
public class ProcessEngineStaleDeadlineTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-12-05T08:00:00Z");
  
  protected static final Path MODELS = Path.of(
      "src/test/resources/de/monticore/bpmn/workflow/engine/parity");
  
  /** @return the source of a model of this package */
  protected static String model(final String name) {
    try {
      return Files.readString(MODELS.resolve(name + ".wfm"));
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
  
  protected static long occurrences(final BPMNInstance instance, final String event) {
    return instance.getLog().stream().filter(entry -> entry.getKind() == BPMNLogKind.EVENT_OCCURRED
        && entry.getElement().equals(event)).count();
  }
  
  protected static long failedSteps(final BPMNInstance instance) {
    return instance.getLog().stream().filter(entry -> entry.getKind() == BPMNLogKind.STEP_FAILED)
        .count();
  }
  
  protected static List<String> events(final List<BPMNDeadline> deadlines) {
    return deadlines.stream().map(BPMNDeadline::getEvent).sorted().collect(Collectors.toList());
  }
  
  /** An engine that notes the deadlines it skips. */
  protected static class ObservedEngine extends ProcessEngine {
    
    protected final List<String> skipped = new ArrayList<>();
    
    protected ObservedEngine(final BPMNStateStore store) {
      super(store);
    }
    
    @Override
    protected void skipped(final BPMNInstance instance, final BPMNDeadline deadline) {
      skipped.add(deadline.getEvent() + " due " + deadline.getDueAt() + ", the instance has "
          + instance.getDeadlines().stream().filter(current -> current.getEvent().equals(deadline
              .getEvent())).map(current -> "it due " + current.getDueAt()).findFirst().orElse(
                  "no deadline for it"));
    }
    
  }
  
  /**
   * Two timers behind an event based gateway in a loop, both due after two hours. After two hours
   * one of them wins. The loop arms both again, for two hours later; the one that lost must not
   * occur with the deadline it had before.
   */
  @Test
  public void testATimerThatHasBeenArmedAgainWaitsForItsNewDeadline() {
    final MovableClock clock = new MovableClock(START);
    final ObservedEngine engine = new ObservedEngine(newStore());
    engine.withClock(clock).deploy(model("TimerLoopBehindGateway"));
    final String id = engine.start("TimerLoopBehindGateway").getInstanceId();
    assertEquals(List.of("Delta", "Whiskey"), events(deadlines(engine, id)));
    
    clock.now = START.plus(Duration.ofHours(2));
    final List<BPMNInstance> executed = engine.executeDueDeadlines();
    
    final BPMNInstance instance = engine.findInstance(id).orElseThrow();
    assertEquals(1, executed.size(), trail(instance).toString());
    assertEquals(1, occurrences(instance, "Whiskey"), trail(instance).toString());
    assertEquals(0, occurrences(instance, "Delta"), trail(instance).toString());
    assertEquals(0, failedSteps(instance), trail(instance).toString());
    // both timers have been armed at 10:00 and are due at 12:00, with all their retries
    assertEquals(List.of("Delta", "Whiskey"), events(instance.getDeadlines()));
    for (BPMNDeadline deadline : instance.getDeadlines()) {
      assertEquals(utc(START.plus(Duration.ofHours(4))), deadline.getDueAt(), deadline.toString());
      assertEquals(ProcessEngine.DEFAULT_RETRIES, deadline.getRetries(), deadline.toString());
      assertTrue(deadline.getFailure().isEmpty(), deadline.toString());
    }
    assertEquals(List.of("Delta due " + utc(START.plus(Duration.ofHours(2)))
        + ", the instance has it due " + utc(START.plus(Duration.ofHours(4)))), engine.skipped);
    
    // nothing is due before 12:00, and at 12:00 the same happens again
    clock.now = START.plus(Duration.ofHours(3));
    assertTrue(engine.executeDueDeadlines().isEmpty());
    clock.now = START.plus(Duration.ofHours(4));
    assertEquals(1, engine.executeDueDeadlines().size());
    assertEquals(2, occurrences(engine.findInstance(id).orElseThrow(), "Whiskey"));
    assertEquals(0, occurrences(engine.findInstance(id).orElseThrow(), "Delta"));
  }
  
  /**
   * A task with a time-out that starts it again and a reminder, both after one hour. The time-out
   * cancels the task and starts it again; the reminder of the new run is due one hour after the
   * new start and must not occur at once with the deadline of the run that was cancelled.
   */
  @Test
  public void testATimerOfARestartedTaskWaitsForItsNewDeadline() {
    final MovableClock clock = new MovableClock(START);
    final ObservedEngine engine = new ObservedEngine(newStore());
    engine.withClock(clock).deploy(model("TimerRestartsItsTask"));
    final String id = engine.start("TimerRestartsItsTask").getInstanceId();
    
    clock.now = START.plus(Duration.ofHours(1));
    final List<BPMNInstance> executed = engine.executeDueDeadlines();
    
    final BPMNInstance instance = engine.findInstance(id).orElseThrow();
    assertEquals(1, executed.size(), trail(instance).toString());
    assertEquals(1, occurrences(instance, "TimeOut"), trail(instance).toString());
    assertEquals(0, occurrences(instance, "Reminder"), trail(instance).toString());
    assertEquals(0, failedSteps(instance), trail(instance).toString());
    assertEquals(List.of("Work"), engine.getOpenActivities(id));
    // the reminder of the run that began at 09:00 is due at 10:00
    assertEquals(List.of("Reminder", "TimeOut"), events(instance.getDeadlines()));
    for (BPMNDeadline deadline : instance.getDeadlines()) {
      assertEquals(utc(START.plus(Duration.ofHours(2))), deadline.getDueAt(), deadline.toString());
    }
    assertEquals(1, engine.skipped.size(), engine.skipped.toString());
    assertTrue(engine.skipped.get(0).startsWith("Reminder due " + utc(START.plus(Duration.ofHours(
        1)))), engine.skipped.toString());
  }
  
  /**
   * Three boundary timers of one task that are due at the same time. The interrupting one cancels
   * the task; the timer that is declared after it is disarmed by that. That it does not occur is
   * no failed step: nothing is written to the log, no retry is taken and no deadline is left.
   */
  @Test
  public void testATimerThatAnotherOneDisarmedIsNoFailedStep() {
    final MovableClock clock = new MovableClock(START);
    final CountingStore store = new CountingStore();
    final ObservedEngine engine = new ObservedEngine(store);
    engine.withClock(clock).deploy(model("TimerRace"));
    final String id = engine.start("TimerRace").getInstanceId();
    assertEquals(List.of("Echo", "Yankee", "Zulu"), events(deadlines(engine, id)));
    
    clock.now = START.plus(Duration.ofHours(1));
    final int saves = store.saves;
    final List<BPMNInstance> executed = engine.executeDueDeadlines();
    
    // Yankee and Zulu occurred, each stored once; for Echo nothing was stored
    assertEquals(2, executed.size());
    assertEquals(2, store.saves - saves);
    BPMNInstance instance = engine.findInstance(id).orElseThrow();
    assertEquals(List.of("INSTANCE_STARTED ", "EVENT_OCCURRED Start", "ACTIVITY_STARTED Work",
        "EVENT_OCCURRED Yankee", "ACTIVITY_STARTED AfterYankee", "ACTIVITY_CANCELLED Work",
        "EVENT_OCCURRED Zulu", "ACTIVITY_STARTED AfterZulu"), trail(instance));
    assertTrue(instance.getDeadlines().isEmpty(), instance.getDeadlines().toString());
    assertEquals(List.of("Echo due " + utc(START.plus(Duration.ofHours(1)))
        + ", the instance has no deadline for it"), engine.skipped);
    
    // and nothing is left to try again
    for (int call = 0; call < 4; call++) {
      assertTrue(engine.executeDueDeadlines().isEmpty());
    }
    assertEquals(2, store.saves - saves);
    instance = engine.findInstance(id).orElseThrow();
    assertEquals(0, failedSteps(instance), trail(instance).toString());
    assertEquals(1, engine.skipped.size(), engine.skipped.toString());
  }
  
  /**
   * A deadline that a call arms is not executed by that call, even if it is due at the point in
   * time the call executes for; it is executed by the next call.
   */
  @Test
  public void testADeadlineThatIsArmedDuringACallWaitsForTheNextCall() {
    final MovableClock clock = new MovableClock(START);
    final ObservedEngine engine = new ObservedEngine(newStore());
    engine.withClock(clock).deploy(model("TimerLoopBehindGateway"));
    final String id = engine.start("TimerLoopBehindGateway").getInstanceId();
    
    // the clock says 10:00, the call executes for 18:00: the timers armed at 10:00 are due then
    clock.now = START.plus(Duration.ofHours(2));
    final Instant evening = START.plus(Duration.ofHours(10));
    assertEquals(1, engine.executeDueDeadlines(evening).size());
    
    assertEquals(1, occurrences(engine.findInstance(id).orElseThrow(), "Whiskey"));
    assertEquals(0, occurrences(engine.findInstance(id).orElseThrow(), "Delta"));
    for (BPMNDeadline deadline : deadlines(engine, id)) {
      assertEquals(utc(START.plus(Duration.ofHours(4))), deadline.getDueAt(), deadline.toString());
    }
    assertEquals(1, engine.skipped.size(), engine.skipped.toString());
    
    // the next call executes what the first one armed
    clock.now = START.plus(Duration.ofHours(3));
    assertEquals(1, engine.executeDueDeadlines(evening).size());
    assertEquals(2, occurrences(engine.findInstance(id).orElseThrow(), "Whiskey"));
    assertEquals(0, occurrences(engine.findInstance(id).orElseThrow(), "Delta"));
    assertEquals(2, engine.skipped.size(), engine.skipped.toString());
  }
  
  /**
   * The limit of how a deadline is recognised: by its event, its due time and its occurrence. A
   * timer that is armed again with the due time it had, here because the clock did not move while
   * the call executes for a later point in time, has the deadline that was due when the call
   * began, and that deadline is executed.
   */
  @Test
  public void testATimerThatIsArmedAgainWithTheDueTimeItHadIsExecuted() {
    final MovableClock clock = new MovableClock(START);
    final ObservedEngine engine = new ObservedEngine(newStore());
    engine.withClock(clock).deploy(model("TimerLoopBehindGateway"));
    final String id = engine.start("TimerLoopBehindGateway").getInstanceId();
    final Instant evening = START.plus(Duration.ofHours(10));
    
    // armed at 08:00 for 10:00; Whiskey occurs and arms both again at 08:00, for 10:00
    final List<BPMNInstance> executed = engine.executeDueDeadlines(evening);
    
    assertEquals(2, executed.size());
    final BPMNInstance instance = engine.findInstance(id).orElseThrow();
    assertEquals(1, occurrences(instance, "Whiskey"), trail(instance).toString());
    assertEquals(1, occurrences(instance, "Delta"), trail(instance).toString());
    assertTrue(engine.skipped.isEmpty(), engine.skipped.toString());
    assertEquals(0, failedSteps(instance));
  }
  
  /**
   * @param reminder the timer condition of the reminder
   * @return the model 'TimerRestartsItsTask' with a time-out on a date that has passed when the
   * tests run and with that reminder
   */
  protected static String restartOnADate(final String reminder) {
    return """
        process RestartOnADate {
          start event Start;
          merge xor Again;
          task Work {
            boundary event TimeOut catch timer [on 2026-12-01 at 12:00];
            boundary event Reminder catch noninterrupt timer [%s];
          }
          task Remind;
          end event Done;
          end event Reminded;
        
          Start -> Again -> Work -> Done;
          TimeOut -> Again;
          Reminder -> Remind -> Reminded;
        }
        """.formatted(reminder);
  }
  
  /**
   * The same limit for the two kinds of timer whose due time does not depend on when the timer is
   * armed: a timer for a fixed date that has passed, and the first occurrence of a repeating timer
   * with a start date. The time-out starts the task again and arms the reminder again, with the
   * due time and the occurrence it had, so the reminder occurs in the same call.
   */
  @Test
  public void testATimerOnADateThatIsArmedAgainIsExecutedInTheSameCall() {
    for (String reminder : List.of("on 2026-12-01 at 12:00",
        "start on 2026-12-01 at 09:00, 2 times every PT6H")) {
      final MovableClock clock = new MovableClock(START);
      final ObservedEngine engine = new ObservedEngine(newStore());
      engine.withClock(clock).deploy(restartOnADate(reminder));
      final String id = engine.start("RestartOnADate").getInstanceId();
      final List<BPMNDeadline> before = deadlines(engine, id).stream().filter(deadline -> deadline
          .getEvent().equals("Reminder")).collect(Collectors.toList());
      assertEquals(1, before.size(), reminder);
      
      final List<BPMNInstance> executed = engine.executeDueDeadlines();
      
      // first the time-out: the task runs anew, and the reminder has the deadline it had
      assertEquals(2, executed.size(), reminder + ": " + trail(engine, id));
      assertEquals(1, occurrences(executed.get(0), "TimeOut"), reminder);
      assertEquals(0, occurrences(executed.get(0), "Reminder"), reminder);
      final List<BPMNDeadline> armedAgain = executed.get(0).getDeadlines().stream().filter(
          deadline -> deadline.getEvent().equals("Reminder")).collect(Collectors.toList());
      assertEquals(1, armedAgain.size(), reminder);
      assertEquals(before.get(0).getDueAt(), armedAgain.get(0).getDueAt(), reminder);
      assertEquals(before.get(0).getOccurrence(), armedAgain.get(0).getOccurrence(), reminder);
      // then the reminder, in the same call
      final BPMNInstance instance = engine.findInstance(id).orElseThrow();
      assertEquals(1, occurrences(instance, "TimeOut"), reminder + ": " + trail(instance));
      assertEquals(1, occurrences(instance, "Reminder"), reminder + ": " + trail(instance));
      assertTrue(engine.skipped.isEmpty(), reminder + ": " + engine.skipped);
      assertEquals(0, failedSteps(instance), reminder + ": " + trail(instance));
    }
  }
  
}
