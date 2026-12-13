/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.monticore.bpmn.interpreter.BPMNInterpreter;
import de.monticore.bpmn.interpreter.BPMNInterpreterBuilder;
import de.monticore.bpmn.interpreter.BPMNState;
import de.monticore.bpmn.interpreter.BPMNTraceEntry;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueBoolean;
import de.monticore.values.MCValueDouble;
import de.monticore.values.MCValueFactory;
import de.monticore.values.MCValueInt;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Drives the two interpreters of the Workflow language with the same signals and the same data and
 * checks after every step that they are in the same state.
 *
 * <p>The reference is {@link BPMNInterpreter}, the hand-written token game. The candidate is
 * {@link ProcessInterpreter}, which is built with the interpreter framework of MontiCore. The
 * signals of a run and the values of the data objects are chosen by a random generator with a
 * fixed seed, so a run can be repeated.
 *
 * <p>Compared after every step: the tokens of every sequence flow and their order, the running
 * activities and the waiting events in the order they got into that state, the iteration counters,
 * the events that occurred, the trace of the step, the flags terminated, failed and finished, the
 * reason of a failure, what may be signalled next and in which order, the values of the data
 * objects that have a value, and the codes of what the step logged.
 *
 * <p>This class is the contract of the candidate. It is not adapted to an implementation.
 */
public class InterpreterParity {
  
  /** Provides the values that the data objects get in a run. */
  public interface ValueSource {
    
    /** @return the next value for the data object, empty to leave it as it is */
    Optional<MCValue> valueFor(VariableSymbol variable, Random random);
    
  }
  
  /** How the runs of a comparison are shaped. */
  public static class Settings {
    
    public int runs = 200;
    
    public int maxSteps = 80;
    
    public long seed = 0;
    
    /** How likely a data object has a value when a run starts. */
    public double assignProbability = 0.9;
    
    /** How likely the data objects get new values before a step. */
    public double changeProbability = 0.3;
    
    /** How likely a step signals something that is not enabled. */
    public double wrongSignalProbability = 0.08;
    
    public ValueSource values = InterpreterParity::defaultValue;
    
    public Settings runs(final int runs) {
      this.runs = runs;
      return this;
    }
    
    public Settings maxSteps(final int maxSteps) {
      this.maxSteps = maxSteps;
      return this;
    }
    
    public Settings assignProbability(final double assignProbability) {
      this.assignProbability = assignProbability;
      return this;
    }
    
    public Settings wrongSignalProbability(final double wrongSignalProbability) {
      this.wrongSignalProbability = wrongSignalProbability;
      return this;
    }
    
    public Settings values(final ValueSource values) {
      this.values = values;
      return this;
    }
    
  }
  
  /** What the runs of a comparison covered, so that a test can tell whether it probed anything. */
  public static class Coverage {
    
    public int runs;
    
    public int steps;
    
    public int wrongSignals;
    
    public int finishedRuns;
    
    public int terminatedRuns;
    
    public int failedRuns;
    
    public int deadlockedRuns;
    
    public int runsEndedByAnError;
    
    public int maxIterations;
    
    public int maxTokensOnOneFlow;
    
    public int maxRunningAtOnce;
    
    public int restoredInstances;
    
    /** How often each kind of trace entry occurred. */
    public final Map<String, Integer> traceKinds = new TreeMap<>();
    
    /** How often each message was logged; a message begins with its kind and its code. */
    public final Map<String, Integer> codes = new TreeMap<>();
    
    public int traceKind(final String kind) {
      return traceKinds.getOrDefault(kind, 0);
    }
    
    /** @return how often a message with that code was logged */
    public int code(final String code) {
      return codes.entrySet().stream().filter(entry -> entry.getKey().contains(code)).mapToInt(
          Map.Entry::getValue).sum();
    }
    
    @Override
    public String toString() {
      return "runs=" + runs + ", steps=" + steps + ", wrongSignals=" + wrongSignals
          + ", finishedRuns=" + finishedRuns + ", terminatedRuns=" + terminatedRuns
          + ", failedRuns=" + failedRuns + ", deadlockedRuns=" + deadlockedRuns
          + ", runsEndedByAnError=" + runsEndedByAnError + ", maxIterations=" + maxIterations
          + ", maxTokensOnOneFlow=" + maxTokensOnOneFlow + ", maxRunningAtOnce=" + maxRunningAtOnce
          + ", restoredInstances=" + restoredInstances + ", traceKinds=" + traceKinds + ", codes="
          + codes;
    }
    
  }
  
  protected final ASTWFProcess process;
  
  protected final Settings settings;
  
  /** Built once; it serves all runs, every run is an instance of its own. */
  protected final ProcessInterpreter candidate;
  
  protected final Coverage coverage = new Coverage();
  
  public InterpreterParity(final ASTWFProcess process, final Settings settings) {
    this.process = process;
    this.settings = settings;
    
    // building the interpreters must report the same
    int findings = Log.getFindings().size();
    final BPMNInterpreter reference = BPMNInterpreterBuilder.buildDefault(process);
    final List<String> expected = findingsSince(findings);
    findings = Log.getFindings().size();
    this.candidate = ProcessInterpreterBuilder.buildDefault(process);
    assertEquals(expected, findingsSince(findings), "what building the interpreter logged");
    assertSameStructure(reference);
  }
  
  public ProcessInterpreter getCandidate() { return candidate; }
  
  /** Performs the runs and fails with the first difference between the two interpreters. */
  public Coverage run() {
    for (int run = 0; run < settings.runs; run++) {
      runOnce(run);
      coverage.runs++;
    }
    return coverage;
  }
  
  /* ======================================================================
   * One run
   * ====================================================================== */
  
  protected void runOnce(final int run) {
    // seeds that lie side by side give nearly the same first choices, so the seed is mixed first
    final Random random = new Random(new SplittableRandom(settings.seed + run).nextLong());
    final BPMNInterpreter reference = BPMNInterpreterBuilder.buildDefault(process);
    ProcessFrame instance = candidate.newInstance();
    Log.getFindings().clear();
    
    for (VariableSymbol variable : candidate.getVariableSymbols()) {
      if (random.nextDouble() < settings.assignProbability) {
        assign(variable, random, reference, instance);
      }
    }
    
    int findings = Log.getFindings().size();
    BPMNState state = reference.start();
    final List<String> expectedCodes = codesSince(findings);
    final List<String> expectedFindings = findingsSince(findings);
    findings = Log.getFindings().size();
    candidate.start(instance);
    String when = "run " + run + " after the start";
    assertEquals(expectedFindings, findingsSince(findings), when + ": what the step logged");
    assertSameState(reference, state, instance, when);
    record(reference, state, expectedCodes);
    if (!expectedCodes.isEmpty()) {
      coverage.runsEndedByAnError++;
      return;
    }
    
    for (int step = 0; step < settings.maxSteps; step++) {
      final List<ASTFlowElement> enabled = new ArrayList<>(reference.getEnabledSignals(state));
      final List<ASTFlowElement> notEnabled = new ArrayList<>(signalsOf(reference));
      notEnabled.removeAll(enabled);
      
      final boolean lastStep = enabled.isEmpty();
      final boolean wrong = lastStep || (!notEnabled.isEmpty() && random.nextDouble()
          < settings.wrongSignalProbability);
      if (wrong && notEnabled.isEmpty()) {
        break;
      }
      if (random.nextDouble() < settings.changeProbability) {
        for (VariableSymbol variable : candidate.getVariableSymbols()) {
          assign(variable, random, reference, instance);
        }
      }
      // now and then the instance continues from a state that was written slot by slot
      if (random.nextInt(10) == 0) {
        instance = rebuilt(reference, state, instance, "run " + run + " before step " + step);
      }
      
      final ASTFlowElement signal = wrong ? notEnabled.get(random.nextInt(notEnabled.size()))
          : enabled.get(random.nextInt(enabled.size()));
      when = "run " + run + " after step " + step + " (" + (wrong ? "not enabled: " : "")
          + reference.getQualifiedName(signal) + ")";
      
      // the step must not change the state it started from: a copy stays as it was
      final BPMNState before = state;
      final ProcessFrame copy = candidate.copy(instance);
      final Map<String, Object> valuesBefore = values(reference.snapshotVariables());
      
      findings = Log.getFindings().size();
      state = signal instanceof ASTWFActivity activity ? reference.interpret(state, activity)
          : reference.interpret(state, (ASTWFEvent) signal);
      final List<String> expected = codesSince(findings);
      final List<String> expectedLogged = findingsSince(findings);
      findings = Log.getFindings().size();
      if (signal instanceof ASTWFActivity activity) {
        candidate.complete(instance, activity);
      }
      else {
        candidate.occur(instance, (ASTWFEvent) signal);
      }
      assertEquals(expectedLogged, findingsSince(findings), when + ": what the step logged");
      assertSameState(reference, state, instance, when);
      assertSameControlFlow(reference, before, copy, when + ": the copy taken before the step");
      assertEquals(valuesBefore, values(candidate.snapshotVariables(copy)), when
          + ": the values of the copy taken before the step");
      
      record(reference, state, expected);
      coverage.steps++;
      if (wrong) {
        coverage.wrongSignals++;
        Log.getFindings().clear();
        if (lastStep) {
          break;
        }
        continue;
      }
      if (!expected.isEmpty()) {
        // the step failed half way; an engine would discard it, so the run ends here
        coverage.runsEndedByAnError++;
        Log.getFindings().clear();
        return;
      }
    }
    
    if (state.isTerminated()) {
      coverage.terminatedRuns++;
    }
    else if (state.isFailed()) {
      coverage.failedRuns++;
    }
    else if (state.isFinished()) {
      coverage.finishedRuns++;
    }
    else if (reference.isDeadlocked(state)) {
      coverage.deadlockedRuns++;
    }
    Log.getFindings().clear();
  }
  
  /** @return the activities and events of the process, i.e., everything that could be signalled */
  protected List<ASTFlowElement> signalsOf(final BPMNInterpreter reference) {
    return reference.getNodes().stream().filter(node -> node instanceof ASTWFActivity
        || node instanceof ASTWFEvent).toList();
  }
  
  protected void assign(final VariableSymbol variable, final Random random,
      final BPMNInterpreter reference, final ProcessFrame instance) {
    final Optional<MCValue> value = settings.values.valueFor(variable, random);
    if (value.isPresent()) {
      reference.setVariable(variable, value.get());
      candidate.setVariable(instance, variable, value.get());
    }
  }
  
  /**
   * Writes the state of the reference into a new instance of the candidate, the way an engine
   * restores a stored instance, and checks that the result equals the instance the candidate
   * reached by its own steps.
   */
  protected ProcessFrame rebuilt(final BPMNInterpreter reference, final BPMNState state,
      final ProcessFrame instance, final String when) {
    if (reference.snapshotVariables().containsValue(null)) {
      // a data object that counts as having a value but holds none: no API can write that
      return instance;
    }
    final ProcessFrame rebuilt = candidate.newInstance();
    // an instance that has ended keeps what started after it ended, so the end comes first
    if (state.isTerminated()) {
      candidate.setTerminated(rebuilt);
    }
    if (state.isFailed()) {
      candidate.setFailed(rebuilt, state.getFailure().orElse(""));
    }
    state.getTokens().forEach(flow -> candidate.addToken(rebuilt, flow));
    state.getRunning().forEach(activity -> candidate.addRunning(rebuilt, activity));
    state.getWaiting().forEach(event -> candidate.addWaiting(rebuilt, event));
    state.getThrown().forEach(event -> candidate.addThrown(rebuilt, event));
    for (ASTFlowElement node : reference.getNodes()) {
      if (node instanceof ASTWFActivity activity && state.getIterations(activity) > 0) {
        candidate.setIterations(rebuilt, activity, state.getIterations(activity));
      }
    }
    reference.snapshotVariables().forEach((variable, value) -> candidate.setVariable(rebuilt,
        variable, value));
    
    assertSameControlFlow(reference, state, rebuilt, when + ": the rebuilt instance");
    assertEquals(values(candidate.snapshotVariables(instance)), values(candidate.snapshotVariables(
        rebuilt)), when + ": the values of the rebuilt instance");
    coverage.restoredInstances++;
    return rebuilt;
  }
  
  protected void record(final BPMNInterpreter reference, final BPMNState state,
      final List<String> codes) {
    for (BPMNTraceEntry entry : state.getTrace()) {
      coverage.traceKinds.merge(entry.getKind().name(), 1, Integer::sum);
    }
    for (String code : codes) {
      coverage.codes.merge(code, 1, Integer::sum);
    }
    for (ASTFlowElement node : reference.getNodes()) {
      if (node instanceof ASTWFActivity activity) {
        coverage.maxIterations = Math.max(coverage.maxIterations, state.getIterations(activity));
      }
      for (SequenceFlow flow : node.getOutgoingsList()) {
        coverage.maxTokensOnOneFlow = Math.max(coverage.maxTokensOnOneFlow, state.countTokens(
            flow));
      }
    }
    coverage.maxRunningAtOnce = Math.max(coverage.maxRunningAtOnce, state.getRunning().size());
  }
  
  /* ======================================================================
   * Comparing
   * ====================================================================== */
  
  /** What does not change while a process runs has to be the same in both interpreters. */
  protected void assertSameStructure(final BPMNInterpreter reference) {
    assertEquals(reference.getNodes(), candidate.getNodes(), "the nodes and their order");
    for (ASTFlowElement node : reference.getNodes()) {
      assertEquals(reference.getQualifiedName(node), candidate.getQualifiedName(node),
          "qualified name");
      assertEquals(reference.getScope(node), candidate.getScope(node), "the scope of " + reference
          .getQualifiedName(node));
    }
    assertEquals(new ArrayList<>(reference.getBoundaryOwners().entrySet()), new ArrayList<>(
        candidate.getBoundaryOwners().entrySet()), "the boundary events and their order");
    assertEquals(reference.getVariableSymbols(), candidate.getVariableSymbols(),
        "the data objects and their order");
    assertEquals(reference.getLimitations(), candidate.getLimitations(), "the limitations");
  }
  
  protected void assertSameState(final BPMNInterpreter reference, final BPMNState expected,
      final ProcessFrame instance, final String when) {
    assertSameControlFlow(reference, expected, instance, when);
    assertEquals(describeTrace(reference, expected), describeTrace(reference, instance), when
        + ": the trace of the step");
    assertEquals(values(reference.snapshotVariables()), values(candidate.snapshotVariables(
        instance)), when + ": the values of the data objects");
    for (VariableSymbol variable : reference.getVariableSymbols()) {
      assertEquals(reference.isAssigned(variable), candidate.isAssigned(instance, variable), when
          + ": whether '" + variable.getName() + "' has a value");
    }
  }
  
  /** Compares everything but the trace and the data, which belong to a step resp. the instance. */
  protected void assertSameControlFlow(final BPMNInterpreter reference, final BPMNState expected,
      final ProcessFrame instance, final String when) {
    final List<SequenceFlow> tokens = new ArrayList<>();
    expected.getTokens().forEach(tokens::add);
    assertEquals(names(tokens), names(candidate.getTokens(instance)), when
        + ": the tokens and their order");
    for (ASTFlowElement node : reference.getNodes()) {
      for (SequenceFlow flow : node.getOutgoingsList()) {
        assertEquals(expected.countTokens(flow), candidate.countTokens(instance, flow), when
            + ": tokens on " + flow.getName());
      }
      if (node instanceof ASTWFActivity activity) {
        assertEquals(expected.isRunning(activity), candidate.isRunning(instance, activity), when
            + ": whether " + reference.getQualifiedName(node) + " is running");
        assertEquals(expected.getIterations(activity), candidate.getIterations(instance, activity),
            when + ": the iterations of " + reference.getQualifiedName(node));
      }
      if (node instanceof ASTWFEvent event) {
        assertEquals(expected.isWaiting(event), candidate.isWaiting(instance, event), when
            + ": whether " + reference.getQualifiedName(node) + " is waiting");
      }
    }
    assertEquals(qualified(reference, expected.getRunning()), qualified(reference, candidate
        .getRunning(instance)), when + ": the running activities and their order");
    assertEquals(qualified(reference, expected.getWaiting()), qualified(reference, candidate
        .getWaiting(instance)), when + ": the waiting events and their order");
    assertEquals(qualified(reference, expected.getThrown()), qualified(reference, candidate
        .getThrown(instance)), when + ": the events that occurred");
    assertEquals(expected.isTerminated(), candidate.isTerminated(instance), when + ": terminated");
    assertEquals(expected.isFailed(), candidate.isFailed(instance), when + ": failed");
    assertEquals(expected.getFailure(), candidate.getFailure(instance), when
        + ": the reason of the failure");
    assertEquals(expected.isFinished(), candidate.isFinished(instance), when + ": finished");
    assertEquals(qualified(reference, reference.getEnabledSignals(expected)), qualified(reference,
        candidate.getEnabledSignals(instance)), when + ": what may be signalled and its order");
    assertEquals(reference.isDeadlocked(expected), candidate.isDeadlocked(instance), when
        + ": deadlocked");
  }
  
  protected List<String> describeTrace(final BPMNInterpreter reference, final BPMNState state) {
    return state.getTrace().stream().map(entry -> entry.getKind().name() + " " + reference
        .getQualifiedName(entry.getElement())).toList();
  }
  
  protected List<String> describeTrace(final BPMNInterpreter reference,
      final ProcessFrame instance) {
    return candidate.getTrace(instance).stream().map(entry -> entry.getKind().name() + " "
        + reference.getQualifiedName(entry.getElement())).toList();
  }
  
  protected List<String> qualified(final BPMNInterpreter reference,
      final java.util.Collection<? extends ASTFlowElement> elements) {
    return elements.stream().map(reference::getQualifiedName).toList();
  }
  
  protected List<String> names(final List<SequenceFlow> flows) {
    return flows.stream().map(flow -> flow.getName() + "@" + System.identityHashCode(flow))
        .toList();
  }
  
  /** @return the values by the name of their data object, as plain Java objects */
  protected Map<String, Object> values(final Map<VariableSymbol, MCValue> variables) {
    final Map<String, Object> result = new LinkedHashMap<>();
    variables.forEach((variable, value) -> result.put(variable.getName(), value == null ? null
        : value.asNativeObject()));
    return result;
  }
  
  /**
   * @return everything that has been logged since the log had that many findings: per finding its
   * kind and its complete text with code and position, because an engine passes exactly that on.
   * This is what the two interpreters are compared by.
   */
  protected List<String> findingsSince(final int findings) {
    final List<Finding> all = Log.getFindings();
    final List<String> texts = new ArrayList<>();
    for (int i = Math.min(findings, all.size()); i < all.size(); i++) {
      texts.add((all.get(i).isWarning() ? "warning " : "error ") + all.get(i));
    }
    return texts;
  }
  
  /**
   * @return the messages that have been logged since the log had that many findings: per finding
   * its kind and its message, which begins with the code. This is what the coverage counts.
   */
  protected List<String> codesSince(final int findings) {
    final List<Finding> all = Log.getFindings();
    final List<String> codes = new ArrayList<>();
    for (int i = Math.min(findings, all.size()); i < all.size(); i++) {
      codes.add((all.get(i).isWarning() ? "warning " : "error ") + all.get(i).getMsg());
    }
    return codes;
  }
  
  /* ======================================================================
   * Values
   * ====================================================================== */
  
  protected static final int[] INTEGERS = { -1, 0, 1, 2, 3, 5, 10, 99, 100, 101, 150, 1000 };
  
  protected static final String[] TEXTS = { "", "a", "b", "text" };
  
  /**
   * A value that fits the storage format of the data object. Objects get a text, a list or a map,
   * depending on what the name of the type suggests; a data object of any other type is left as it
   * is.
   */
  public static Optional<MCValue> defaultValue(final VariableSymbol variable, final Random random) {
    return NativeStorageSelector.<Supplier<Optional<MCValue>>> switchByFormat(variable,
        () -> Optional.of(new MCValueBoolean(random.nextBoolean())), () -> Optional.of(
            new MCValueInt(INTEGERS[random.nextInt(INTEGERS.length)])), () -> Optional.of(
                new MCValueDouble(INTEGERS[random.nextInt(INTEGERS.length)] / 2.0)),
        () -> objectValue(variable, random)).get();
  }
  
  protected static Optional<MCValue> objectValue(final VariableSymbol variable,
      final Random random) {
    final String type = variable.getType().print();
    if (type.equals("String") || type.endsWith(".String")) {
      return Optional.of(MCValueFactory.createMIValueOfNativeObject(TEXTS[random.nextInt(
          TEXTS.length)]));
    }
    if (type.contains("List") || type.contains("Set") || type.contains("Collection")) {
      final List<Object> elements = new ArrayList<>();
      for (int i = random.nextInt(4); i > 0; i--) {
        elements.add("element" + i);
      }
      return Optional.of(MCValueFactory.createMIValueOfNativeObject(elements));
    }
    if (type.contains("Map")) {
      final Map<Object, Object> entries = new LinkedHashMap<>();
      for (int i = random.nextInt(4); i > 0; i--) {
        entries.put("key" + i, i);
      }
      return Optional.of(MCValueFactory.createMIValueOfNativeObject(entries));
    }
    return Optional.empty();
  }
  
}
