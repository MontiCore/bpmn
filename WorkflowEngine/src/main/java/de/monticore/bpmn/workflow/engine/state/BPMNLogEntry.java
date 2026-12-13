/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.time.LocalDateTime;

/**
 * What happened in a process instance, cf. the class {@code BPMNLogEntry} of the class diagram
 * {@code BPMNState}.
 *
 * <p>The log is the audit trail of an instance. It is also part of its state: the events that
 * occurred in the instance are the entries of the kind {@link BPMNLogKind#EVENT_OCCURRED}, in
 * their order; they are stored nowhere else.
 */
public class BPMNLogEntry {
  
  /**
   * The position in the log of the instance, starting with 1. It is what orders the log: a store
   * need not keep the order of the entries.
   */
  protected int number;
  
  protected BPMNLogKind kind;
  
  /** The name of the element in the model; empty for an entry about the instance as a whole. */
  protected String element;
  
  /** Further information, e.g., why a step or the instance failed; empty if there is none. */
  protected String detail;
  
  /** When it happened, in UTC with a precision of microseconds. */
  protected LocalDateTime occurredAt;
  
  public BPMNLogEntry() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNLogEntry(final int number, final BPMNLogKind kind, final String element,
      final String detail, final LocalDateTime occurredAt) {
    this.number = number;
    this.kind = kind;
    this.element = element;
    this.detail = detail;
    this.occurredAt = occurredAt;
  }
  
  public int getNumber() { return number; }
  
  public void setNumber(final int number) { this.number = number; }
  
  public BPMNLogKind getKind() { return kind; }
  
  public void setKind(final BPMNLogKind kind) { this.kind = kind; }
  
  public String getElement() { return element; }
  
  public void setElement(final String element) { this.element = element; }
  
  public String getDetail() { return detail; }
  
  public void setDetail(final String detail) { this.detail = detail; }
  
  public LocalDateTime getOccurredAt() { return occurredAt; }
  
  public void setOccurredAt(final LocalDateTime occurredAt) { this.occurredAt = occurredAt; }
  
  /** @return an entry with the same attributes that is independent of this one */
  public BPMNLogEntry copy() {
    return new BPMNLogEntry(number, kind, element, detail, occurredAt);
  }
  
  @Override
  public String toString() {
    return "BPMNLogEntry[" + number + " " + kind + " " + element + (detail == null || detail
        .isEmpty() ? "" : ": " + detail) + " at " + occurredAt + "]";
  }
  
}
