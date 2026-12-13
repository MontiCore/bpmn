/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A process instance, cf. the class {@code BPMNInstance} of the class diagram {@code BPMNState}.
 *
 * <p>An instance is everything the engine knows about one execution of a process: where it stands
 * (the tokens), the values of its data objects, what happened in it (the log) and the timers it
 * waits for (the deadlines). These four belong to the instance and are stored with it. The
 * definition is the version of the process the instance has been started with; it exists on its
 * own and is only referred to, so a new deployment never changes an instance that is running.
 *
 * <p>The four lists are sets of rows: their order says nothing, and a store need not hand them out
 * in the order in which they were saved. What has an order carries it as an attribute: a token and
 * a log entry have a number; a value is identified by the name of its data object, a deadline by
 * its event.
 *
 * <p>A point in time of the state is a {@code LocalDateTime} in UTC with a precision of
 * microseconds. That is what the databases behind a generated persistence keep: the type has a
 * column type, and a {@code TIMESTAMP} is rounded or cut to microseconds. The engine cuts every
 * point in time to that precision before it enters the state, so what is read from a database is
 * what has been written.
 */
public class BPMNInstance {
  
  protected String instanceId;
  
  protected BPMNStatus status;
  
  /** Why the instance is {@link BPMNStatus#FAILED}; empty otherwise. */
  protected Optional<String> failure = Optional.empty();
  
  /** When the instance has been started, in UTC. */
  protected LocalDateTime createdAt;
  
  /** When a call changed the instance the last time, in UTC. */
  protected LocalDateTime updatedAt;
  
  /** The version of the process this instance runs on. */
  protected BPMNDefinition definition;
  
  protected List<BPMNToken> tokens = new ArrayList<>();
  
  protected List<BPMNValue> values = new ArrayList<>();
  
  protected List<BPMNLogEntry> log = new ArrayList<>();
  
  protected List<BPMNDeadline> deadlines = new ArrayList<>();
  
  public BPMNInstance() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNInstance(final String instanceId, final BPMNDefinition definition,
      final BPMNStatus status, final LocalDateTime createdAt) {
    this.instanceId = instanceId;
    this.definition = definition;
    this.status = status;
    this.createdAt = createdAt;
    this.updatedAt = createdAt;
  }
  
  public String getInstanceId() { return instanceId; }
  
  public void setInstanceId(final String instanceId) { this.instanceId = instanceId; }
  
  public BPMNStatus getStatus() { return status; }
  
  public void setStatus(final BPMNStatus status) { this.status = status; }
  
  public Optional<String> getFailure() { return failure; }
  
  public void setFailure(final Optional<String> failure) {
    this.failure = Objects.requireNonNull(failure);
  }
  
  public LocalDateTime getCreatedAt() { return createdAt; }
  
  public void setCreatedAt(final LocalDateTime createdAt) { this.createdAt = createdAt; }
  
  public LocalDateTime getUpdatedAt() { return updatedAt; }
  
  public void setUpdatedAt(final LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
  
  public BPMNDefinition getDefinition() { return definition; }
  
  public void setDefinition(final BPMNDefinition definition) { this.definition = definition; }
  
  /** @return the tokens of the instance; the list can be changed */
  public List<BPMNToken> getTokens() {
    return tokens;
  }
  
  public void setTokens(final List<BPMNToken> tokens) { this.tokens = new ArrayList<>(tokens); }
  
  /** @return the values of the data objects of the instance; the list can be changed */
  public List<BPMNValue> getValues() {
    return values;
  }
  
  public void setValues(final List<BPMNValue> values) { this.values = new ArrayList<>(values); }
  
  /** @return the log of the instance; the list can be changed */
  public List<BPMNLogEntry> getLog() {
    return log;
  }
  
  public void setLog(final List<BPMNLogEntry> log) { this.log = new ArrayList<>(log); }
  
  /** @return the deadlines of the instance; the list can be changed */
  public List<BPMNDeadline> getDeadlines() {
    return deadlines;
  }
  
  public void setDeadlines(final List<BPMNDeadline> deadlines) {
    this.deadlines = new ArrayList<>(deadlines);
  }
  
  /** @return whether the instance can still be advanced, i.e., whether it has not ended */
  public boolean isActive() {
    return status == BPMNStatus.ACTIVE;
  }
  
  /**
   * Copies the instance together with what belongs to it: its tokens, its values, its log and its
   * deadlines. The definition does not belong to the instance, the copy refers to the same one. An
   * object of the application that a value refers to is not copied either.
   *
   * @return an instance that is independent of this one
   */
  public BPMNInstance copy() {
    final BPMNInstance copy = new BPMNInstance(instanceId, definition, status, createdAt);
    copy.failure = failure;
    copy.updatedAt = updatedAt;
    tokens.forEach(token -> copy.tokens.add(token.copy()));
    values.forEach(value -> copy.values.add(value.copy()));
    log.forEach(entry -> copy.log.add(entry.copy()));
    deadlines.forEach(deadline -> copy.deadlines.add(deadline.copy()));
    return copy;
  }
  
  @Override
  public String toString() {
    return "BPMNInstance[" + instanceId + ", " + (definition == null ? "no definition" : definition
        .getId()) + ", " + status + failure.map(reason -> " (" + reason + ")").orElse("") + ", "
        + tokens + ", " + values + "]";
  }
  
}
