/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.engine.WorkflowEngine;
import de.monticore.bpmn.engine.history.HistoryEvent;
import de.monticore.bpmn.engine.job.Job;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Records what the Workflow engine, the reference of {@link EngineParity}, does in the cases in
 * which the process engine differs from it on purpose or refuses what it accepts. The tests about
 * the process engine in these cases are {@link ProcessEngineStaleDeadlineTest},
 * {@link ProcessEngineValueRangeTest} and {@link ProcessEngineElementNameTest}.
 *
 * <p>If one of these tests fails, the Workflow engine has been changed in that point, and the way
 * the comparison handles the case can be looked at again.
 */
public class ReferenceEngineBehaviourTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-12-05T08:00:00Z");
  
  protected static String model(final String name) {
    return ProcessEngineParityTest.modelsIn(ProcessEngineParityTest.OWN_MODELS).get(name);
  }
  
  /** @return the events that occurred and the steps that failed, with the time of each */
  protected static List<String> trail(final WorkflowEngine engine, final String instanceId) {
    return engine.getHistory().findByInstanceId(instanceId).stream().filter(entry -> entry.getType()
        == HistoryEvent.Type.EVENT_THROWN || entry.getType() == HistoryEvent.Type.STEP_FAILED).map(
            entry -> entry.getType() + " " + entry.getElementName() + " at " + entry
                .getOccurredAt()).collect(Collectors.toList());
  }
  
  /** @return the jobs of an instance by their events, with due time and retries */
  protected static List<String> jobs(final WorkflowEngine engine, final String instanceId) {
    return engine.getJobs().findByInstanceId(instanceId).stream().map(job -> job.getEventName()
        + " due " + job.getDueAt() + " retries " + job.getRetries() + (job.getFailure().isPresent()
            ? " failed" : "")).sorted().collect(Collectors.toList());
  }
  
  /**
   * Two timers behind an event based gateway are due at 10:00. The first one occurs and leads back
   * to the gateway, which arms both again for 12:00. The Workflow engine goes on with the job of
   * the second timer that it read at the beginning of the call: the event, which is armed again,
   * occurs at 10:00 as well.
   */
  @Test
  public void testATimerThatAnEarlierOneOfTheCallArmedAgainOccursAtOnce() {
    final MovableClock clock = new MovableClock(START);
    final WorkflowEngine engine = new WorkflowEngine().withClock(clock);
    engine.deploy(model("TimerLoopBehindGateway"));
    final String id = engine.start("TimerLoopBehindGateway").getId();
    assertEquals(List.of("Delta due 2026-12-05T10:00:00Z retries 3",
        "Whiskey due 2026-12-05T10:00:00Z retries 3"), jobs(engine, id));
    
    clock.now = START.plus(Duration.ofHours(2));
    final List<Job> executed = engine.executeDueJobs();
    
    assertEquals(List.of("Whiskey", "Delta"), executed.stream().map(Job::getEventName).collect(
        Collectors.toList()));
    assertEquals(List.of("EVENT_THROWN Start at 2026-12-05T08:00:00Z",
        "EVENT_THROWN Whiskey at 2026-12-05T10:00:00Z",
        "EVENT_THROWN Delta at 2026-12-05T10:00:00Z"), trail(engine, id));
    assertEquals(List.of("Delta due 2026-12-05T12:00:00Z retries 3",
        "Whiskey due 2026-12-05T12:00:00Z retries 3"), jobs(engine, id));
  }
  
  /**
   * The time-out of a task and its reminder are due at 09:00. The time-out occurs, cancels the
   * task and starts it again, which arms both timers for 10:00. The Workflow engine goes on with
   * the job of the reminder that it read at the beginning of the call: the task that has just been
   * started is reminded at once.
   */
  @Test
  public void testAReminderOfATaskThatItsTimeOutStartedAgainOccursAtOnce() {
    final MovableClock clock = new MovableClock(START);
    final WorkflowEngine engine = new WorkflowEngine().withClock(clock);
    engine.deploy(model("TimerRestartsItsTask"));
    final String id = engine.start("TimerRestartsItsTask").getId();
    
    clock.now = START.plus(Duration.ofHours(1));
    final List<Job> executed = engine.executeDueJobs();
    
    assertEquals(List.of("TimeOut", "Reminder"), executed.stream().map(Job::getEventName).collect(
        Collectors.toList()));
    assertEquals(List.of("EVENT_THROWN Start at 2026-12-05T08:00:00Z",
        "EVENT_THROWN TimeOut at 2026-12-05T09:00:00Z",
        "EVENT_THROWN Reminder at 2026-12-05T09:00:00Z"), trail(engine, id));
    // the job of the reminder that the task got when it was started again went with the old one,
    // because both have the same id; the task that runs now has no reminder left
    assertEquals(List.of("TimeOut due 2026-12-05T10:00:00Z retries 3"), jobs(engine, id));
  }
  
  /**
   * Three boundary timers of a task are due at 09:00. The second one interrupts the task, so the
   * third one is not armed anymore. The Workflow engine goes on with its job: a failed step in the
   * history and the job again, with one retry less and the reason, for an event that is not armed.
   */
  @Test
  public void testATimerThatAnEarlierOneOfTheCallDisarmedIsAFailedStep() {
    final MovableClock clock = new MovableClock(START);
    final WorkflowEngine engine = new WorkflowEngine().withClock(clock);
    engine.deploy(model("TimerRace"));
    final String id = engine.start("TimerRace").getId();
    
    clock.now = START.plus(Duration.ofHours(1));
    final List<Job> executed = engine.executeDueJobs();
    
    assertEquals(List.of("Yankee", "Zulu"), executed.stream().map(Job::getEventName).collect(
        Collectors.toList()));
    assertEquals(List.of("EVENT_THROWN Start at 2026-12-05T08:00:00Z",
        "EVENT_THROWN Yankee at 2026-12-05T09:00:00Z", "EVENT_THROWN Zulu at 2026-12-05T09:00:00Z",
        "STEP_FAILED Echo at 2026-12-05T09:00:00Z"), trail(engine, id));
    assertEquals(List.of("Echo due 2026-12-05T09:00:00Z retries 2 failed"), jobs(engine, id));
    assertEquals(List.of(), engine.getOpenEvents(id));
    assertEquals(List.of("AfterYankee", "AfterZulu"), engine.getOpenActivities(id));
  }
  
  /** A whole number beyond the range of {@code int} is accepted and stored as another number. */
  @Test
  public void testANumberBeyondIntIsStoredAsAnotherNumber() {
    final WorkflowEngine engine = new WorkflowEngine();
    engine.deploy(ORDER_V1);
    final String id = engine.start("Order", Map.of("amount", 150)).getId();
    
    engine.setVariables(id, Map.of("amount", 5_000_000_000L));
    
    assertEquals(705032704, engine.getVariables(id).get("amount"));
  }
  
  /**
   * A number that a {@code double} does not hold exactly is accepted for a data object of the type
   * {@code double} and stored as the {@code double} next to it, and a number of any class is
   * converted for a data object that holds a number.
   */
  @Test
  public void testANumberThatADoubleDoesNotHoldIsStoredAsAnotherNumber() {
    final WorkflowEngine engine = new WorkflowEngine();
    engine.deploy(ProcessEngineValueRangeTest.KINDS);
    final String id = engine.start("Kinds").getId();
    
    // 2^53 + 1 becomes 2^53
    engine.setVariables(id, Map.of("ratio", ProcessEngineValueRangeTest.BEYOND_DOUBLE));
    assertEquals(9_007_199_254_740_992.0, engine.getVariables(id).get("ratio"));
    
    // the decimal number 0.1 becomes the double next to it
    engine.setVariables(id, Map.of("ratio", new BigDecimal("0.1")));
    assertEquals(0.1, engine.getVariables(id).get("ratio"));
    
    engine.setVariables(id, Map.of("count", new AtomicInteger(7), "ratio", new AtomicInteger(7)));
    assertEquals(7, engine.getVariables(id).get("count"));
    assertEquals(7.0, engine.getVariables(id).get("ratio"));
  }
  
  /**
   * Boundary timers of the same name at two tasks: the Workflow engine deploys the model and keeps
   * one job for both, because a job is found by the instance and the name of the event.
   */
  @Test
  public void testBoundaryTimersOfOneNameAtTwoTasksShareOneJob() {
    final MovableClock clock = new MovableClock(START);
    final WorkflowEngine engine = new WorkflowEngine().withClock(clock);
    engine.deploy(ProcessEngineElementNameTest.TWO_LATE);
    final String id = engine.start("TwoLate").getId();
    
    // the timer of 'Alpha' is due at 09:00, the one of 'Beta' at 11:00; the job of the second one
    // took the place of the job of the first one
    assertEquals(List.of("Late due 2026-12-05T11:00:00Z retries 3"), jobs(engine, id));
    assertEquals(List.of("Alpha", "Beta", "Late", "Late"), engine.getEnabledSignals(id));
    clock.now = START.plus(Duration.ofHours(2));
    assertTrue(engine.executeDueJobs().isEmpty());
  }
  
}
