/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.interpreter.BPMNInterpreter;
import de.monticore.bpmn.interpreter.BPMNInterpreterBuilder;
import de.monticore.bpmn.interpreter.BPMNState;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueFactory;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the tests share that play a fixed sequence of signals on the {@link ProcessInterpreter}
 * and on {@code BPMNInterpreter} at once, cf. {@link Scenario}: a test states what has to happen,
 * and the scenario assures that both interpreters do the same.
 */
public abstract class AbstractScenarioTest extends AbstractProcessInterpreterTest {
  
  /**
   * One instance of a process on both interpreters. Every step is taken on both; it fails unless
   * they logged the same and are in the same state afterwards. A step returns its trace with
   * qualified names.
   */
  protected class Scenario {
    
    protected final BPMNInterpreter reference;
    
    protected final ProcessInterpreter interpreter;
    
    protected final ProcessFrame instance;
    
    protected BPMNState state = new BPMNState();
    
    /** What the last step logged. */
    protected List<String> findings = List.of();
    
    /** The elements whose behavior has been executed, on the reference and on the candidate. */
    protected final List<String> expectedExecuted = new ArrayList<>();
    
    protected final List<String> executed = new ArrayList<>();
    
    protected Scenario(final ASTWFProcess process) {
      this.reference = BPMNInterpreterBuilder.buildDefault(process);
      this.interpreter = ProcessInterpreterBuilder.buildDefault(process);
      this.instance = interpreter.newInstance();
      assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    }
    
    /** Attaches a behavior to every node that notes that the node has been executed. */
    protected Scenario withBehaviors() {
      for (ASTFlowElement node : interpreter.getNodes()) {
        final String name = interpreter.getQualifiedName(node);
        reference.setBehavior(node, frame -> expectedExecuted.add(name));
        interpreter.setBehavior(node, frame -> executed.add(name));
      }
      return this;
    }
    
    protected Scenario set(final String name, final Object value) {
      final VariableSymbol symbol = variable(interpreter, name);
      final MCValue mcValue = MCValueFactory.createMIValueOfNativeObject(value);
      reference.setVariable(symbol, mcValue);
      interpreter.setVariable(instance, symbol, mcValue);
      return this;
    }
    
    protected List<String> start() {
      state = reference.start();
      final List<String> expected = takeFindings();
      interpreter.start(instance);
      return compared(expected);
    }
    
    protected List<String> complete(final String name) {
      final ASTWFActivity activity = activity(interpreter, name);
      state = reference.interpret(state, activity);
      final List<String> expected = takeFindings();
      interpreter.complete(instance, activity);
      return compared(expected);
    }
    
    protected List<String> occur(final String name) {
      final ASTWFEvent event = event(interpreter, name);
      state = reference.interpret(state, event);
      final List<String> expected = takeFindings();
      interpreter.occur(instance, event);
      return compared(expected);
    }
    
    protected List<String> completeAllRunning() {
      state = reference.completeAllRunning(state);
      final List<String> expected = takeFindings();
      interpreter.completeAllRunning(instance);
      return compared(expected);
    }
    
    /** Puts both interpreters into a state in which the activity is in one of its iterations. */
    protected Scenario restoreRunning(final String name, final int iterations) {
      final ASTWFActivity activity = activity(interpreter, name);
      state.addRunning(activity);
      interpreter.addRunning(instance, activity);
      for (int i = 0; i < iterations; i++) {
        state.incIterations(activity);
      }
      interpreter.setIterations(instance, activity, iterations);
      return this;
    }
    
    /** Gives the activity completed iterations in both interpreters although it is not running. */
    protected Scenario restoreIterations(final String name, final int iterations) {
      final ASTWFActivity activity = activity(interpreter, name);
      for (int i = 0; i < iterations; i++) {
        state.incIterations(activity);
      }
      interpreter.setIterations(instance, activity, iterations);
      return this;
    }
    
    /** Puts a token on the flow of that name in both interpreters. */
    protected Scenario restoreToken(final String name) {
      final SequenceFlow flow = interpreter.getNodes().stream().flatMap(node -> node
          .getOutgoingsList().stream()).filter(candidate -> candidate.getName().equals(name))
          .findFirst().orElseThrow();
      state.addToken(flow);
      interpreter.addToken(instance, flow);
      return this;
    }
    
    /** Lets the event wait in both interpreters, whatever its kind. */
    protected Scenario restoreWaiting(final String name) {
      final ASTWFEvent event = event(interpreter, name);
      state.addWaiting(event);
      interpreter.addWaiting(instance, event);
      return this;
    }
    
    /** @return the trace of the step, after both interpreters have been found equal */
    protected List<String> compared(final List<String> expectedFindings) {
      findings = takeFindings();
      assertEquals(expectedFindings, findings, "what the step logged");
      assertEquals(state.getTrace().stream().map(entry -> entry.getKind() + " " + reference
          .getQualifiedName(entry.getElement())).toList(), trace(), "the trace of the step");
      assertEquals(qualified(state.getRunning()), running(), "the running activities");
      assertEquals(qualified(state.getWaiting()), waiting(), "the waiting events");
      assertEquals(qualified(state.getThrown()), thrown(), "the events that occurred");
      assertEquals(state.getTokens().stream().map(SequenceFlow::getName).toList(), tokens(),
          "the tokens");
      assertEquals(qualified(reference.getEnabledSignals(state)), enabled(),
          "what may be signalled");
      for (ASTFlowElement node : reference.getNodes()) {
        if (node instanceof ASTWFActivity activity) {
          assertEquals(state.getIterations(activity), interpreter.getIterations(instance, activity),
              "the iterations of " + reference.getQualifiedName(node));
        }
      }
      assertEquals(state.isTerminated(), interpreter.isTerminated(instance), "terminated");
      assertEquals(state.isFailed(), interpreter.isFailed(instance), "failed");
      assertEquals(state.getFailure(), interpreter.getFailure(instance), "the failure");
      assertEquals(state.isFinished(), interpreter.isFinished(instance), "finished");
      assertEquals(reference.isDeadlocked(state), interpreter.isDeadlocked(instance), "deadlocked");
      assertEquals(values(reference.snapshotVariables()), values(interpreter.snapshotVariables(
          instance)), "the values of the data objects");
      assertEquals(expectedExecuted, executed, "the behaviors that have been executed");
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
    
    protected Map<String, Object> values(final Map<VariableSymbol, MCValue> variables) {
      final Map<String, Object> result = new LinkedHashMap<>();
      variables.forEach((variable, value) -> result.put(variable.getName(), value == null ? null
          : value.asNativeObject()));
      return result;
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
