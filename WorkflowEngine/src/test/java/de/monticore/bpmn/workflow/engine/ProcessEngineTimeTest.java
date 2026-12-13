/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.timerconditions._ast.ASTTimerCondition;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The points in time of the state: a date and a time of day in UTC, cut to microseconds. A
 * database behind a generated persistence keeps a point in time with that precision and rounds or
 * cuts what is finer, so the engine never lets a finer one enter the state: neither from its clock,
 * nor from the computation of a timer, nor from a caller.
 */
public class ProcessEngineTimeTest extends AbstractProcessEngineTest {
  
  /** One nanosecond before the next second: rounding to microseconds would reach it. */
  protected static final Instant FINE = Instant.parse("2026-01-01T08:00:00.999999999Z");
  
  protected static final LocalDateTime CUT = LocalDateTime.parse("2026-01-01T08:00:00.999999");
  
  protected static final String REPEATING = """
      package de.monticore.bpmn.workflow.engine;
      
      process Reminding {
        start event Requested;
        task Approve {
          boundary event Remind catch noninterrupt timer [3 times every PT1H];
        }
        task SendReminder;
        end event Granted;
        end event Reminded;
      
        Requested -> Approve -> Granted;
        Remind -> SendReminder -> Reminded;
      }
      """;
  
  /** A timer calculator whose due dates have nanoseconds. */
  protected static class FineTimerCalculator extends TimerCalculator {
    
    @Override
    public Optional<Instant> nextDueDate(final ASTTimerCondition condition,
        final Instant reference) {
      return Optional.of(Instant.parse("2026-01-02T08:00:00.123456789Z"));
    }
    
    @Override
    public Optional<Instant> nextOccurrence(final ASTTimerCondition condition,
        final Instant previous, final int occurrences) {
      return Optional.of(Instant.parse("2026-01-03T08:00:00.000000999Z"));
    }
    
  }
  
  @Test
  public void testAPointInTimeOfTheStateIsInUtcAndCutToMicroseconds() {
    assertEquals(CUT, StateTime.of(FINE));
    assertEquals(LocalDateTime.parse("2026-06-30T22:30:00"), StateTime.of(Instant.parse(
        "2026-07-01T00:30:00+02:00")));
    // what has been cut stays what it is, and the way back leads to the same point on the time line
    assertEquals(CUT, StateTime.of(StateTime.toInstant(CUT)));
    assertEquals(Instant.parse("2026-01-01T08:00:00.999999Z"), StateTime.toInstant(CUT));
  }
  
  @Test
  public void testWhatTheClockSaysEntersTheStateCut() {
    // the zone of the clock does not matter, the state is in UTC
    final ProcessEngine engine = new ProcessEngine().withClock(Clock.fixed(FINE, ZoneId.of(
        "Europe/Berlin")));
    
    final BPMNDefinition definition = engine.deploy(ORDER_V1);
    assertEquals(CUT, definition.getDeployedAt());
    assertEquals(CUT, engine.getDefinition("Order:1").getDeployedAt());
    
    final String id = engine.start("Order", Map.of("amount", 150)).getInstanceId();
    engine.completeTask(id, "Check");
    // a step that fails writes its entry with the same clock
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Reject"));
    final BPMNInstance instance = engine.findInstance(id).orElseThrow();
    assertEquals(CUT, instance.getCreatedAt());
    assertEquals(CUT, instance.getUpdatedAt());
    assertTrue(trail(instance).contains("STEP_FAILED Reject"), String.valueOf(trail(instance)));
    for (BPMNLogEntry entry : instance.getLog()) {
      assertEquals(CUT, entry.getOccurredAt(), String.valueOf(entry));
    }
  }
  
  @Test
  public void testTheDueDateOfATimerEntersTheStateCut() {
    final ProcessEngine engine = new ProcessEngine(new ProcessModelLoader(),
        new InMemoryBPMNStateStore(), new FineTimerCalculator()).withClock(Clock.fixed(FINE, ZoneId
            .of("UTC")));
    engine.deploy(REPEATING);
    final String id = engine.start("Reminding").getInstanceId();
    
    // the first occurrence
    final LocalDateTime first = LocalDateTime.parse("2026-01-02T08:00:00.123456");
    assertEquals(List.of(first), deadlines(engine, id).stream().map(deadline -> deadline.getDueAt())
        .toList());
    
    // the point in time of the caller: one microsecond before the due date nothing is due; at the
    // due date and anywhere in the microsecond that begins with it the timer has elapsed
    assertTrue(engine.executeDueDeadlines(Instant.parse("2026-01-02T08:00:00.123455999Z"))
        .isEmpty());
    assertEquals(1, engine.executeDueDeadlines(Instant.parse("2026-01-02T08:00:00.123456001Z"))
        .size());
    
    // the next occurrence is computed from the one before and is cut as well
    assertEquals(List.of(LocalDateTime.parse("2026-01-03T08:00:00")), deadlines(engine, id).stream()
        .map(deadline -> deadline.getDueAt()).toList());
    assertEquals(2, deadlines(engine, id).get(0).getOccurrence());
  }
  
  @Test
  public void testADeadlineIsDueFromItsDueDateOn() {
    final ProcessEngine engine = new ProcessEngine(new ProcessModelLoader(),
        new InMemoryBPMNStateStore(), new FineTimerCalculator()).withClock(Clock.fixed(FINE, ZoneId
            .of("UTC")));
    engine.deploy(REPEATING);
    final String id = engine.start("Reminding").getInstanceId();
    
    final LocalDateTime dueAt = deadlines(engine, id).get(0).getDueAt();
    assertFalse(deadlines(engine, id).get(0).isDue(dueAt.minusNanos(1000)));
    assertTrue(deadlines(engine, id).get(0).isDue(dueAt));
    assertTrue(deadlines(engine, id).get(0).isDue(dueAt.plusNanos(1000)));
    // executed at exactly its due date
    assertEquals(1, engine.executeDueDeadlines(Instant.parse("2026-01-02T08:00:00.123456Z"))
        .size());
  }
  
  /**
   * A point in time before 1970 is cut the same way as one after it: towards the past, to the
   * microsecond below.
   */
  @Test
  public void testAPointInTimeBefore1970IsCutTowardsThePastAsWell() {
    assertEquals(LocalDateTime.parse("1969-12-31T23:59:59.999999"), StateTime.of(Instant.parse(
        "1969-12-31T23:59:59.999999999Z")));
    assertEquals(Instant.parse("1969-12-31T23:59:59.999999Z"), StateTime.toInstant(StateTime.of(
        Instant.parse("1969-12-31T23:59:59.999999999Z"))));
    assertEquals(LocalDateTime.parse("1969-12-31T23:59:59.000001"), StateTime.of(Instant.parse(
        "1969-12-31T23:59:59.000001999Z")));
  }
  
}
