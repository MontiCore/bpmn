/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;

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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Drives instances of a process with random signals and random data and checks after every step
 * what has to hold in every run, whatever the model is.
 *
 * <p>One interpreter is built for the process and serves all runs; every run is an instance of its
 * own. The calculations of the interpreter are built once and shared by its instances, so an
 * instance must not leave anything behind in them. That is what a run checks: every step is also
 * taken on an instance of an interpreter that has been built anew for this run, and both have to
 * log the same and to be in the same state afterwards. Two more things are checked on the way:
 *
 * <ul>
 * <li>A step changes its instance and nothing else: a copy taken before the step is still in the
 * state from before the step.
 * <li>The state of an instance can be written slot by slot, the way an engine restores a stored
 * instance: now and then the run goes on with an instance that has been rebuilt that way.
 * </ul>
 *
 * <p>The signals of a run and the values of the data objects are chosen by a random generator with
 * a fixed seed, so a run can be repeated. Now and then a step signals something that is not
 * enabled.
 *
 * <p>Compared after every step: the tokens of every sequence flow and their order, the running
 * activities and the waiting events in the order they got into that state, the iteration counters,
 * the events that occurred, the trace of the step, the flags terminated, failed and finished, the
 * reason of a failure, what may be signalled next and in which order, the values of the data
 * objects that have a value, and what the step logged.
 *
 * <p>The runs do not state what a model has to do; the tests that play fixed scenarios do that. A
 * test that uses this class checks with the {@link Coverage} that its runs reached what its model
 * is there for.
 */
public class RandomRuns {
  
  /** Provides the values that the data objects get in a run. */
  public interface ValueSource {
    
    /** @return the next value for the data object, empty to leave it as it is */
    Optional<MCValue> valueFor(VariableSymbol variable, Random random);
    
  }
  
  /** How the runs are shaped. */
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
    
    public ValueSource values = RandomRuns::defaultValue;
    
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
  
  /** What the runs covered, so that a test can tell whether it probed anything. */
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
  protected final ProcessInterpreter interpreter;
  
  protected final Coverage coverage = new Coverage();
  
  public RandomRuns(final ASTWFProcess process, final Settings settings) {
    this.process = process;
    this.settings = settings;
    
    // building an interpreter for the process a second time reports the same and yields the same
    int findings = Log.getFindings().size();
    final ProcessInterpreter first = ProcessInterpreterBuilder.buildDefault(process);
    final List<String> expected = findingsSince(findings);
    findings = Log.getFindings().size();
    this.interpreter = ProcessInterpreterBuilder.buildDefault(process);
    assertEquals(expected, findingsSince(findings), "what building the interpreter logged");
    assertSameStructure(first);
  }
  
  public ProcessInterpreter getInterpreter() { return interpreter; }
  
  /** Performs the runs and fails with the first difference. */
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
    // the interpreter of this run only and its one instance, which takes every step as well
    final ProcessInterpreter fresh = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame mirror = fresh.newInstance();
    ProcessFrame instance = interpreter.newInstance();
    Log.getFindings().clear();
    
    for (VariableSymbol variable : interpreter.getVariableSymbols()) {
      if (random.nextDouble() < settings.assignProbability) {
        assign(variable, random, fresh, mirror, instance);
      }
    }
    
    int findings = Log.getFindings().size();
    fresh.start(mirror);
    final List<String> expectedCodes = codesSince(findings);
    final List<String> expectedFindings = findingsSince(findings);
    findings = Log.getFindings().size();
    interpreter.start(instance);
    String when = "run " + run + " after the start";
    assertEquals(expectedFindings, findingsSince(findings), when + ": what the step logged");
    assertSameState(fresh, mirror, instance, when);
    record(interpreter, instance, expectedCodes);
    if (!expectedCodes.isEmpty()) {
      coverage.runsEndedByAnError++;
      return;
    }
    
    for (int step = 0; step < settings.maxSteps; step++) {
      final List<ASTFlowElement> enabled = new ArrayList<>(interpreter.getEnabledSignals(instance));
      final List<ASTFlowElement> notEnabled = new ArrayList<>(signalsOf(interpreter));
      notEnabled.removeAll(enabled);
      
      final boolean lastStep = enabled.isEmpty();
      final boolean wrong = lastStep || (!notEnabled.isEmpty() && random.nextDouble()
          < settings.wrongSignalProbability);
      if (wrong && notEnabled.isEmpty()) {
        break;
      }
      if (random.nextDouble() < settings.changeProbability) {
        for (VariableSymbol variable : interpreter.getVariableSymbols()) {
          assign(variable, random, fresh, mirror, instance);
        }
      }
      // now and then the instance continues from a state that was written slot by slot
      if (random.nextInt(10) == 0) {
        instance = rebuilt(fresh, mirror, instance, "run " + run + " before step " + step);
      }
      
      final ASTFlowElement signal = wrong ? notEnabled.get(random.nextInt(notEnabled.size()))
          : enabled.get(random.nextInt(enabled.size()));
      when = "run " + run + " after step " + step + " (" + (wrong ? "not enabled: " : "")
          + interpreter.getQualifiedName(signal) + ")";
      
      // the step must not change the state it started from: a copy stays as it was
      final List<String> before = controlFlowOf(interpreter, instance);
      final ProcessFrame copy = interpreter.copy(instance);
      final Map<String, Object> valuesBefore = values(interpreter.snapshotVariables(instance));
      
      findings = Log.getFindings().size();
      signal(fresh, mirror, signal);
      final List<String> expected = codesSince(findings);
      final List<String> expectedLogged = findingsSince(findings);
      findings = Log.getFindings().size();
      signal(interpreter, instance, signal);
      assertEquals(expectedLogged, findingsSince(findings), when + ": what the step logged");
      assertSameState(fresh, mirror, instance, when);
      assertIterableEquals(before, controlFlowOf(interpreter, copy), when
          + ": the copy taken before the step");
      assertEquals(valuesBefore, values(interpreter.snapshotVariables(copy)), when
          + ": the values of the copy taken before the step");
      
      record(interpreter, instance, expected);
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
    
    if (interpreter.isTerminated(instance)) {
      coverage.terminatedRuns++;
    }
    else if (interpreter.isFailed(instance)) {
      coverage.failedRuns++;
    }
    else if (interpreter.isFinished(instance)) {
      coverage.finishedRuns++;
    }
    else if (interpreter.isDeadlocked(instance)) {
      coverage.deadlockedRuns++;
    }
    Log.getFindings().clear();
  }
  
  /** @return the activities and events of the process, i.e., everything that could be signalled */
  protected List<ASTFlowElement> signalsOf(final ProcessInterpreter owner) {
    return owner.getNodes().stream().filter(node -> node instanceof ASTWFActivity
        || node instanceof ASTWFEvent).toList();
  }
  
  /** Signals the element to an instance: an activity has been completed, an event occurred. */
  protected void signal(final ProcessInterpreter owner, final ProcessFrame instance,
      final ASTFlowElement signal) {
    if (signal instanceof ASTWFActivity activity) {
      owner.complete(instance, activity);
    }
    else {
      owner.occur(instance, (ASTWFEvent) signal);
    }
  }
  
  /** Gives the data object its next value in both instances of a run. */
  protected void assign(final VariableSymbol variable, final Random random,
      final ProcessInterpreter fresh, final ProcessFrame mirror, final ProcessFrame instance) {
    final Optional<MCValue> value = settings.values.valueFor(variable, random);
    if (value.isPresent()) {
      fresh.setVariable(mirror, variable, value.get());
      interpreter.setVariable(instance, variable, value.get());
    }
  }
  
  /**
   * Writes the state that the run has reached into a new instance, the way an engine restores a
   * stored instance, and checks that the result equals the instance that got there by its steps.
   *
   * @param fresh the interpreter of this run
   * @param mirror its instance, from which the state is read
   * @param instance the instance of the run
   * @return the rebuilt instance, with which the run goes on
   */
  protected ProcessFrame rebuilt(final ProcessInterpreter fresh, final ProcessFrame mirror,
      final ProcessFrame instance, final String when) {
    if (fresh.snapshotVariables(mirror).containsValue(null)) {
      // a data object that counts as having a value but holds none: no API can write that
      return instance;
    }
    final ProcessFrame rebuilt = interpreter.newInstance();
    // an instance that has ended keeps what started after it ended, so the end comes first
    if (fresh.isTerminated(mirror)) {
      interpreter.setTerminated(rebuilt);
    }
    if (fresh.isFailed(mirror)) {
      interpreter.setFailed(rebuilt, fresh.getFailure(mirror).orElse(""));
    }
    fresh.getTokens(mirror).forEach(flow -> interpreter.addToken(rebuilt, flow));
    fresh.getRunning(mirror).forEach(activity -> interpreter.addRunning(rebuilt, activity));
    fresh.getWaiting(mirror).forEach(event -> interpreter.addWaiting(rebuilt, event));
    fresh.getThrown(mirror).forEach(event -> interpreter.addThrown(rebuilt, event));
    for (ASTFlowElement node : fresh.getNodes()) {
      if (node instanceof ASTWFActivity activity && fresh.getIterations(mirror, activity) > 0) {
        interpreter.setIterations(rebuilt, activity, fresh.getIterations(mirror, activity));
      }
    }
    fresh.snapshotVariables(mirror).forEach((variable, value) -> interpreter.setVariable(rebuilt,
        variable, value));
    
    assertIterableEquals(controlFlowOf(fresh, mirror), controlFlowOf(interpreter, rebuilt), when
        + ": the rebuilt instance");
    assertEquals(values(interpreter.snapshotVariables(instance)), values(interpreter
        .snapshotVariables(rebuilt)), when + ": the values of the rebuilt instance");
    coverage.restoredInstances++;
    return rebuilt;
  }
  
  /**
   * Notes what a step reached.
   *
   * @param owner the interpreter of the instance
   * @param instance an instance after a step
   * @param codes what the step logged
   */
  protected void record(final ProcessInterpreter owner, final ProcessFrame instance,
      final List<String> codes) {
    for (ProcessTraceEntry entry : owner.getTrace(instance)) {
      coverage.traceKinds.merge(entry.getKind().name(), 1, Integer::sum);
    }
    for (String code : codes) {
      coverage.codes.merge(code, 1, Integer::sum);
    }
    for (ASTFlowElement node : owner.getNodes()) {
      if (node instanceof ASTWFActivity activity) {
        coverage.maxIterations = Math.max(coverage.maxIterations, owner.getIterations(instance,
            activity));
      }
      for (SequenceFlow flow : node.getOutgoingsList()) {
        coverage.maxTokensOnOneFlow = Math.max(coverage.maxTokensOnOneFlow, owner.countTokens(
            instance, flow));
      }
    }
    coverage.maxRunningAtOnce = Math.max(coverage.maxRunningAtOnce, owner.getRunning(instance)
        .size());
  }
  
  /* ======================================================================
   * Comparing
   * ====================================================================== */
  
  /** What does not change while a process runs is the same in every interpreter of the process. */
  protected void assertSameStructure(final ProcessInterpreter other) {
    assertEquals(other.getNodes(), interpreter.getNodes(), "the nodes and their order");
    for (ASTFlowElement node : other.getNodes()) {
      assertEquals(other.getQualifiedName(node), interpreter.getQualifiedName(node),
          "qualified name");
      assertEquals(other.getScope(node), interpreter.getScope(node), "the scope of " + other
          .getQualifiedName(node));
    }
    assertEquals(new ArrayList<>(other.getBoundaryOwners().entrySet()), new ArrayList<>(interpreter
        .getBoundaryOwners().entrySet()), "the boundary events and their order");
    assertEquals(other.getVariableSymbols(), interpreter.getVariableSymbols(),
        "the data objects and their order");
    assertEquals(other.getLimitations(), interpreter.getLimitations(), "the limitations");
  }
  
  /**
   * Checks that the instance of the run is in the state of the instance that the interpreter of
   * this run executed.
   *
   * @param fresh the interpreter of this run
   * @param mirror its instance
   * @param instance the instance of the run
   */
  protected void assertSameState(final ProcessInterpreter fresh, final ProcessFrame mirror,
      final ProcessFrame instance, final String when) {
    assertIterableEquals(controlFlowOf(fresh, mirror), controlFlowOf(interpreter, instance), when);
    assertEquals(describeTrace(fresh, mirror), describeTrace(interpreter, instance), when
        + ": the trace of the step");
    assertEquals(values(fresh.snapshotVariables(mirror)), values(interpreter.snapshotVariables(
        instance)), when + ": the values of the data objects");
    for (VariableSymbol variable : fresh.getVariableSymbols()) {
      assertEquals(fresh.isAssigned(mirror, variable), interpreter.isAssigned(instance, variable),
          when + ": whether '" + variable.getName() + "' has a value");
    }
  }
  
  /**
   * @param owner the interpreter of the instance
   * @param instance an instance
   * @return the state of the instance without the trace and the data, which belong to a step resp.
   * to the instance: one entry per fact, each with its description in front. The entries of two
   * instances of a process line up, so the first pair that differs says what differs.
   */
  protected List<String> controlFlowOf(final ProcessInterpreter owner,
      final ProcessFrame instance) {
    final List<String> state = new ArrayList<>();
    state.add("the tokens and their order: " + names(owner.getTokens(instance)));
    for (ASTFlowElement node : owner.getNodes()) {
      final String name = owner.getQualifiedName(node);
      for (SequenceFlow flow : node.getOutgoingsList()) {
        state.add("tokens on " + flow.getName() + ": " + owner.countTokens(instance, flow));
      }
      if (node instanceof ASTWFActivity activity) {
        state.add("whether " + name + " is running: " + owner.isRunning(instance, activity));
        state.add("the iterations of " + name + ": " + owner.getIterations(instance, activity));
      }
      if (node instanceof ASTWFEvent event) {
        state.add("whether " + name + " is waiting: " + owner.isWaiting(instance, event));
      }
    }
    state.add("the running activities and their order: " + qualified(owner, owner.getRunning(
        instance)));
    state.add("the waiting events and their order: " + qualified(owner, owner.getWaiting(
        instance)));
    state.add("the events that occurred: " + qualified(owner, owner.getThrown(instance)));
    state.add("terminated: " + owner.isTerminated(instance));
    state.add("failed: " + owner.isFailed(instance));
    state.add("the reason of the failure: " + owner.getFailure(instance));
    state.add("finished: " + owner.isFinished(instance));
    state.add("what may be signalled and its order: " + qualified(owner, owner.getEnabledSignals(
        instance)));
    state.add("deadlocked: " + owner.isDeadlocked(instance));
    return state;
  }
  
  protected List<String> describeTrace(final ProcessInterpreter owner,
      final ProcessFrame instance) {
    return owner.getTrace(instance).stream().map(entry -> entry.getKind().name() + " " + owner
        .getQualifiedName(entry.getElement())).toList();
  }
  
  protected List<String> qualified(final ProcessInterpreter owner,
      final Collection<? extends ASTFlowElement> elements) {
    return elements.stream().map(owner::getQualifiedName).toList();
  }
  
  /** @return the flows by their name and their identity: two flows can have the same name */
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
   * This is what the steps are compared by.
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
