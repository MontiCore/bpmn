/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.timerconditions._ast.ASTTimerCondition;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._parser.WorkflowParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * When a timer is due. Every expectation is a point in time that is written down here: for a timer
 * after a period, on a date, at a time of day, for a repeating timer and for a cron expression,
 * in UTC and in a time zone with daylight saving time.
 */
public class TimerCalculatorTest extends AbstractProcessEngineTest {
  
  /** A Tuesday in winter. It is 09:30 in Berlin, which is one hour ahead of UTC then. */
  protected static final Instant ARMED = Instant.parse("2026-03-10T08:30:00Z");
  
  /** Every day at half past two at night. */
  protected static final String NIGHTLY = """
      cron "0 30 2 * * ?"
      """.strip();
  
  protected final TimerCalculator utc = new TimerCalculator(ZoneOffset.UTC);
  
  protected final TimerCalculator berlin = new TimerCalculator(ZoneId.of("Europe/Berlin"));
  
  @Test
  public void testAfterAPeriod() {
    assertDue("2026-03-10T10:00:00Z", utc, "after PT90M", ARMED);
    assertDue("2026-03-11T08:30:00Z", utc, "after P1D", ARMED);
    assertDue("2026-03-24T08:30:00Z", utc, "after P2W", ARMED);
    // a month is a month of the calendar: one month after the 31st of January is the last day
    // of February
    assertDue("2026-02-28T08:30:00Z", utc, "after P1M", Instant.parse("2026-01-31T08:30:00Z"));
    // a period that does not depend on the calendar is the same in every time zone
    assertDue("2026-03-10T10:00:00Z", berlin, "after PT90M", ARMED);
  }
  
  @Test
  public void testADayIsADayOfTheCalendarInTheTimeZoneOfTheEngine() {
    // the clocks in Berlin go forward by one hour in the night that follows, so the same time of
    // day on the next day is reached after 23 hours
    final Instant saturdayNoon = Instant.parse("2026-03-28T12:00:00Z");
    assertDue("2026-03-29T11:00:00Z", berlin, "after P1D", saturdayNoon);
    assertDue("2026-03-29T12:00:00Z", utc, "after P1D", saturdayNoon);
  }
  
  @Test
  public void testOnADate() {
    assertDue("2026-03-15T12:00:00Z", utc, "on 2026-03-15 at 12:00", ARMED);
    // without a time of day the timer is due when the day begins
    assertDue("2026-03-15T00:00:00Z", utc, "on 2026-03-15", ARMED);
    // a date that has passed stays the due date
    assertDue("2026-03-01T12:00:00Z", utc, "on 2026-03-01 at 12:00", ARMED);
    // the date is a date in the time zone of the engine: Berlin is one hour ahead of UTC in winter
    // and two hours in summer
    assertDue("2026-03-15T11:00:00Z", berlin, "on 2026-03-15 at 12:00", ARMED);
    assertDue("2026-03-14T23:00:00Z", berlin, "on 2026-03-15", ARMED);
    assertDue("2026-07-01T10:00:00Z", berlin, "on 2026-07-01 at 12:00", ARMED);
  }
  
  @Test
  public void testAtATimeOfDay() {
    // a time of day that is still ahead is due today, one that has passed is due tomorrow
    assertDue("2026-03-10T09:00:00Z", utc, "at 09:00", ARMED);
    assertDue("2026-03-11T07:30:00Z", utc, "at 07:30", ARMED);
    assertDue("2026-03-11T07:30:15Z", utc, "at 07:30:15", ARMED);
    // the time of day is a time in the time zone of the engine
    assertDue("2026-03-10T09:00:00Z", berlin, "at 10:00", ARMED);
    assertDue("2026-03-11T08:00:00Z", berlin, "at 09:00", ARMED);
  }
  
  @Test
  public void testATimeThatTheClocksSkipOrShowTwice() {
    // in the night to the 29th of March the clocks in Berlin go from 02:00 to 03:00, so half past
    // two is half past three
    assertDue("2026-03-29T01:30:00Z", berlin, "on 2026-03-29 at 02:30", ARMED);
    assertDue("2026-03-29T03:30:00Z", berlin, "start on 2026-03-29 at 02:30, every PT2H", ARMED);
    assertDue("2026-03-29T01:30:00Z", berlin, "at 02:30", Instant.parse("2026-03-28T12:00:00Z"));
    // in Beirut they skip the hour with which the day begins
    assertDue("2026-03-28T22:00:00Z", new TimerCalculator(ZoneId.of("Asia/Beirut")),
        "on 2026-03-29", ARMED);
    // in the night to the 25th of October they go back from 03:00 to 02:00 in Berlin; the first
    // half past two counts
    assertDue("2026-10-25T00:30:00Z", berlin, "on 2026-10-25 at 02:30", ARMED);
    assertDue("2026-10-25T00:30:00Z", berlin, "at 02:30", Instant.parse("2026-10-24T12:00:00Z"));
  }
  
  @Test
  public void testRepeatedly() {
    // the first occurrence is one period after the timer was armed, every further one is one
    // period after the occurrence before it
    assertDue("2026-03-10T14:30:00Z", utc, "every PT6H", ARMED);
    assertNext("2026-03-10T20:30:00Z", utc, "every PT6H", "2026-03-10T14:30:00Z", 1);
    assertNext("2026-03-11T02:30:00Z", utc, "every PT6H", "2026-03-10T20:30:00Z", 2);
    
    assertTrue(utc.isRepeating(condition("every PT6H")));
    assertTrue(utc.isRepeating(condition("3 times every PT6H")));
    assertFalse(utc.isRepeating(condition("after PT6H")));
    assertFalse(utc.isRepeating(condition("on 2026-03-15 at 12:00")));
  }
  
  @Test
  public void testRepeatedlyFromAStart() {
    // the periods are counted from the start, whenever the timer was armed
    final String fromThursday = "start on 2026-03-12 at 09:00, every PT6H";
    assertDue("2026-03-12T15:00:00Z", utc, fromThursday, ARMED);
    assertDue("2026-03-12T15:00:00Z", utc, fromThursday, Instant.parse("2026-03-20T00:00:00Z"));
    assertNext("2026-03-12T21:00:00Z", utc, fromThursday, "2026-03-12T15:00:00Z", 1);
    // the start is a point in time in the time zone of the engine
    assertDue("2026-03-12T14:00:00Z", berlin, fromThursday, ARMED);
  }
  
  @Test
  public void testALimitedNumberOfTimes() {
    assertDue("2026-03-10T09:30:00Z", utc, "2 times every PT1H", ARMED);
    assertNext("2026-03-10T10:30:00Z", utc, "2 times every PT1H", "2026-03-10T09:30:00Z", 1);
    // the second occurrence was the last one
    assertEquals(Optional.empty(), utc.nextOccurrence(condition("2 times every PT1H"), Instant
        .parse("2026-03-10T10:30:00Z"), 2));
    // a timer with a higher limit and a timer without a limit go on
    assertNext("2026-03-10T11:30:00Z", utc, "3 times every PT1H", "2026-03-10T10:30:00Z", 2);
    assertNext("2026-03-10T11:30:00Z", utc, "every PT1H", "2026-03-10T10:30:00Z", 2);
  }
  
  @Test
  public void testByACronExpression() {
    assertDue("2026-03-11T02:30:00Z", utc, NIGHTLY, ARMED);
    assertNext("2026-03-12T02:30:00Z", utc, NIGHTLY, "2026-03-11T02:30:00Z", 1);
    // half past two is a time of day in the time zone of the engine
    assertDue("2026-03-11T01:30:00Z", berlin, NIGHTLY, ARMED);
    assertNext("2026-03-12T01:30:00Z", berlin, NIGHTLY, "2026-03-11T01:30:00Z", 1);
    
    assertTrue(utc.isRepeating(condition(NIGHTLY)));
  }
  
  /** Expects the point in time at which a timer is due that was armed at a given moment. */
  protected void assertDue(final String expected, final TimerCalculator calculator,
      final String condition, final Instant armed) {
    assertEquals(Optional.of(Instant.parse(expected)), calculator.nextDueDate(condition(condition),
        armed), condition);
  }
  
  /** Expects the occurrence of a repeating timer that follows a given one. */
  protected void assertNext(final String expected, final TimerCalculator calculator,
      final String condition, final String previous, final int occurrences) {
    assertEquals(Optional.of(Instant.parse(expected)), calculator.nextOccurrence(condition(
        condition), Instant.parse(previous), occurrences), condition);
  }
  
  /** @return the timer condition that a text of the Workflow language stands for */
  protected ASTTimerCondition condition(final String text) {
    final WorkflowParser parser = WorkflowMill.parser();
    final Optional<ASTTimerCondition> condition;
    try {
      condition = parser.parse_StringTimerCondition(text);
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    assertTrue(condition.isPresent() && !parser.hasErrors(), "'" + text + "' is a timer condition");
    return condition.get();
  }
  
}
