/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * A timer a process instance waits for, cf. the class {@code BPMNDeadline} of the class diagram
 * {@code BPMNState}.
 *
 * <p>Deadlines are what lets an engine schedule: an instance that waits for a timer event does not
 * occupy a thread, it only has a deadline. Something outside the engine, e.g., a timer thread or a
 * cron job, asks the engine to execute the deadlines that are due, and the instance continues.
 *
 * <p>A deadline is executed once. A timer that occurs repeatedly gets a new deadline for every
 * occurrence. A deadline whose execution fails is kept and tried again until its retries are used
 * up; after that it stays with the instance together with the reason, so that the failure can be
 * inspected.
 *
 * <p>The due date is a point in time in UTC with a precision of microseconds, cf. the comment of
 * {@link BPMNInstance}.
 */
public class BPMNDeadline {
  
  /** The name of the timer event in the model. */
  protected String event;
  
  /** When the timer elapses, in UTC. */
  protected LocalDateTime dueAt;
  
  /** The how manyeth occurrence of a repeating timer this deadline stands for, starting with 1. */
  protected int occurrence;
  
  /** How often the engine still tries to execute the deadline. */
  protected int retries;
  
  /** Why the last execution failed; empty if it did not. */
  protected Optional<String> failure = Optional.empty();
  
  public BPMNDeadline() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNDeadline(final String event, final LocalDateTime dueAt, final int occurrence,
      final int retries, final Optional<String> failure) {
    this.event = event;
    this.dueAt = dueAt;
    this.occurrence = occurrence;
    this.retries = retries;
    this.failure = Objects.requireNonNull(failure);
  }
  
  public String getEvent() { return event; }
  
  public void setEvent(final String event) { this.event = event; }
  
  public LocalDateTime getDueAt() { return dueAt; }
  
  public void setDueAt(final LocalDateTime dueAt) { this.dueAt = dueAt; }
  
  public int getOccurrence() { return occurrence; }
  
  public void setOccurrence(final int occurrence) { this.occurrence = occurrence; }
  
  public int getRetries() { return retries; }
  
  public void setRetries(final int retries) { this.retries = retries; }
  
  public Optional<String> getFailure() { return failure; }
  
  public void setFailure(final Optional<String> failure) {
    this.failure = Objects.requireNonNull(failure);
  }
  
  /**
   * @param now a point in time of the state, i.e., in UTC
   * @return whether the timer has elapsed at that point in time
   */
  public boolean isDue(final LocalDateTime now) {
    return !dueAt.isAfter(now);
  }
  
  /** @return whether the engine still executes the deadline, i.e., whether it has retries left */
  public boolean isExecutable() {
    return retries > 0;
  }
  
  /** @return a deadline with the same attributes that is independent of this one */
  public BPMNDeadline copy() {
    return new BPMNDeadline(event, dueAt, occurrence, retries, failure);
  }
  
  @Override
  public String toString() {
    return "BPMNDeadline[" + event + " due " + dueAt + ", occurrence " + occurrence + ", retries "
        + retries + failure.map(reason -> ", failed: " + reason).orElse("") + "]";
  }
  
}
