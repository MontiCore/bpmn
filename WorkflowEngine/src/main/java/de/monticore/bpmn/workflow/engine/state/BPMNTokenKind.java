/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

/**
 * What a token of a process instance stands for, cf. the enumeration {@code BPMNTokenKind} of the
 * class diagram {@code BPMNState}.
 */
public enum BPMNTokenKind {
  
  /** A token on a sequence flow. */
  FLOW,
  
  /** An activity that is running. */
  ACTIVITY,
  
  /** A catching event that waits for its trigger. */
  EVENT
  
}
