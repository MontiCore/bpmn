/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

import java.time.LocalDateTime;

/**
 * A deployed version of a process model, cf. the class {@code BPMNDefinition} of the class diagram
 * {@code BPMNState}.
 *
 * <p>What is stored is the source of the model. The parsed model and its interpreter only live in
 * the memory of an engine, which builds them again from the source after a restart. A process is
 * identified by its name; every deployment of the same process is a further version of it.
 */
public class BPMNDefinition {
  
  /** The name of the process; it is the same for all versions. */
  protected String processModelName;
  
  protected int version;
  
  /** The source of the process model as it has been deployed. */
  protected String source;
  
  /** When the version has been deployed, in UTC with a precision of microseconds. */
  protected LocalDateTime deployedAt;
  
  public BPMNDefinition() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNDefinition(final String processModelName, final int version, final String source,
      final LocalDateTime deployedAt) {
    this.processModelName = processModelName;
    this.version = version;
    this.source = source;
    this.deployedAt = deployedAt;
  }
  
  public String getProcessModelName() { return processModelName; }
  
  public void setProcessModelName(final String processModelName) {
    this.processModelName = processModelName;
  }
  
  public int getVersion() { return version; }
  
  public void setVersion(final int version) { this.version = version; }
  
  public String getSource() { return source; }
  
  public void setSource(final String source) { this.source = source; }
  
  public LocalDateTime getDeployedAt() { return deployedAt; }
  
  public void setDeployedAt(final LocalDateTime deployedAt) { this.deployedAt = deployedAt; }
  
  /**
   * @return the identity of this version, e.g., {@code Order:2}. It is derived from the name of the
   * process and the version and is no attribute of its own.
   */
  public String getId() { return processModelName + ":" + version; }
  
  /** @return a definition with the same attributes that is independent of this one */
  public BPMNDefinition copy() {
    return new BPMNDefinition(processModelName, version, source, deployedAt);
  }
  
  @Override
  public String toString() { return "BPMNDefinition[" + getId() + "]"; }
  
}
