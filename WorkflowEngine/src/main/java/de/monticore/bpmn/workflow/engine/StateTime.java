/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * The points in time of the stored state, cf. the attributes of the type {@code LocalDateTime} of
 * the class diagram {@code BPMNState}.
 *
 * <p>A point in time of the state is a date and a time of day in UTC with a precision of
 * microseconds. It has no time zone of its own, because the type that a generator for a relational
 * database maps to a column has none; the engine therefore fixes the zone. The precision is the one
 * of the column: a database stores a {@code TIMESTAMP} with microseconds and rounds or cuts what is
 * finer. A point in time that was finer would come back from the database as another one than the
 * engine wrote, and a deadline could be due before or after the moment it was computed for.
 *
 * <p>This class is the one place where a point in time enters the state: what the clock says, the
 * due dates of the timers and every point in time that a caller hands in go through
 * {@link #of(Instant)}.
 */
public final class StateTime {
  
  protected StateTime() {
    // only static methods
  }
  
  /**
   * @param instant a point in time
   * @return that point in time as the state holds it: in UTC, cut to microseconds
   */
  public static LocalDateTime of(final Instant instant) {
    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }
  
  /**
   * @param pointInTime a point in time of the state, i.e., in UTC
   * @return that point in time on the time line
   */
  public static Instant toInstant(final LocalDateTime pointInTime) {
    return pointInTime.toInstant(ZoneOffset.UTC);
  }
  
}
