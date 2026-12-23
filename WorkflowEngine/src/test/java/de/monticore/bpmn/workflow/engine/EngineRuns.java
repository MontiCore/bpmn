/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTFlowTarget;
import de.monticore.bpmn.workflow._ast.ASTSequenceFlow;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.bpmn.workflow._visitor.WorkflowTraverser;
import de.monticore.bpmn.workflow._visitor.WorkflowVisitor2;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types3.SymTypeRelations;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Drives two process engines through the same calls and checks after every call that an
 * application sees the same of both.
 *
 * <p>The first engine runs through: it is created once and works over a store in memory, which
 * returns the rows in the order in which they were saved. The second engine is disturbed the way
 * operation disturbs an engine. At points that the run chooses it is replaced by a new engine over
 * the same store, so the model is parsed again and whatever the old engine held in memory is gone.
 * And in every third run its store returns the rows in an arbitrary order, as a database may.
 * Neither may show: everything an engine needs to go on has to be in the store, and nothing may
 * depend on the order in which the store returns it.
 *
 * <p>The calls of a run, their values and the points at which time passes or the second engine is
 * replaced are chosen by a random generator with a fixed seed, so a run can be repeated. Both
 * engines read the same clock, which only the runs move.
 *
 * <p>A run deploys the model in both engines, starts an instance and then makes one call after the
 * other: it completes an open activity, triggers an open event, signals something that is not
 * enabled or does not exist, changes values, lets time pass and has the due timers executed, or
 * replaces the second engine.
 *
 * <p>Compared after every call: whether the call succeeded, or the class of the exception with its
 * message and its errors; what the call logged as warnings; status, failure and the points in time
 * of the instance; the enabled signals, the open activities and the open events in their order;
 * the values of the data objects and their kinds; the tokens, the running activities with their
 * iterations and the waiting events in their order; the events that occurred; the log with kind,
 * element, detail and time of every entry; the timers with event, due date, occurrence, retries
 * and failure; and the timers that a call left out because an earlier timer of the same call had
 * disarmed their event or armed it again. Checked for each engine on its own: the numbers of the
 * tokens and of the log entries have no gaps, a value has one kind, and the instance that a call
 * returns is the one that is stored.
 *
 * <p>The ids of the instances are random; in every text they are replaced by a placeholder
 * ({@link #neutral}).
 *
 * <p>One defect of the front end of the language is kept away from both engines, because it makes
 * every comparison of two parsed models a matter of chance: the outgoing flows of a node in front
 * of a flow block ({@code -> { A; B; }}) are collected by the hash codes of the AST nodes, so
 * their order changes from one parse of a model to the next. Both engines get loaders that put
 * these flows into the order of the model text ({@link #orderFlows}).
 *
 * <p>The runs do not say what a model has to do: an error that an engine makes in the same way
 * whether it is disturbed or not passes them. That is said by the tests that name their
 * expectations, e.g., {@link ProcessEngineControlFlowTest} and {@link ProcessEngineExamplesTest}.
 */
public class EngineRuns {
  
  /** How the runs are shaped. */
  public static class Settings {
    
    public int runs = 100;
    
    public int maxCalls = 40;
    
    public long seed = 0;
    
    /** Every n-th run uses a store that shuffles its rows for the second engine; 0 for none. */
    public int shuffleEvery = 3;
    
    /** How likely a data object has a value when a run starts. */
    public double assignProbability = 0.85;
    
    /** Where the symbol files of imported models are looked up, for both engines. */
    public final List<Path> symbolPath = new ArrayList<>();
    
    /** Models whose symbols a model may use without importing them, for both engines. */
    public final List<String> defaultImports = new ArrayList<>();
    
    public Settings runs(final int runs) {
      this.runs = runs;
      return this;
    }
    
    public Settings maxCalls(final int maxCalls) {
      this.maxCalls = maxCalls;
      return this;
    }
    
    public Settings seed(final long seed) {
      this.seed = seed;
      return this;
    }
    
    public Settings symbolPath(final Path... paths) {
      symbolPath.addAll(List.of(paths));
      return this;
    }
    
    public Settings defaultImport(final String qualifiedName) {
      defaultImports.add(qualifiedName);
      return this;
    }
    
  }
  
  /** What the runs covered, so that a test can tell whether they probed anything. */
  public static class Coverage {
    
    public int runs;
    
    /** The runs whose second engine worked over a store that shuffles its rows. */
    public int shuffledRuns;
    
    /** All calls that were made on both engines and compared. */
    public int calls;
    
    /** The calls that both engines refused with the same exception. */
    public int refusedCalls;
    
    /** How often the second engine was replaced by a new one over the same store. */
    public int restarts;
    
    /** The calls that let time pass and had the due timers executed. */
    public int timerCalls;
    
    public int timersExecuted;
    
    /** How often a timer could not be executed and was kept with one retry less. */
    public int timersFailed;
    
    /** Whether both engines refused to deploy the model; no instance was started then. */
    public boolean rejected;
    
    /** The runs that deployed the model a second time. */
    public int secondVersions;
    
    /** The runs whose instance could not be started. */
    public int failedStarts;
    
    public int maxTokens;
    
    public int maxRunning;
    
    public int maxWaiting;
    
    public int maxIterations;
    
    public int maxTimers;
    
    /** The largest number of timers of one instance that were due in one call. */
    public int maxTimersDueAtOnce;
    
    /**
     * The timers of an instance that were due in a call at a point in time at which another timer
     * of the instance was due as well. The order in which such timers are executed is not given by
     * their due dates.
     */
    public int tiedTimers;
    
    /**
     * The timers that a call left out, because an earlier timer of the same call had disarmed
     * their event or armed it again, cf. {@link ProcessEngine#executeDueDeadlines(Instant)}.
     */
    public int staleTimers;
    
    /** The first case of {@link #staleTimers}. */
    public String firstStaleTimer = "";
    
    /** How the runs ended, by the status of their instance. */
    public final Map<String, Integer> statuses = new TreeMap<>();
    
    /** How often each kind of log entry was written. */
    public final Map<String, Integer> logKinds = new TreeMap<>();
    
    /** How often each kind of stored value occurred after a call. */
    public final Map<String, Integer> valueKinds = new TreeMap<>();
    
    /** How often each exception was thrown by a call. */
    public final Map<String, Integer> exceptions = new TreeMap<>();
    
    /** How often each code occurred in the messages of the calls, in the log and in warnings. */
    public final Map<String, Integer> codes = new TreeMap<>();
    
    public int status(final String status) {
      return statuses.getOrDefault(status, 0);
    }
    
    public int logKind(final String kind) {
      return logKinds.getOrDefault(kind, 0);
    }
    
    public int valueKind(final String kind) {
      return valueKinds.getOrDefault(kind, 0);
    }
    
    public int code(final String code) {
      return codes.getOrDefault(code, 0);
    }
    
    /** Adds what other runs covered. */
    public void add(final Coverage other) {
      runs += other.runs;
      shuffledRuns += other.shuffledRuns;
      calls += other.calls;
      refusedCalls += other.refusedCalls;
      restarts += other.restarts;
      timerCalls += other.timerCalls;
      timersExecuted += other.timersExecuted;
      timersFailed += other.timersFailed;
      secondVersions += other.secondVersions;
      failedStarts += other.failedStarts;
      tiedTimers += other.tiedTimers;
      staleTimers += other.staleTimers;
      if (firstStaleTimer.isEmpty()) {
        firstStaleTimer = other.firstStaleTimer;
      }
      maxTokens = Math.max(maxTokens, other.maxTokens);
      maxRunning = Math.max(maxRunning, other.maxRunning);
      maxWaiting = Math.max(maxWaiting, other.maxWaiting);
      maxIterations = Math.max(maxIterations, other.maxIterations);
      maxTimers = Math.max(maxTimers, other.maxTimers);
      maxTimersDueAtOnce = Math.max(maxTimersDueAtOnce, other.maxTimersDueAtOnce);
      other.statuses.forEach((key, count) -> statuses.merge(key, count, Integer::sum));
      other.logKinds.forEach((key, count) -> logKinds.merge(key, count, Integer::sum));
      other.valueKinds.forEach((key, count) -> valueKinds.merge(key, count, Integer::sum));
      other.exceptions.forEach((key, count) -> exceptions.merge(key, count, Integer::sum));
      other.codes.forEach((key, count) -> codes.merge(key, count, Integer::sum));
    }
    
    @Override
    public String toString() {
      return (rejected ? "rejected at deployment by both engines, " : "") + "runs=" + runs
          + ", shuffledRuns=" + shuffledRuns + ", calls=" + calls + ", refusedCalls=" + refusedCalls
          + ", restarts=" + restarts + ", timerCalls=" + timerCalls + ", timersExecuted="
          + timersExecuted + ", timersFailed=" + timersFailed + ", tiedTimers=" + tiedTimers
          + ", staleTimers=" + staleTimers + (firstStaleTimer.isEmpty() ? "" : " (first: "
              + firstStaleTimer + ")") + ", secondVersions=" + secondVersions + ", failedStarts="
          + failedStarts + ", maxTokens=" + maxTokens + ", maxRunning=" + maxRunning
          + ", maxWaiting=" + maxWaiting + ", maxIterations=" + maxIterations + ", maxTimers="
          + maxTimers + ", maxTimersDueAtOnce=" + maxTimersDueAtOnce + ", statuses=" + statuses
          + ", logKinds=" + logKinds + ", valueKinds=" + valueKinds + ", exceptions=" + exceptions
          + ", codes=" + codes;
    }
    
  }
  
  /** What a call on one engine led to. */
  protected static class Outcome {
    
    protected Object result;
    
    protected RuntimeException thrown;
    
    /** What the call left in the log of MontiCore; an engine takes its errors out again. */
    protected List<String> logged = new ArrayList<>();
    
  }
  
  /** When both engines start to count time; it has a part below a microsecond on purpose. */
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00.123456789Z");
  
  /** By how much time passes in one call; the timers of the models use the same periods. */
  protected static final List<Duration> PERIODS = List.of(Duration.ofMinutes(30), Duration.ofHours(
      1), Duration.ofHours(1), Duration.ofHours(2), Duration.ofHours(23), Duration.ofDays(1),
      Duration.ofDays(1), Duration.ofDays(2), Duration.ofDays(3), Duration.ofDays(7), Duration
          .ofDays(14), Duration.ofDays(30));
  
  protected static final int[] INTEGERS = { -1, 0, 1, 2, 3, 5, 10, 99, 100, 101, 150, 1000 };
  
  protected static final String[] TEXTS = { "", "a", "b", "text", "O-1" };
  
  protected static final Pattern CODE = Pattern.compile("0x[0-9A-Za-z]{4,8}");
  
  protected static final String PLACEHOLDER = "<instance>";
  
  protected final String model;
  
  protected final String source;
  
  protected final Settings settings;
  
  protected final Coverage coverage = new Coverage();
  
  /* the state of the run that is being performed */
  
  protected AbstractProcessEngineTest.MovableClock clock;
  
  /** The engine that runs through, its store and its instance of the run. */
  protected ProcessEngine steady;
  
  protected BPMNStateStore steadyStore;
  
  protected String steadyId;
  
  /** The engine that is replaced now and then, its store and its instance of the run. */
  protected ProcessEngine disturbed;
  
  protected BPMNStateStore disturbedStore;
  
  protected String disturbedId;
  
  protected String processName;
  
  /** The qualified names of the activities and of the events of the process. */
  protected List<String> activities;
  
  protected List<String> events;
  
  protected List<VariableSymbol> dataObjects;
  
  /** The entries of the log of the instance that the statistics have counted. */
  protected int countedLog;
  
  /**
   * The timers that the engines left out in the call that is being made, in the order of the call:
   * the event, and whether it had been disarmed or armed again.
   */
  protected final List<String> skippedBySteady = new ArrayList<>();
  
  protected final List<String> skippedByDisturbed = new ArrayList<>();
  
  /**
   * @param model the name of the model, for the messages and the statistics
   * @param source the source of the model
   * @param settings how the runs are shaped
   */
  public EngineRuns(final String model, final String source, final Settings settings) {
    this.model = model;
    this.source = source;
    this.settings = settings;
  }
  
  /** Performs the runs and fails with the first difference between the two engines. */
  public Coverage run() {
    for (int run = 0; run < settings.runs && !coverage.rejected; run++) {
      runOnce(run);
      coverage.runs++;
    }
    System.out.println("[engine-runs] " + model + ": " + coverage);
    return coverage;
  }
  
  /* ======================================================================
   * One run
   * ====================================================================== */
  
  protected void runOnce(final int run) {
    // seeds that lie side by side give nearly the same first choices, so the seed is mixed first
    final Random random = new Random(new SplittableRandom(settings.seed + run).nextLong());
    final String label = model + ", run " + run;
    Log.getFindings().clear();
    clock = new AbstractProcessEngineTest.MovableClock(START);
    steadyId = null;
    disturbedId = null;
    countedLog = 0;
    final boolean shuffling = settings.shuffleEvery > 0 && run % settings.shuffleEvery
        == settings.shuffleEvery - 1;
    steadyStore = new InMemoryBPMNStateStore();
    disturbedStore = shuffling ? new AbstractProcessEngineTest.ShufflingStore(settings.seed + run)
        : new InMemoryBPMNStateStore();
    steady = newEngine(steadyStore, false);
    disturbed = newEngine(disturbedStore, false);
    if (shuffling) {
      coverage.shuffledRuns++;
    }
    
    if (!deploy(label + ", deployment")) {
      coverage.rejected = true;
      return;
    }
    if (random.nextInt(10) == 0) {
      // a second version; the instance is started with one of the two
      assertTrue(deploy(label + ", second deployment"), label + ": the second deployment");
      coverage.secondVersions++;
    }
    if (!start(random, label)) {
      coverage.failedStarts++;
      return;
    }
    
    for (int call = 0; call < settings.maxCalls; call++) {
      final String when = label + ", call " + call + ": ";
      if (!steady.findInstance(steadyId).orElseThrow().isActive()) {
        afterTheEnd(random, when);
        break;
      }
      final double choice = random.nextDouble();
      if (choice < 0.07) {
        restart(when);
      }
      else if (choice < 0.19) {
        letTimePass(random, when);
      }
      else if (choice < 0.27) {
        setVariables(random, when);
      }
      else if (choice < 0.36) {
        signalWrongly(random, when);
      }
      else {
        signalEnabled(random, when);
      }
    }
    coverage.statuses.merge(steady.findInstance(steadyId).orElseThrow().getStatus().name(), 1,
        Integer::sum);
    Log.getFindings().clear();
  }
  
  /**
   * @param store the store of the engine
   * @param replacement whether the engine replaces another one in the run that is being performed
   * @return an engine over the store that reads the clock of the run
   */
  protected ProcessEngine newEngine(final BPMNStateStore store, final boolean replacement) {
    final ProcessModelLoader loader = new TextOrderLoader();
    settings.defaultImports.forEach(loader::withDefaultImport);
    return newEngine(loader, store, replacement).withClock(clock).withSymbolPath(settings.symbolPath
        .toArray(new Path[0]));
  }
  
  /**
   * A test that wants to see whether the runs notice a defect returns an engine with that defect
   * here.
   *
   * @param loader the loader of the engine
   * @param store the store of the engine; it is the one of the first or of the second engine
   * @param replacement whether the engine replaces another one in the run that is being performed
   * @return the engine
   */
  protected ProcessEngine newEngine(final ProcessModelLoader loader, final BPMNStateStore store,
      final boolean replacement) {
    return new Observed(loader, store);
  }
  
  /** A process engine that tells the runs which timers it leaves out. */
  protected class Observed extends ProcessEngine {
    
    protected Observed(final ProcessModelLoader loader, final BPMNStateStore store) {
      super(loader, store, new TimerCalculator(ZoneOffset.UTC));
    }
    
    @Override
    protected void skipped(final BPMNInstance instance, final BPMNDeadline deadline) {
      // an instance that has ended has no timers anymore; that shows when its timers are compared
      if (instance.isActive()) {
        final boolean armedAgain = instance.getDeadlines().stream().anyMatch(other -> other
            .getEvent().equals(deadline.getEvent()));
        (getStore() == steadyStore ? skippedBySteady : skippedByDisturbed).add(deadline.getEvent()
            + (armedAgain ? " (armed again)" : " (disarmed)"));
      }
    }
    
  }
  
  /* ======================================================================
   * The order of the flows behind a flow block
   * ====================================================================== */
  
  /** A loader of the engine; the flows of a model it loads are in the order of the text. */
  public static class TextOrderLoader extends ProcessModelLoader {
    
    @Override
    protected void complete(final ASTWorkflowCompilationUnit ast) {
      super.complete(ast);
      orderFlows(ast);
    }
    
  }
  
  /**
   * Puts the outgoing flows of every node into the order in which the model text names their
   * targets. The front end adds the flows of a statement in that order, except for the flows into
   * a flow block: it collects the targets of a block in a multimap with hashed keys
   * ({@code ASTFlowBlock#asTarget}), and the keys are AST nodes, whose hash codes differ from one
   * parse to the next. So the same model text gets its flows in changing orders, and with them
   * the order of tokens, of cancellations and of the conditions of an exclusive split. Flows to
   * the same target keep the order they have, which does not depend on a hash code.
   *
   * @param ast a model after the front end
   */
  public static void orderFlows(final ASTWorkflowCompilationUnit ast) {
    final Map<ASTFlowElement, List<ASTFlowElement>> targets = new IdentityHashMap<>();
    final WorkflowTraverser traverser = WorkflowMill.traverser();
    traverser.add4Workflow(new WorkflowVisitor2() {
      
      @Override
      public void visit(final ASTSequenceFlow flow) {
        final List<ASTFlowTarget> path = flow.getPathList();
        for (int i = 0; i + 1 < path.size(); i++) {
          final List<ASTFlowElement> inOrder = targetsInOrder(path.get(i + 1));
          for (ASTFlowElement source : path.get(i).asSource()) {
            targets.computeIfAbsent(source, key -> new ArrayList<>()).addAll(inOrder);
          }
        }
      }
      
    });
    ast.accept(traverser);
    targets.forEach((source, inOrder) -> {
      final List<SequenceFlow> left = new ArrayList<>(source.getOutgoingsList());
      final List<SequenceFlow> ordered = new ArrayList<>();
      for (ASTFlowElement target : inOrder) {
        for (int i = 0; i < left.size(); i++) {
          if (left.get(i).getTarget() == target) {
            ordered.add(left.remove(i));
            break;
          }
        }
      }
      assertTrue(left.isEmpty() && ordered.size() == inOrder.size(), "the flows of '" + source
          .getName() + "' are the ones the model text names");
      source.getOutgoingsList().clear();
      source.getOutgoingsList().addAll(ordered);
    });
  }
  
  /** @return the elements that a part of a path leads to, in the order of the model text */
  protected static List<ASTFlowElement> targetsInOrder(final ASTFlowTarget part) {
    final List<ASTFlowElement> result = new ArrayList<>();
    if (part.isPresentBlock()) {
      for (ASTSequenceFlow branch : part.getBlock().getBranchList()) {
        result.addAll(targetsInOrder(branch.getPath(0)));
      }
    }
    else {
      result.addAll(part.asTarget().keys());
    }
    return result;
  }
  
  /* ======================================================================
   * The calls
   * ====================================================================== */
  
  /**
   * Deploys the model in both engines and compares what they answer.
   *
   * @return whether the model has been deployed; if not, both engines refused it the same way
   */
  protected boolean deploy(final String when) {
    final Outcome expected = attempt(() -> steady.deploy(source));
    final Outcome actual = attempt(() -> disturbed.deploy(source));
    assertSameOutcome(expected, actual, when);
    assertEquals(steadyStore.findDefinitions().size(), disturbedStore.findDefinitions().size(), when
        + ": the number of stored definitions");
    if (expected.thrown != null) {
      return false;
    }
    final BPMNDefinition steadyDefinition = (BPMNDefinition) expected.result;
    final BPMNDefinition disturbedDefinition = (BPMNDefinition) actual.result;
    assertEquals(describe(steadyDefinition, steady.getLimitations(steadyDefinition.getId())),
        describe(disturbedDefinition, disturbed.getLimitations(disturbedDefinition.getId())), when
            + ": the definition");
    assertEquals(describe(disturbedDefinition, List.of()), describe(disturbed.getDefinition(
        disturbedDefinition.getId()), List.of()), when + ": the stored definition");
    
    // what the process consists of
    final ProcessInterpreter structure = steady.deployedProcess(steadyDefinition).getInterpreter();
    processName = steadyDefinition.getProcessModelName();
    activities = new ArrayList<>();
    events = new ArrayList<>();
    for (ASTFlowElement node : structure.getNodes()) {
      if (node instanceof ASTWFActivity) {
        activities.add(structure.getQualifiedName(node));
      }
      else if (node instanceof ASTWFEvent) {
        events.add(structure.getQualifiedName(node));
      }
    }
    dataObjects = structure.getVariableSymbols();
    Log.getFindings().clear();
    return true;
  }
  
  protected String describe(final BPMNDefinition definition, final List<String> limitations) {
    return definition.getId() + " " + definition.getProcessModelName() + " " + definition
        .getVersion() + " " + definition.getDeployedAt() + " limitations " + limitations + System
            .lineSeparator() + definition.getSource();
  }
  
  /**
   * Starts the instance of the run in both engines.
   *
   * @return whether there is an instance now; if not, both engines failed the same way
   */
  protected boolean start(final Random random, final String label) {
    final Map<String, Object> values = new LinkedHashMap<>();
    for (VariableSymbol dataObject : dataObjects) {
      if (random.nextDouble() < settings.assignProbability) {
        final Object value = valueFor(dataObject, random);
        if (value != null) {
          values.put(dataObject.getName(), value);
        }
      }
    }
    final int variant = random.nextInt(20);
    final Outcome expected;
    final Outcome actual;
    final String when;
    if (variant == 0) {
      when = label + ", start of a process that is not deployed";
      expected = attempt(() -> steady.start("NoSuchProcess", copy(values)));
      actual = attempt(() -> disturbed.start("NoSuchProcess", copy(values)));
    }
    else if (variant == 1) {
      when = label + ", start of a version that is not deployed";
      expected = attempt(() -> steady.startVersion(processName, 7, copy(values)));
      actual = attempt(() -> disturbed.startVersion(processName, 7, copy(values)));
    }
    else if (variant == 2) {
      wrongValues(random, values);
      when = label + ", start with " + values;
      expected = attempt(() -> steady.start(processName, copy(values)));
      actual = attempt(() -> disturbed.start(processName, copy(values)));
    }
    else if (variant < 6) {
      when = label + ", startVersion(1, " + values + ")";
      expected = attempt(() -> steady.startVersion(processName, 1, copy(values)));
      actual = attempt(() -> disturbed.startVersion(processName, 1, copy(values)));
    }
    else if (values.isEmpty() && variant < 12) {
      when = label + ", start()";
      expected = attempt(() -> steady.start(processName));
      actual = attempt(() -> disturbed.start(processName));
    }
    else {
      when = label + ", start(" + values + ")";
      expected = attempt(() -> steady.start(processName, copy(values)));
      actual = attempt(() -> disturbed.start(processName, copy(values)));
    }
    if (expected.thrown == null && actual.thrown == null) {
      steadyId = ((BPMNInstance) expected.result).getInstanceId();
      disturbedId = ((BPMNInstance) actual.result).getInstanceId();
    }
    assertSameOutcome(expected, actual, when);
    assertEquals(steadyStore.findInstances().size(), disturbedStore.findInstances().size(), when
        + ": the number of stored instances");
    if (expected.thrown != null) {
      return false;
    }
    assertSameInstance(expected, actual, when);
    return true;
  }
  
  /** Completes an open activity or triggers an open event, with values now and then. */
  protected void signalEnabled(final Random random, final String label) {
    final List<String> enabled = steady.getEnabledSignals(steadyId);
    if (enabled.isEmpty()) {
      // an active instance that waits for nothing would be a deadlock, which ends the instance
      signalWrongly(random, label);
      return;
    }
    final String name = spelled(enabled.get(random.nextInt(enabled.size())), random);
    final boolean activity = steady.getOpenActivities(steadyId).contains(qualified(name));
    final Map<String, Object> values = random.nextInt(4) == 0 ? someValues(random) : Map.of();
    signal(name, activity, values, random.nextInt(4), label);
  }
  
  /**
   * @return the name as an application may write it: the qualified name, or now and then the plain
   * name of an element inside a sub-process, which an engine accepts if it is unique
   */
  protected String spelled(final String qualifiedName, final Random random) {
    final int separator = qualifiedName.lastIndexOf('.');
    return separator > 0 && random.nextInt(4) == 0 ? qualifiedName.substring(separator + 1)
        : qualifiedName;
  }
  
  /** @return the qualified name that a plain or qualified name stands for, if it is unique */
  protected String qualified(final String name) {
    final List<String> all = new ArrayList<>(activities);
    all.addAll(events);
    if (all.contains(name)) {
      return name;
    }
    final List<String> matches = all.stream().filter(candidate -> candidate.endsWith("." + name))
        .collect(Collectors.toList());
    return matches.size() == 1 ? matches.get(0) : name;
  }
  
  /**
   * Signals an element by one of the calls an engine offers for it.
   *
   * @param activity whether the name is that of an activity
   * @param variant which call is used
   */
  protected void signal(final String name, final boolean activity, final Map<String, Object> values,
      final int variant, final String label) {
    final Outcome expected;
    final Outcome actual;
    final String when;
    if (variant == 0) {
      when = label + "signal(" + name + ", " + values + ")";
      expected = attempt(() -> steady.signal(steadyId, name, copy(values)));
      actual = attempt(() -> disturbed.signal(disturbedId, name, copy(values)));
    }
    else if (activity && values.isEmpty() && variant == 1) {
      when = label + "completeTask(" + name + ")";
      expected = attempt(() -> steady.completeTask(steadyId, name));
      actual = attempt(() -> disturbed.completeTask(disturbedId, name));
    }
    else if (activity) {
      when = label + "completeTask(" + name + ", " + values + ")";
      expected = attempt(() -> steady.completeTask(steadyId, name, copy(values)));
      actual = attempt(() -> disturbed.completeTask(disturbedId, name, copy(values)));
    }
    else if (values.isEmpty() && variant == 1) {
      when = label + "triggerEvent(" + name + ")";
      expected = attempt(() -> steady.triggerEvent(steadyId, name));
      actual = attempt(() -> disturbed.triggerEvent(disturbedId, name));
    }
    else {
      when = label + "triggerEvent(" + name + ", " + values + ")";
      expected = attempt(() -> steady.triggerEvent(steadyId, name, copy(values)));
      actual = attempt(() -> disturbed.triggerEvent(disturbedId, name, copy(values)));
    }
    assertSameOutcome(expected, actual, when);
    assertSameInstance(expected, actual, when);
  }
  
  /** Signals something that is not enabled, that does not exist or that is no such element. */
  protected void signalWrongly(final Random random, final String label) {
    final List<String> enabled = steady.getEnabledSignals(steadyId);
    final List<String> notEnabled = new ArrayList<>(activities);
    notEnabled.addAll(events);
    notEnabled.removeAll(enabled);
    final int variant = random.nextInt(10);
    if (variant == 0) {
      signal("NoSuchElement", random.nextBoolean(), Map.of(), random.nextInt(4), label);
    }
    else if (variant == 1 && !events.isEmpty()) {
      // an event where an activity is expected
      signal(events.get(random.nextInt(events.size())), true, Map.of(), 2, label);
    }
    else if (variant == 2 && !activities.isEmpty()) {
      // an activity where an event is expected
      signal(activities.get(random.nextInt(activities.size())), false, Map.of(), 2, label);
    }
    else if (variant == 3) {
      final String when = label + "completeTask for an instance that does not exist";
      final Outcome expected = attempt(() -> steady.completeTask("no-such-instance", "A"));
      final Outcome actual = attempt(() -> disturbed.completeTask("no-such-instance", "A"));
      assertSameOutcome(expected, actual, when);
      assertSameInstance(null, null, when);
    }
    else if (!notEnabled.isEmpty()) {
      final String name = notEnabled.get(random.nextInt(notEnabled.size()));
      signal(name, activities.contains(name), random.nextInt(6) == 0 ? someValues(random) : Map
          .of(), random.nextInt(4), label);
    }
    else {
      signal("NoSuchElement", random.nextBoolean(), Map.of(), random.nextInt(4), label);
    }
  }
  
  /** Changes values without signalling anything; now and then with values that do not fit. */
  protected void setVariables(final Random random, final String label) {
    final Map<String, Object> values = someValues(random);
    if (random.nextInt(5) == 0) {
      wrongValues(random, values);
    }
    final String when = label + "setVariables(" + values + ")";
    final Outcome expected = attempt(() -> steady.setVariables(steadyId, copy(values)));
    final Outcome actual = attempt(() -> disturbed.setVariables(disturbedId, copy(values)));
    assertSameOutcome(expected, actual, when);
    assertSameInstance(expected, actual, when);
  }
  
  /** Lets time pass and has both engines execute the timers that are due. */
  protected void letTimePass(final Random random, final String label) {
    final Duration period = PERIODS.get(random.nextInt(PERIODS.size()));
    clock.now = clock.now.plus(period);
    final boolean explicit = random.nextBoolean();
    final String when = label + "after " + period + (explicit ? " executeDueDeadlines(now)"
        : " executeDueDeadlines()");
    
    // the timers of the instance that are due now, and the retries that every timer has left
    final LocalDateTime now = StateTime.of(clock.now);
    final Map<String, Integer> retries = new HashMap<>();
    final Map<LocalDateTime, Integer> dueAt = new HashMap<>();
    int due = 0;
    for (BPMNDeadline deadline : steady.findInstance(steadyId).orElseThrow().getDeadlines()) {
      retries.put(deadline.getEvent(), deadline.getRetries());
      if (deadline.isDue(now) && deadline.isExecutable()) {
        due++;
        dueAt.merge(deadline.getDueAt(), 1, Integer::sum);
      }
    }
    coverage.maxTimersDueAtOnce = Math.max(coverage.maxTimersDueAtOnce, due);
    coverage.tiedTimers += dueAt.values().stream().filter(count -> count > 1).mapToInt(
        Integer::intValue).sum();
    
    skippedBySteady.clear();
    skippedByDisturbed.clear();
    final Outcome expected = attempt(() -> explicit ? steady.executeDueDeadlines(clock.now) : steady
        .executeDueDeadlines());
    final Outcome actual = attempt(() -> explicit ? disturbed.executeDueDeadlines(clock.now)
        : disturbed.executeDueDeadlines());
    assertSameOutcome(expected, actual, when);
    assertEquals(skippedBySteady, skippedByDisturbed, when + ": the timers that the call left out");
    if (expected.thrown == null) {
      final List<?> ofSteady = (List<?>) expected.result;
      final List<?> ofDisturbed = (List<?>) actual.result;
      assertEquals(ofSteady.size(), ofDisturbed.size(), when + ": the number of executed timers");
      coverage.timersExecuted += ofSteady.size();
      for (Object instance : ofSteady) {
        assertEquals(steadyId, ((BPMNInstance) instance).getInstanceId(), when
            + ": the instance of an executed timer");
      }
      for (Object instance : ofDisturbed) {
        assertEquals(disturbedId, ((BPMNInstance) instance).getInstanceId(), when
            + ": the instance of an executed timer");
      }
    }
    coverage.staleTimers += skippedBySteady.size();
    if (!skippedBySteady.isEmpty() && coverage.firstStaleTimer.isEmpty()) {
      coverage.firstStaleTimer = when + ": " + skippedBySteady;
    }
    for (BPMNDeadline deadline : steady.findInstance(steadyId).orElseThrow().getDeadlines()) {
      if (deadline.getFailure().isPresent() && deadline.getRetries() < retries.getOrDefault(deadline
          .getEvent(), 0)) {
        coverage.timersFailed++;
      }
    }
    coverage.timerCalls++;
    assertSameInstance(null, null, when);
  }
  
  /**
   * Replaces the second engine by a new one over the same store. Whatever the old one held in
   * memory is gone: the parsed model, its interpreter, and anything else it might have kept.
   */
  protected void restart(final String label) {
    final String when = label + "the second engine replaced by a new one over its store";
    disturbed = newEngine(disturbedStore, true);
    coverage.restarts++;
    comparePictures(when);
    Log.getFindings().clear();
  }
  
  /** An instance that has ended refuses every call and has no timers left. */
  protected void afterTheEnd(final Random random, final String label) {
    final List<String> names = new ArrayList<>(activities);
    names.addAll(events);
    if (!names.isEmpty()) {
      final String name = names.get(random.nextInt(names.size()));
      signal(name, activities.contains(name), Map.of(), random.nextInt(4), label
          + "after the end, ");
    }
    setVariables(random, label + "after the end, ");
    letTimePass(random, label + "after the end, ");
  }
  
  /* ======================================================================
   * Values
   * ====================================================================== */
  
  /** @return new values for some of the data objects, possibly for none */
  protected Map<String, Object> someValues(final Random random) {
    final Map<String, Object> values = new LinkedHashMap<>();
    for (VariableSymbol dataObject : dataObjects) {
      if (random.nextInt(3) == 0) {
        final Object value = valueFor(dataObject, random);
        if (value != null) {
          values.put(dataObject.getName(), value);
        }
      }
    }
    return values;
  }
  
  /** Adds something that an engine does not accept: an unknown data object or a wrong value. */
  protected void wrongValues(final Random random, final Map<String, Object> values) {
    if (dataObjects.isEmpty() || random.nextInt(3) == 0) {
      values.put("noSuchDataObject", 1);
      return;
    }
    final VariableSymbol dataObject = dataObjects.get(random.nextInt(dataObjects.size()));
    final SymTypeExpression type = SymTypeRelations.normalize(dataObject.getType());
    if (NativeStorageSelector.isStoredAsBoolean(type)) {
      values.put(dataObject.getName(), 1);
    }
    else if (NativeStorageSelector.isStoredAsInt(type)) {
      values.put(dataObject.getName(), random.nextBoolean() ? (Object) 1.5 : (Object) "text");
    }
    else if (NativeStorageSelector.isStoredAsDouble(type)) {
      values.put(dataObject.getName(), random.nextBoolean() ? (Object) true : (Object) "text");
    }
    else {
      values.put(dataObject.getName(), null);
    }
  }
  
  /**
   * @return a value that fits the data object: a truth value, a number or a text; for a collection
   * a list of texts; for a class of a class diagram a map of its attributes. {@code null} if no
   * such value is known for the type.
   */
  protected Object valueFor(final VariableSymbol variable, final Random random) {
    return valueFor(variable.getType(), random, 0);
  }
  
  protected Object valueFor(final SymTypeExpression declared, final Random random,
      final int depth) {
    final SymTypeExpression type = SymTypeRelations.normalize(declared);
    if (NativeStorageSelector.isStoredAsBoolean(type)) {
      return random.nextBoolean();
    }
    if (NativeStorageSelector.isStoredAsInt(type)) {
      return INTEGERS[random.nextInt(INTEGERS.length)];
    }
    if (NativeStorageSelector.isStoredAsDouble(type)) {
      return INTEGERS[random.nextInt(INTEGERS.length)] / 2.0;
    }
    final String name = type.print();
    if (name.equals("String") || name.endsWith(".String")) {
      return TEXTS[random.nextInt(TEXTS.length)];
    }
    if (name.contains("List") || name.contains("Set") || name.contains("Collection")) {
      final List<Object> elements = new ArrayList<>();
      for (int i = random.nextInt(4); i > 0; i--) {
        elements.add("element" + i);
      }
      return elements;
    }
    if (name.contains("Map")) {
      final Map<String, Object> entries = new LinkedHashMap<>();
      for (int i = random.nextInt(4); i > 0; i--) {
        entries.put("key" + i, i);
      }
      return entries;
    }
    if (type.hasTypeInfo() && depth < 2) {
      // an object of a class of a class diagram, given by its attributes
      final Map<String, Object> attributes = new LinkedHashMap<>();
      for (VariableSymbol attribute : type.getTypeInfo().getVariableList()) {
        if (random.nextInt(8) == 0) {
          continue; // now and then an attribute has no value
        }
        final Object value = valueFor(attribute.getType(), random, depth + 1);
        if (value != null) {
          attributes.put(attribute.getName(), value);
        }
      }
      return attributes;
    }
    return null;
  }
  
  /**
   * @return the values for one engine: maps and lists are copied, so that no engine sees what the
   * other one did with an object
   */
  protected Map<String, Object> copy(final Map<String, Object> values) {
    final Map<String, Object> copy = new LinkedHashMap<>();
    values.forEach((name, value) -> copy.put(name, copyOf(value)));
    return copy;
  }
  
  protected Object copyOf(final Object value) {
    if (value instanceof Map<?, ?> map) {
      final Map<Object, Object> copy = new LinkedHashMap<>();
      map.forEach((key, element) -> copy.put(key, copyOf(element)));
      return copy;
    }
    if (value instanceof Collection<?> collection) {
      final List<Object> copy = new ArrayList<>();
      collection.forEach(element -> copy.add(copyOf(element)));
      return copy;
    }
    return value;
  }
  
  /**
   * @return a map or a list by its content alone, so that the two copies that the engines hold of
   * a value are compared by what is in them: the entries of a map in the order of their keys, a
   * whole number and any other number told apart. A value that is no map and no list is left as
   * it is, with its class.
   */
  protected Object plain(final Object value) {
    if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
      return plainData(value);
    }
    return value;
  }
  
  protected Object plainData(final Object value) {
    if (value instanceof Map<?, ?> map) {
      final Map<String, Object> result = new TreeMap<>();
      map.forEach((key, element) -> result.put(String.valueOf(key), plainData(element)));
      return result;
    }
    if (value instanceof Collection<?> collection) {
      return collection.stream().map(this::plainData).collect(Collectors.toList());
    }
    if (value instanceof Integer || value instanceof Long || value instanceof Short
        || value instanceof Byte) {
      return "whole number " + ((Number) value).longValue();
    }
    if (value instanceof Number number) {
      return "number " + number.doubleValue();
    }
    if (value instanceof String) {
      return "text '" + value + "'";
    }
    return value;
  }
  
  /** @return the value with its class, so that 1 and 1.0 and "1" are told apart */
  protected String typed(final Object value) {
    return value == null ? "null" : value.getClass().getSimpleName() + " " + value;
  }
  
  /* ======================================================================
   * Comparing
   * ====================================================================== */
  
  /** Makes a call and records how it ended and what it left in the log. */
  protected Outcome attempt(final Supplier<Object> call) {
    final Outcome outcome = new Outcome();
    final int findings = Log.getFindings().size();
    try {
      outcome.result = call.get();
    }
    catch (RuntimeException e) {
      outcome.thrown = e;
    }
    outcome.logged = loggedSince(findings);
    return outcome;
  }
  
  protected List<String> loggedSince(final int findings) {
    final List<Finding> all = Log.getFindings();
    final List<String> texts = new ArrayList<>();
    for (int i = Math.min(findings, all.size()); i < all.size(); i++) {
      texts.add((all.get(i).isWarning() ? "warning " : "error ") + neutral(String.valueOf(all.get(
          i))));
    }
    return texts;
  }
  
  /**
   * Both engines have to succeed, or to fail with an exception of the same class, the same message
   * and the same errors, and to leave the same in the log.
   */
  protected void assertSameOutcome(final Outcome expected, final Outcome actual,
      final String when) {
    assertEquals(describe(expected.thrown), describe(actual.thrown), when + ": how the call ended");
    assertEquals(expected.logged, actual.logged, when + ": what the call logged");
    coverage.calls++;
    if (expected.thrown != null) {
      coverage.refusedCalls++;
      coverage.exceptions.merge(expected.thrown.getClass().getSimpleName(), 1, Integer::sum);
      countCodes(String.valueOf(expected.thrown.getMessage()));
    }
    expected.logged.forEach(this::countCodes);
    Log.getFindings().clear();
  }
  
  protected String describe(final RuntimeException thrown) {
    if (thrown == null) {
      return "succeeded";
    }
    final StringBuilder text = new StringBuilder(thrown.getClass().getSimpleName()).append(": ")
        .append(neutral(String.valueOf(thrown.getMessage())));
    if (thrown instanceof ProcessExecutionException failure) {
      text.append(System.lineSeparator()).append("errors ").append(neutral(failure.getErrors()));
    }
    else if (thrown instanceof ProcessDeploymentException failure) {
      text.append(System.lineSeparator()).append("errors ").append(neutral(failure.getErrors()));
    }
    if (thrown.getCause() != null) {
      text.append(System.lineSeparator()).append("caused by ").append(thrown.getCause().getClass()
          .getSimpleName());
    }
    return text.toString();
  }
  
  protected void countCodes(final String text) {
    final Matcher matcher = CODE.matcher(text);
    while (matcher.find()) {
      coverage.codes.merge(matcher.group(), 1, Integer::sum);
    }
  }
  
  /** @return the text without the ids of the two instances, which are random */
  protected String neutral(final String text) {
    String result = text;
    if (steadyId != null) {
      result = result.replace(steadyId, PLACEHOLDER);
    }
    if (disturbedId != null) {
      result = result.replace(disturbedId, PLACEHOLDER);
    }
    return result;
  }
  
  protected List<String> neutral(final List<String> texts) {
    return texts.stream().map(this::neutral).collect(Collectors.toList());
  }
  
  /**
   * Compares everything an application can see of the instance of the run in the two engines, and
   * the instance that a call returned with the one that is stored.
   *
   * @param ofSteady what the call on the first engine led to, {@code null} if it returns no
   * instance
   * @param ofDisturbed the same for the second engine
   */
  protected void assertSameInstance(final Outcome ofSteady, final Outcome ofDisturbed,
      final String when) {
    if (steadyId == null) {
      return;
    }
    comparePictures(when);
    final BPMNInstance stored = steady.findInstance(steadyId).orElseThrow();
    if (ofSteady != null && ofSteady.thrown == null) {
      assertSamePicture(pictureOf(steady, steadyId, stored, false), pictureOf(steady, steadyId,
          (BPMNInstance) ofSteady.result, false), when + ": the stored instance of the first engine"
              + " (expected) and the instance the call returned");
    }
    if (ofDisturbed != null && ofDisturbed.thrown == null) {
      assertSamePicture(pictureOf(disturbed, disturbedId, disturbed.findInstance(disturbedId)
          .orElseThrow(), false), pictureOf(disturbed, disturbedId,
              (BPMNInstance) ofDisturbed.result, false), when + ": the stored instance of the"
                  + " second engine (expected) and the instance the call returned");
    }
    record(stored);
    Log.getFindings().clear();
  }
  
  /** Compares what the two engines show of the instance of the run, and what reading it logs. */
  protected void comparePictures(final String when) {
    final int findings = Log.getFindings().size();
    final List<String> expected = pictureOf(steady, steadyId, steady.findInstance(steadyId)
        .orElseThrow(), true);
    final List<String> expectedLogged = loggedSince(findings);
    final int between = Log.getFindings().size();
    final List<String> actual = pictureOf(disturbed, disturbedId, disturbed.findInstance(
        disturbedId).orElseThrow(), true);
    assertEquals(expectedLogged, loggedSince(between), when + ": what reading the instance logged");
    assertSamePicture(expected, actual, when);
  }
  
  /**
   * Compares two pictures of an instance line by line. The message of a failure names the lines
   * that differ first and gives both pictures in full afterwards.
   */
  protected void assertSamePicture(final List<String> expected, final List<String> actual,
      final String when) {
    if (expected.equals(actual)) {
      return;
    }
    final StringBuilder differences = new StringBuilder();
    for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
      final String expectedLine = i < expected.size() ? expected.get(i) : "(no line)";
      final String actualLine = i < actual.size() ? actual.get(i) : "(no line)";
      if (!expectedLine.equals(actualLine)) {
        differences.append(System.lineSeparator()).append("  expected: ").append(expectedLine)
            .append(System.lineSeparator()).append("  actual:   ").append(actualLine);
      }
    }
    assertEquals(String.join(System.lineSeparator(), expected), String.join(System.lineSeparator(),
        actual), when + ": the instances differ in" + differences + System.lineSeparator());
  }
  
  /** Counts what the instance of the run holds after a call. */
  protected void record(final BPMNInstance instance) {
    coverage.maxTokens = Math.max(coverage.maxTokens, numbered(instance, BPMNTokenKind.FLOW)
        .size());
    final List<BPMNToken> running = numbered(instance, BPMNTokenKind.ACTIVITY);
    coverage.maxRunning = Math.max(coverage.maxRunning, running.size());
    running.forEach(token -> coverage.maxIterations = Math.max(coverage.maxIterations, token
        .getIterations()));
    coverage.maxWaiting = Math.max(coverage.maxWaiting, numbered(instance, BPMNTokenKind.EVENT)
        .size());
    coverage.maxTimers = Math.max(coverage.maxTimers, instance.getDeadlines().size());
    instance.getValues().forEach(value -> coverage.valueKinds.merge(kindOf(value), 1,
        Integer::sum));
    final List<BPMNLogEntry> log = new ArrayList<>(instance.getLog());
    log.sort(Comparator.comparingInt(BPMNLogEntry::getNumber));
    for (int i = countedLog; i < log.size(); i++) {
      coverage.logKinds.merge(log.get(i).getKind().name(), 1, Integer::sum);
      countCodes(String.valueOf(log.get(i).getDetail()));
    }
    countedLog = log.size();
  }
  
  /** @return the kind of a stored value: which of its parts is set, {@code NULL} if none is */
  protected String kindOf(final BPMNValue value) {
    final List<String> parts = new ArrayList<>();
    value.getBooleanVal().ifPresent(part -> parts.add("BOOLEAN"));
    value.getIntVal().ifPresent(part -> parts.add("INT"));
    value.getDoubleVal().ifPresent(part -> parts.add("DOUBLE"));
    value.getStringVal().ifPresent(part -> parts.add("STRING"));
    value.getObjectVal().ifPresent(part -> parts.add("OBJECT"));
    assertTrue(parts.size() <= 1, "the value of '" + value.getName() + "' has the parts " + parts);
    return parts.isEmpty() ? "NULL" : parts.get(0);
  }
  
  /**
   * @param engine the engine that holds the instance
   * @param instanceId the id of the instance in that engine
   * @param instance the instance as the engine stores or returns it
   * @param queries whether the lines that are answered by the engine, not read from the instance,
   * are included
   * @return what an application sees of the instance, one line per fact
   */
  protected List<String> pictureOf(final ProcessEngine engine, final String instanceId,
      final BPMNInstance instance, final boolean queries) {
    final List<String> lines = new ArrayList<>();
    lines.add("definition " + instance.getDefinition().getId());
    lines.add("status " + instance.getStatus());
    lines.add("failure " + instance.getFailure().map(this::neutral));
    lines.add("created " + instance.getCreatedAt());
    lines.add("updated " + instance.getUpdatedAt());
    if (queries) {
      lines.add("signals " + engine.getEnabledSignals(instanceId));
      lines.add("activities " + engine.getOpenActivities(instanceId));
      lines.add("events " + engine.getOpenEvents(instanceId));
    }
    lines.add("tokens " + numbered(instance, BPMNTokenKind.FLOW).stream().map(BPMNToken::getElement)
        .collect(Collectors.toList()));
    lines.add("running " + numbered(instance, BPMNTokenKind.ACTIVITY).stream().map(token -> token
        .getElement() + "(" + token.getIterations() + ")").collect(Collectors.toList()));
    lines.add("waiting " + numbered(instance, BPMNTokenKind.EVENT).stream().map(
        BPMNToken::getElement).collect(Collectors.toList()));
    
    final List<BPMNLogEntry> log = new ArrayList<>(instance.getLog());
    log.sort(Comparator.comparingInt(BPMNLogEntry::getNumber));
    // the events that occurred are stored in the log only
    lines.add("occurred " + log.stream().filter(entry -> entry.getKind()
        == BPMNLogKind.EVENT_OCCURRED).map(BPMNLogEntry::getElement).collect(Collectors.toList()));
    
    final Map<String, String> values = new TreeMap<>();
    final Map<String, String> kinds = new TreeMap<>();
    for (BPMNValue value : instance.getValues()) {
      assertTrue(values.put(value.getName(), typed(plain(ProcessStateMapper.toJavaObject(value))))
          == null, "the instance has two values for '" + value.getName() + "'");
      kinds.put(value.getName(), kindOf(value));
    }
    lines.add("values " + values);
    lines.add("kinds " + kinds);
    if (queries) {
      final Map<String, Object> answered = engine.getVariables(instanceId);
      final Map<String, String> variables = new TreeMap<>();
      answered.forEach((name, value) -> variables.put(name, typed(plain(value))));
      lines.add("variables " + variables);
      lines.add("order of the variables " + new ArrayList<>(answered.keySet()));
    }
    
    for (int i = 0; i < log.size(); i++) {
      final BPMNLogEntry entry = log.get(i);
      assertEquals(i + 1, entry.getNumber(), "the numbers of the log entries are 1, 2, 3, ...");
      lines.add("log " + entry.getNumber() + " " + entry.getKind() + " '" + entry.getElement()
          + "' '" + neutral(entry.getDetail()) + "' " + entry.getOccurredAt());
    }
    final List<BPMNDeadline> deadlines = new ArrayList<>(instance.getDeadlines());
    deadlines.sort(Comparator.comparing(BPMNDeadline::getEvent));
    for (BPMNDeadline deadline : deadlines) {
      lines.add("timer " + deadline.getEvent() + " due " + deadline.getDueAt() + " occurrence "
          + deadline.getOccurrence() + " retries " + deadline.getRetries() + " failure " + deadline
              .getFailure().map(this::neutral));
    }
    return lines;
  }
  
  /** @return the tokens of one kind in the order of their numbers, which have to be 1, 2, 3, ... */
  protected List<BPMNToken> numbered(final BPMNInstance instance, final BPMNTokenKind kind) {
    final List<BPMNToken> tokens = instance.getTokens().stream().filter(token -> token.getKind()
        == kind).sorted(Comparator.comparingInt(BPMNToken::getNumber)).collect(Collectors.toList());
    for (int i = 0; i < tokens.size(); i++) {
      assertEquals(i + 1, tokens.get(i).getNumber(), "the numbers of the tokens of the kind " + kind
          + " are 1, 2, 3, ...");
      if (kind != BPMNTokenKind.ACTIVITY) {
        assertEquals(0, tokens.get(i).getIterations(), "only a running activity has iterations");
      }
    }
    return tokens;
  }
  
}
