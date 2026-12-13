/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

/**
 * The status of a process instance, cf. the enumeration {@code BPMNStatus} of the class diagram
 * {@code BPMNState}.
 */
public enum BPMNStatus {
  
  /** The instance waits for a signal: an activity to be completed or an event to occur. */
  ACTIVE,
  
  /** The instance ended regularly: it carries no token anymore. */
  COMPLETED,
  
  /** A terminate end event ended the instance. */
  TERMINATED,
  
  /** The instance ended abnormally, e.g., by an error that nobody caught or by a deadlock. */
  FAILED
  
}
