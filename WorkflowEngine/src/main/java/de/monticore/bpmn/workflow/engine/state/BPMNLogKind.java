/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

/**
 * What an entry of the log of a process instance records, cf. the enumeration {@code BPMNLogKind}
 * of the class diagram {@code BPMNState}.
 */
public enum BPMNLogKind {
  
  INSTANCE_STARTED,
  
  ACTIVITY_STARTED,
  
  /** An activity ended regularly; also written for every iteration of a loop that ended. */
  ACTIVITY_ENDED,
  
  /** An activity has been interrupted, e.g., by a boundary event or a terminate event. */
  ACTIVITY_CANCELLED,
  
  /**
   * An event occurred, i.e., it has been thrown or its trigger has been caught. These entries are
   * part of the state: the events that occurred in an instance are stored nowhere else.
   */
  EVENT_OCCURRED,
  
  INSTANCE_COMPLETED,
  
  INSTANCE_TERMINATED,
  
  INSTANCE_FAILED,
  
  /** A call of the engine failed; nothing else of that call has been stored. */
  STEP_FAILED
  
}
