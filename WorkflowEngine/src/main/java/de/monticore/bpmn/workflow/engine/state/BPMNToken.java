/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine.state;

/**
 * Where a process instance stands: on a sequence flow, in a running activity or at a waiting
 * event, cf. the class {@code BPMNToken} of the class diagram {@code BPMNState}.
 *
 * <p>The element is the name in the model, so a stored instance never refers to an object of a
 * JVM. An activity or an event inside a sub-process has its qualified name, e.g.,
 * {@code Shipping.Pack}. A sequence flow has no name in the model and is named by its ends, e.g.,
 * {@code Decision->Approve}. Several tokens on the same flow are several tokens with the same
 * element.
 */
public class BPMNToken {
  
  protected BPMNTokenKind kind;
  
  protected String element;
  
  /**
   * The position among the tokens of the same kind, starting with 1. The order is observable: it
   * decides in which order activities and events are offered and cancelled. The number is what
   * keeps it: a store need not keep the order of the tokens.
   */
  protected int number;
  
  /** The completed iterations of a looping activity; 0 for every other token. */
  protected int iterations;
  
  public BPMNToken() {
    // the attributes are set one by one, e.g., by a store that reads a row
  }
  
  public BPMNToken(final BPMNTokenKind kind, final String element, final int number,
      final int iterations) {
    this.kind = kind;
    this.element = element;
    this.number = number;
    this.iterations = iterations;
  }
  
  public BPMNTokenKind getKind() { return kind; }
  
  public void setKind(final BPMNTokenKind kind) { this.kind = kind; }
  
  public String getElement() { return element; }
  
  public void setElement(final String element) { this.element = element; }
  
  public int getNumber() { return number; }
  
  public void setNumber(final int number) { this.number = number; }
  
  public int getIterations() { return iterations; }
  
  public void setIterations(final int iterations) { this.iterations = iterations; }
  
  /** @return a token with the same attributes that is independent of this one */
  public BPMNToken copy() {
    return new BPMNToken(kind, element, number, iterations);
  }
  
  @Override
  public String toString() {
    return "BPMNToken[" + kind + " " + number + " " + element + (iterations == 0 ? ""
        : ", iterations " + iterations) + "]";
  }
  
}
