/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.values.MCValueFactory;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * What the tests share that play a fixed sequence of signals on one instance of a process, cf.
 * {@link Scenario}: a test states after every step what has to have happened.
 */
public abstract class AbstractScenarioTest extends AbstractProcessInterpreterTest {
  
  /**
   * One instance of a process. A step returns its trace with qualified names. What the step logged
   * is taken out of the log and kept in {@link #findings}, so the log is empty between the steps.
   */
  protected class Scenario {
    
    protected final ProcessInterpreter interpreter;
    
    protected final ProcessFrame instance;
    
    /** What the last step logged. */
    protected List<String> findings = List.of();
    
    /** The elements whose behavior has been executed, cf. {@link #withBehaviors()}. */
    protected final List<String> executed = new ArrayList<>();
    
    protected Scenario(final ASTWFProcess process) {
      this.interpreter = ProcessInterpreterBuilder.buildDefault(process);
      this.instance = interpreter.newInstance();
      assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    }
    
    /** Attaches a behavior to every node that notes that the node has been executed. */
    protected Scenario withBehaviors() {
      for (ASTFlowElement node : interpreter.getNodes()) {
        final String name = interpreter.getQualifiedName(node);
        interpreter.setBehavior(node, frame -> executed.add(name));
      }
      return this;
    }
    
    protected Scenario set(final String name, final Object value) {
      interpreter.setVariable(instance, variable(interpreter, name), MCValueFactory
          .createMIValueOfNativeObject(value));
      return this;
    }
    
    protected List<String> start() {
      interpreter.start(instance);
      return stepped();
    }
    
    protected List<String> complete(final String name) {
      interpreter.complete(instance, activity(interpreter, name));
      return stepped();
    }
    
    protected List<String> occur(final String name) {
      interpreter.occur(instance, event(interpreter, name));
      return stepped();
    }
    
    protected List<String> completeAllRunning() {
      interpreter.completeAllRunning(instance);
      return stepped();
    }
    
    /** Puts the instance into a state in which the activity is in one of its iterations. */
    protected Scenario restoreRunning(final String name, final int iterations) {
      final ASTWFActivity activity = activity(interpreter, name);
      interpreter.addRunning(instance, activity);
      interpreter.setIterations(instance, activity, iterations);
      return this;
    }
    
    /** Gives the activity completed iterations although it is not running. */
    protected Scenario restoreIterations(final String name, final int iterations) {
      interpreter.setIterations(instance, activity(interpreter, name), iterations);
      return this;
    }
    
    /** Puts a token on the flow of that name. */
    protected Scenario restoreToken(final String name) {
      final SequenceFlow flow = interpreter.getNodes().stream().flatMap(node -> node
          .getOutgoingsList().stream()).filter(candidate -> candidate.getName().equals(name))
          .findFirst().orElseThrow();
      interpreter.addToken(instance, flow);
      return this;
    }
    
    /** Lets the event wait, whatever its kind. */
    protected Scenario restoreWaiting(final String name) {
      final ASTWFEvent event = event(interpreter, name);
      interpreter.addWaiting(instance, event);
      return this;
    }
    
    /** @return the trace of the step that has just been taken; its findings are kept */
    protected List<String> stepped() {
      findings = takeFindings();
      return trace();
    }
    
    protected List<String> trace() {
      return interpreter.getTrace(instance).stream().map(entry -> entry.getKind() + " "
          + interpreter.getQualifiedName(entry.getElement())).toList();
    }
    
    protected List<String> running() {
      return qualified(interpreter.getRunning(instance));
    }
    
    protected List<String> waiting() {
      return qualified(interpreter.getWaiting(instance));
    }
    
    protected List<String> thrown() {
      return qualified(interpreter.getThrown(instance));
    }
    
    protected List<String> tokens() {
      return interpreter.getTokens(instance).stream().map(SequenceFlow::getName).toList();
    }
    
    protected List<String> enabled() {
      return qualified(interpreter.getEnabledSignals(instance));
    }
    
    protected int iterations(final String name) {
      return interpreter.getIterations(instance, activity(interpreter, name));
    }
    
    protected boolean isFinished() { return interpreter.isFinished(instance); }
    
    protected List<String> qualified(final Collection<? extends ASTFlowElement> elements) {
      return elements.stream().map(interpreter::getQualifiedName).toList();
    }
    
    /** @return what has been logged, with kind and position, and empties the log */
    protected List<String> takeFindings() {
      final List<String> taken = Log.getFindings().stream().map(finding -> finding.getType() + " "
          + finding).toList();
      Log.getFindings().clear();
      return taken;
    }
    
  }
  
}
