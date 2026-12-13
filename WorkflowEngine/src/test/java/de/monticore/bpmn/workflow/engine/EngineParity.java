/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.engine.WorkflowEngine;
import de.monticore.bpmn.engine.definition.InMemoryProcessDefinitionRepository;
import de.monticore.bpmn.engine.definition.ProcessDefinition;
import de.monticore.bpmn.engine.history.HistoryEvent;
import de.monticore.bpmn.engine.history.InMemoryHistoryLog;
import de.monticore.bpmn.engine.instance.InMemoryProcessInstanceRepository;
import de.monticore.bpmn.engine.instance.ProcessInstance;
import de.monticore.bpmn.engine.job.InMemoryJobRepository;
import de.monticore.bpmn.engine.job.Job;
import de.monticore.bpmn.engine.state.PersistentProcessState;
import de.monticore.bpmn.engine.state.PersistentValue;
import de.monticore.bpmn.engine.state.ProcessStateJson;
import de.monticore.bpmn.interpreter.BPMNInterpreter;
import de.monticore.bpmn.interpreter.BPMNInterpreterBuilder;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTFlowTarget;
import de.monticore.bpmn.workflow._ast.ASTSequenceFlow;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerTimer;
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
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types3.SymTypeRelations;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Drives the two engines of the Workflow language through the same calls and checks after every
 * call that an application sees the same.
 *
 * <p>The reference is {@link WorkflowEngine} with its repositories in memory, which runs on
 * {@code BPMNInterpreter}. The candidate is {@link ProcessEngine} with a {@link BPMNStateStore},
 * which runs on {@code ProcessInterpreter} and keeps the state of an instance as objects of the
 * class diagram {@code BPMNState}. The calls of a run, their values and the points at which time
 * passes or the engines are replaced are chosen by a random generator with a fixed seed, so a run
 * can be repeated. Both engines read the same clock, which only the comparison moves.
 *
 * <p>A run deploys the model in both engines, starts an instance and then makes one call after the
 * other: it completes an open activity, triggers an open event, signals something that is not
 * enabled or does not exist, changes values, lets time pass and has the due timers executed, or
 * replaces both engines by new ones over the same stores. Every third run uses a store that
 * returns its rows in an arbitrary order for the candidate.
 *
 * <p>Compared after every call: whether the call succeeded, or the class of the exception with its
 * message and its errors; what the call logged as warnings; status, failure and the points in time
 * of the instance; the enabled signals, the open activities and the open events in their order;
 * the values of the data objects and their kinds; the tokens, the running activities with their
 * iterations and the waiting events in their order; the events that occurred; the log with kind,
 * element, detail and time of every entry; the timers with event, due date, occurrence, retries
 * and failure.
 *
 * <p>The two engines differ by design in a few points. Each of them is handled here in one place
 * and nowhere else; everything else has to be equal:
 *
 * <ul>
 * <li>the reference writes {@code EVENT_THROWN} into its history, the candidate
 * {@code EVENT_OCCURRED} into its log ({@link #logKindOf});
 * <li>the candidate keeps points in time in UTC cut to microseconds, the reference keeps what the
 * clock said ({@link #time});
 * <li>the candidate gives the values of an instance in the order of their names, the reference in
 * the order of the model ({@link #pictureOfCandidate});
 * <li>the reference stores a map or a list as JSON and gives back what it read from there: other
 * classes of maps, lists and numbers with the same content. The candidate refers to the object it
 * was given ({@link #plain});
 * <li>the ids of the instances are random; in every text they are replaced by a placeholder
 * ({@link #neutral});
 * <li>the reference returns the jobs it executed, the candidate the instances after their timer
 * events; their numbers are compared;
 * <li>timers of one instance that are due at the same point in time: the candidate executes first
 * those of the waiting events in the order in which the events were armed, then those of the
 * boundary events in the order of the model. The reference executes them in the order in which
 * its job repository holds them, which is the same order as long as the timers were armed by the
 * same call and no job has been stored again since. Otherwise the comparison puts the jobs of the
 * reference into the order of the rule before the call and counts that ({@link #orderTies}).
 * <li>a timer that was due when a call began and that an earlier timer of the same call disarmed
 * or armed again: the candidate does not execute it, cf.
 * {@link ProcessEngine#executeDueDeadlines(Instant)}. The reference executes the list of jobs it
 * read at the beginning of the call to its end: for an event that is not armed anymore it writes
 * a failed step into its history and stores the job again with one retry less, and an event that
 * has been armed again occurs at once, before its new due time. The candidate reports every entry
 * it leaves out through {@link ProcessEngine#skipped}, the comparison checks that the case is of
 * this kind and that both engines agreed up to the turn of that timer, also in what they held for
 * the event of the timer at that moment (nothing, or the same timer with the same new due time),
 * counts it, and ends the run there, because the two instances do not correspond anymore
 * ({@link #assertStaleTimer}).
 * </ul>
 *
 * <p>One defect of the front end of the language is kept away from both engines, because it makes
 * every comparison of two parsed models a matter of chance: the outgoing flows of a node in front
 * of a flow block ({@code -> { A; B; }}) are collected by the hash codes of the AST nodes, so
 * their order changes from one parse of a model to the next. Both engines get loaders that put
 * these flows into the order of the model text ({@link #orderFlows}).
 *
 * <p>This class is the contract of the candidate. It is not adapted to an implementation.
 */
public class EngineParity {
  
  /** How the runs of a comparison are shaped. */
  public static class Settings {
    
    public int runs = 100;
    
    public int maxCalls = 40;
    
    public long seed = 0;
    
    /** Every n-th run uses a store that shuffles its rows for the candidate; 0 for none. */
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
  
  /** What the runs of a comparison covered, so that a test can tell whether it probed anything. */
  public static class Coverage {
    
    public int runs;
    
    /** The runs whose candidate worked over a store that shuffles its rows. */
    public int shuffledRuns;
    
    /** All calls that were made on both engines and compared. */
    public int calls;
    
    /** The calls that both engines refused with the same exception. */
    public int refusedCalls;
    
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
     * How often timers of an instance that were due at the same point in time were executed in a
     * call that was compared to its end.
     */
    public int tiesExecuted;
    
    /**
     * The timers of an instance that were due at the same point in time in the calls counted by
     * {@link #staleTimers}. Such a call is compared up to the timer that the candidate left out
     * and not beyond, so these timers are not in {@link #tiesExecuted}; the order of their jobs
     * was checked against the rule before the call like that of any other.
     */
    public int tiesInStaleCalls;
    
    /**
     * How often the jobs of the reference had to be put into the order of the rule before timers
     * that were due at the same point in time were executed.
     */
    public int tiesReordered;
    
    /** The first case in which the jobs of the reference were put into another order. */
    public String firstTieReordered = "";
    
    /**
     * The calls in which the candidate left out a timer that an earlier timer of the same call
     * had disarmed or armed again, while the reference went on with it. The run ends with such a
     * call, so this is also the number of runs that ended that way; they are not in
     * {@link #statuses}.
     */
    public int staleTimers;
    
    /** Of {@link #staleTimers}: the reference wrote a failed step for the timer. */
    public int staleTimersFailed;
    
    /** Of {@link #staleTimers}: the reference let the event of the timer occur. */
    public int staleTimersExecuted;
    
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
    
    public int code(final String code) {
      return codes.getOrDefault(code, 0);
    }
    
    /** Adds what another comparison covered. */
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
      tiesExecuted += other.tiesExecuted;
      tiesInStaleCalls += other.tiesInStaleCalls;
      tiesReordered += other.tiesReordered;
      if (firstTieReordered.isEmpty()) {
        firstTieReordered = other.firstTieReordered;
      }
      staleTimers += other.staleTimers;
      staleTimersFailed += other.staleTimersFailed;
      staleTimersExecuted += other.staleTimersExecuted;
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
          + timersExecuted + ", timersFailed=" + timersFailed + ", tiesExecuted=" + tiesExecuted
          + ", tiesInStaleCalls=" + tiesInStaleCalls + ", tiesReordered=" + tiesReordered
          + (firstTieReordered.isEmpty() ? "" : " (first: " + firstTieReordered + ")")
          + ", staleTimers=" + staleTimers + " (failed in the" + " reference: " + staleTimersFailed
          + ", executed in the reference: " + staleTimersExecuted + (firstStaleTimer.isEmpty() ? ""
              : "; first: " + firstStaleTimer) + ")" + ", secondVersions=" + secondVersions
          + ", failedStarts=" + failedStarts + ", maxTokens=" + maxTokens + ", maxRunning="
          + maxRunning + ", maxWaiting=" + maxWaiting + ", maxIterations=" + maxIterations
          + ", maxTimers=" + maxTimers + ", maxTimersDueAtOnce=" + maxTimersDueAtOnce
          + ", statuses=" + statuses + ", logKinds=" + logKinds + ", valueKinds=" + valueKinds
          + ", exceptions=" + exceptions + ", codes=" + codes;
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
  
  protected WorkflowEngine reference;
  
  protected ProcessEngine candidate;
  
  protected BPMNStateStore store;
  
  protected String referenceId;
  
  protected String candidateId;
  
  protected String processName;
  
  /** The qualified names of the activities and of the events of the process. */
  protected List<String> activities;
  
  protected List<String> events;
  
  /** The qualified names of the events with a timer, in the order of the model. */
  protected List<String> timerEvents;
  
  protected List<VariableSymbol> dataObjects;
  
  /** The calls of the run so far. */
  protected int callsOfTheRun;
  
  /** The entries of the history of the reference that the statistics have counted. */
  protected int countedHistory;
  
  /** The jobs of the instance as the reference held them after the last call, by their ids. */
  protected final Map<String, Job> knownJobs = new HashMap<>();
  
  /** The call after which the reference held a job under an id it did not hold a job under. */
  protected final Map<String, Integer> firstStoredByCall = new HashMap<>();
  
  /**
   * The ids under which the reference stored another job while it held one, e.g., after a failure
   * or because the timer was armed again. Its repository in memory keeps the place of the id then.
   */
  protected final Set<String> storedAgain = new HashSet<>();
  
  /** Whether both engines are executing the due timers at the moment. */
  protected boolean executingTimers;
  
  /**
   * The timers of the instance of the run that the candidate left out in the call that is being
   * made, in the order of the call.
   */
  protected final List<SkippedTimer> skippedByCandidate = new ArrayList<>();
  
  /**
   * What the reference showed of the instance of the run when the turn of a job came in the call
   * that is being made, by the event of the job.
   */
  protected final Map<String, List<String>> beforeJobOfReference = new LinkedHashMap<>();
  
  /**
   * The timers of the instance of the run as the reference held them when the job before had been
   * executed in the call that is being made, by the event of the job whose turn came next;
   * {@code null} for the first job of a call. The reference takes a job out of its repository
   * before it executes it, so this is the last moment at which the timer of that job is seen.
   */
  protected final Map<String, List<String>> timersBeforeJobOfReference = new HashMap<>();
  
  /**
   * The timers of the instance of the run as the reference held them after the job it executed
   * last in the call that is being made; {@code null} before the first one.
   */
  protected List<String> timersAfterJobOfReference;
  
  /** Whether the run ended because the two instances do not correspond anymore. */
  protected boolean endedAtStaleTimer;
  
  /** A timer that the candidate left out, and what it showed of the instance at that moment. */
  protected static class SkippedTimer {
    
    protected final String event;
    
    /** Whether the instance had another deadline for the event: the timer was armed again. */
    protected final boolean armedAgain;
    
    protected final List<String> picture;
    
    protected SkippedTimer(final String event, final boolean armedAgain,
        final List<String> picture) {
      this.event = event;
      this.armedAgain = armedAgain;
      this.picture = picture;
    }
    
  }
  
  /**
   * @param model the name of the model, for the messages and the statistics
   * @param source the source of the model
   * @param settings how the runs are shaped
   */
  public EngineParity(final String model, final String source, final Settings settings) {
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
    System.out.println("[engine-parity] " + model + ": " + coverage);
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
    referenceId = null;
    candidateId = null;
    callsOfTheRun = 0;
    countedHistory = 0;
    knownJobs.clear();
    firstStoredByCall.clear();
    storedAgain.clear();
    endedAtStaleTimer = false;
    final boolean shuffling = settings.shuffleEvery > 0 && run % settings.shuffleEvery
        == settings.shuffleEvery - 1;
    store = shuffling ? new AbstractProcessEngineTest.ShufflingStore(settings.seed + run)
        : new InMemoryBPMNStateStore();
    reference = newReference(new InMemoryProcessDefinitionRepository(),
        new InMemoryProcessInstanceRepository(), new InMemoryJobRepository(),
        new InMemoryHistoryLog());
    candidate = newCandidate();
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
      if (!reference.findInstance(referenceId).orElseThrow().isActive()) {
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
      if (endedAtStaleTimer) {
        break;
      }
    }
    if (!endedAtStaleTimer) {
      coverage.statuses.merge(reference.findInstance(referenceId).orElseThrow().getStatus().name(),
          1, Integer::sum);
    }
    Log.getFindings().clear();
  }
  
  protected WorkflowEngine newReference(final InMemoryProcessDefinitionRepository definitions,
      final InMemoryProcessInstanceRepository instances, final InMemoryJobRepository jobs,
      final InMemoryHistoryLog history) {
    final de.monticore.bpmn.engine.ProcessModelLoader loader = new TextOrderReferenceLoader();
    settings.defaultImports.forEach(loader::withDefaultImport);
    return new WorkflowEngine(loader, definitions, instances, jobs, history,
        new de.monticore.bpmn.engine.job.TimerCalculator(ZoneOffset.UTC)) {
      
      @Override
      public ProcessInstance triggerEvent(final String instanceId, final String eventName) {
        // the reference executes a job by this call, cf. WorkflowEngine#executeDueJobs
        final boolean jobOfTheRun = executingTimers && instanceId.equals(referenceId);
        if (jobOfTheRun) {
          beforeJobOfReference.putIfAbsent(eventName, pictureOfReference(false));
          if (!timersBeforeJobOfReference.containsKey(eventName)) {
            timersBeforeJobOfReference.put(eventName, timersAfterJobOfReference);
          }
        }
        try {
          return super.triggerEvent(instanceId, eventName);
        }
        finally {
          if (jobOfTheRun) {
            timersAfterJobOfReference = timersOfReference();
          }
        }
      }
      
    }.withClock(clock).withSymbolPath(settings.symbolPath.toArray(new Path[0]));
  }
  
  protected ProcessEngine newCandidate() {
    final ProcessModelLoader loader = new TextOrderLoader();
    settings.defaultImports.forEach(loader::withDefaultImport);
    return newCandidate(loader).withClock(clock).withSymbolPath(settings.symbolPath.toArray(
        new Path[0]));
  }
  
  /**
   * @param loader the loader of the candidate
   * @return the engine that is compared with the reference, over the store of the run
   */
  protected ProcessEngine newCandidate(final ProcessModelLoader loader) {
    return new Candidate(loader);
  }
  
  /** The candidate: a process engine that tells the comparison which timers it leaves out. */
  protected class Candidate extends ProcessEngine {
    
    protected Candidate(final ProcessModelLoader loader) {
      // the store of the run; the field of the same name of the engine is not set yet
      super(loader, EngineParity.this.store, new TimerCalculator(ZoneOffset.UTC));
    }
    
    @Override
    protected void skipped(final BPMNInstance instance, final BPMNDeadline deadline) {
      // an instance that has ended has no timers in either engine; that is compared as ever
      if (executingTimers && instance.getInstanceId().equals(candidateId) && instance.isActive()) {
        skippedByCandidate.add(new SkippedTimer(deadline.getEvent(), instance.getDeadlines()
            .stream().anyMatch(other -> other.getEvent().equals(deadline.getEvent())),
            pictureOfCandidate(instance, false)));
      }
    }
    
  }
  
  /* ======================================================================
   * The order of the flows behind a flow block
   * ====================================================================== */
  
  /** The loader of the candidate; the flows of a model it loads are in the order of the text. */
  public static class TextOrderLoader extends ProcessModelLoader {
    
    @Override
    protected void complete(final ASTWorkflowCompilationUnit ast) {
      super.complete(ast);
      orderFlows(ast);
    }
    
  }
  
  /** The loader of the reference; the flows of a model it loads are in the order of the text. */
  public static class TextOrderReferenceLoader extends de.monticore.bpmn.engine.ProcessModelLoader {
    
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
  
  /**
   * Deploys the model in both engines and compares what they answer.
   *
   * @return whether the model has been deployed; if not, both engines refused it the same way
   */
  protected boolean deploy(final String when) {
    final Outcome expected = attempt(() -> reference.deploy(source));
    final Outcome actual = attempt(() -> candidate.deploy(source));
    assertSameOutcome(expected, actual, when);
    if (expected.thrown != null) {
      assertEquals(reference.getDefinitions().findAll().size(), store.findDefinitions().size(), when
          + ": the number of stored definitions");
      return false;
    }
    final ProcessDefinition referenceDefinition = (ProcessDefinition) expected.result;
    final BPMNDefinition candidateDefinition = (BPMNDefinition) actual.result;
    assertEquals(describe(referenceDefinition), describe(candidateDefinition, candidate
        .getLimitations(candidateDefinition.getId())), when + ": the definition");
    assertEquals(describe(candidateDefinition, List.of()), describe(candidate.getDefinition(
        candidateDefinition.getId()), List.of()), when + ": the stored definition");
    assertEquals(reference.getDefinitions().findAll().size(), store.findDefinitions().size(), when
        + ": the number of stored definitions");
    
    // what the process consists of is read from the model of the reference
    final BPMNInterpreter structure = BPMNInterpreterBuilder.buildDefault(referenceDefinition
        .getProcess());
    processName = referenceDefinition.getKey();
    activities = new ArrayList<>();
    events = new ArrayList<>();
    timerEvents = new ArrayList<>();
    for (ASTFlowElement node : structure.getNodes()) {
      if (node instanceof ASTWFActivity) {
        activities.add(structure.getQualifiedName(node));
      }
      else if (node instanceof ASTWFEvent event) {
        events.add(structure.getQualifiedName(node));
        if (event.isPresentTrigger() && event.getTrigger() instanceof ASTWFEventTriggerTimer) {
          timerEvents.add(structure.getQualifiedName(node));
        }
      }
    }
    dataObjects = structure.getVariableSymbols();
    Log.getFindings().clear();
    return true;
  }
  
  protected String describe(final ProcessDefinition definition) {
    return definition.getId() + " " + definition.getKey() + " " + definition.getVersion() + " "
        + time(definition.getDeployedAt()) + " limitations " + definition.getLimitations() + System
            .lineSeparator() + definition.getSource();
  }
  
  protected String describe(final BPMNDefinition definition, final List<String> limitations) {
    return definition.getId() + " " + definition.getProcessName() + " " + definition.getVersion()
        + " " + definition.getDeployedAt() + " limitations " + limitations + System.lineSeparator()
        + definition.getSource();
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
      expected = attempt(() -> reference.start("NoSuchProcess", copy(values)));
      actual = attempt(() -> candidate.start("NoSuchProcess", copy(values)));
    }
    else if (variant == 1) {
      when = label + ", start of a version that is not deployed";
      expected = attempt(() -> reference.startVersion(processName, 7, copy(values)));
      actual = attempt(() -> candidate.startVersion(processName, 7, copy(values)));
    }
    else if (variant == 2) {
      wrongValues(random, values);
      when = label + ", start with " + values;
      expected = attempt(() -> reference.start(processName, copy(values)));
      actual = attempt(() -> candidate.start(processName, copy(values)));
    }
    else if (variant < 6) {
      when = label + ", startVersion(1, " + values + ")";
      expected = attempt(() -> reference.startVersion(processName, 1, copy(values)));
      actual = attempt(() -> candidate.startVersion(processName, 1, copy(values)));
    }
    else if (values.isEmpty() && variant < 12) {
      when = label + ", start()";
      expected = attempt(() -> reference.start(processName));
      actual = attempt(() -> candidate.start(processName));
    }
    else {
      when = label + ", start(" + values + ")";
      expected = attempt(() -> reference.start(processName, copy(values)));
      actual = attempt(() -> candidate.start(processName, copy(values)));
    }
    if (expected.thrown == null && actual.thrown == null) {
      referenceId = ((ProcessInstance) expected.result).getId();
      candidateId = ((BPMNInstance) actual.result).getInstanceId();
    }
    assertSameOutcome(expected, actual, when);
    assertEquals(reference.getInstances().findAll().size(), store.findInstances().size(), when
        + ": the number of stored instances");
    if (expected.thrown != null) {
      return false;
    }
    assertSameInstance(actual, when);
    return true;
  }
  
  /** Completes an open activity or triggers an open event, with values now and then. */
  protected void signalEnabled(final Random random, final String label) {
    final List<String> enabled = reference.getEnabledSignals(referenceId);
    if (enabled.isEmpty()) {
      // an active instance that waits for nothing would be a deadlock, which ends the instance
      signalWrongly(random, label);
      return;
    }
    final String name = spelled(enabled.get(random.nextInt(enabled.size())), random);
    final boolean activity = reference.getOpenActivities(referenceId).contains(qualified(name));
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
      expected = attempt(() -> reference.signal(referenceId, name, copy(values)));
      actual = attempt(() -> candidate.signal(candidateId, name, copy(values)));
    }
    else if (activity && values.isEmpty() && variant == 1) {
      when = label + "completeTask(" + name + ")";
      expected = attempt(() -> reference.completeTask(referenceId, name));
      actual = attempt(() -> candidate.completeTask(candidateId, name));
    }
    else if (activity) {
      when = label + "completeTask(" + name + ", " + values + ")";
      expected = attempt(() -> reference.completeTask(referenceId, name, copy(values)));
      actual = attempt(() -> candidate.completeTask(candidateId, name, copy(values)));
    }
    else if (values.isEmpty() && variant == 1) {
      when = label + "triggerEvent(" + name + ")";
      expected = attempt(() -> reference.triggerEvent(referenceId, name));
      actual = attempt(() -> candidate.triggerEvent(candidateId, name));
    }
    else {
      when = label + "triggerEvent(" + name + ", " + values + ")";
      expected = attempt(() -> reference.triggerEvent(referenceId, name, copy(values)));
      actual = attempt(() -> candidate.triggerEvent(candidateId, name, copy(values)));
    }
    assertSameOutcome(expected, actual, when);
    assertSameInstance(actual, when);
  }
  
  /** Signals something that is not enabled, that does not exist or that is no such element. */
  protected void signalWrongly(final Random random, final String label) {
    final List<String> enabled = reference.getEnabledSignals(referenceId);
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
      final Outcome expected = attempt(() -> reference.completeTask("no-such-instance", "A"));
      final Outcome actual = attempt(() -> candidate.completeTask("no-such-instance", "A"));
      assertSameOutcome(expected, actual, when);
      assertSameInstance(null, when);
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
    final Outcome expected = attempt(() -> reference.setVariables(referenceId, copy(values)));
    final Outcome actual = attempt(() -> candidate.setVariables(candidateId, copy(values)));
    assertSameOutcome(expected, actual, when);
    assertSameInstance(actual, when);
  }
  
  /** Lets time pass and has both engines execute the timers that are due. */
  protected void letTimePass(final Random random, final String label) {
    final Duration period = PERIODS.get(random.nextInt(PERIODS.size()));
    clock.now = clock.now.plus(period);
    final boolean explicit = random.nextBoolean();
    final String when = label + "after " + period + (explicit ? " executeDue(now)"
        : " executeDue()");
    final int ties = orderTies(when);
    final Map<String, Integer> retries = new HashMap<>();
    reference.getJobs().findByInstanceId(referenceId).forEach(job -> retries.put(job.getId(), job
        .getRetries()));
    final List<Job> due = reference.getJobs().findDue(clock.now).stream().filter(job -> job
        .getInstanceId().equals(referenceId) && job.isExecutable()).collect(Collectors.toList());
    skippedByCandidate.clear();
    beforeJobOfReference.clear();
    timersBeforeJobOfReference.clear();
    timersAfterJobOfReference = null;
    final Outcome expected;
    final Outcome actual;
    executingTimers = true;
    try {
      expected = attempt(() -> explicit ? reference.executeDueJobs(clock.now) : reference
          .executeDueJobs());
      actual = attempt(() -> explicit ? candidate.executeDueDeadlines(clock.now) : candidate
          .executeDueDeadlines());
    }
    finally {
      executingTimers = false;
    }
    if (!skippedByCandidate.isEmpty()) {
      assertStaleTimer(due, expected, actual, when);
      coverage.tiesInStaleCalls += ties;
      return;
    }
    coverage.tiesExecuted += ties;
    assertSameOutcome(expected, actual, when);
    if (expected.thrown == null) {
      final List<?> jobs = (List<?>) expected.result;
      final List<?> instances = (List<?>) actual.result;
      assertEquals(jobs.size(), instances.size(), when + ": the number of executed timers");
      coverage.timersExecuted += jobs.size();
      for (Object instance : instances) {
        assertEquals(candidateId, ((BPMNInstance) instance).getInstanceId(), when
            + ": the instance of an executed timer");
      }
    }
    for (Job job : reference.getJobs().findByInstanceId(referenceId)) {
      if (job.getFailure().isPresent() && job.getRetries() < retries.getOrDefault(job.getId(), 0)) {
        coverage.timersFailed++;
      }
    }
    coverage.timerCalls++;
    assertSameInstance(null, when);
  }
  
  /**
   * The one case in which the two engines execute the due timers of a call differently: the
   * candidate left out a timer of the instance, because an earlier timer of the same call had
   * disarmed its event or armed it again, and the reference went on with the job it had read at
   * the beginning of the call. Checked here, so that nothing else passes as this case:
   *
   * <ul>
   * <li>both calls returned;
   * <li>the reference held a job for that event that was due when the call began, and it was not
   * the first one of the call;
   * <li>the candidate did not have that deadline anymore when its turn came: none for the event,
   * or one with another due time or for another occurrence, judged by the job of the reference;
   * <li>up to the turn of that timer both engines showed the same of the instance: status, points
   * in time, tokens, running activities, waiting events, values, the whole log and the other
   * timers;
   * <li>when the turn of that timer came, both engines held the same for its event: nothing if
   * the event had been disarmed, and the same timer with the same new due time if it had been
   * armed again. The reference is asked right after the job before, because it takes the job of
   * the event out of its repository before it goes on with it;
   * <li>the next entry of the history of the reference is about that event: a failed step if the
   * event was not armed anymore, a failed step or the event itself if it was armed again.
   * </ul>
   *
   * <p>From there on the two instances do not correspond: the reference has an entry in its
   * history and a job that the candidate does not have, or its event occurred before its time.
   * The case is counted and the run ends.
   */
  protected void assertStaleTimer(final List<Job> due, final Outcome expected, final Outcome actual,
      final String label) {
    final SkippedTimer skipped = skippedByCandidate.get(0);
    final String event = skipped.event;
    final String when = label + ": the candidate left out the timer of '" + event
        + "', which an earlier timer of the call " + (skipped.armedAgain ? "armed again"
            : "disarmed");
    assertEquals("succeeded", describe(expected.thrown), when + ": how the call of the reference"
        + " ended");
    assertEquals("succeeded", describe(actual.thrown), when + ": how the call of the candidate"
        + " ended");
    
    final List<String> dueEvents = eventsOf(due);
    assertTrue(dueEvents.indexOf(event) > 0, when + ": the timer has to be one of those that were"
        + " due when the call began, and not the first one: " + dueEvents);
    final Job job = due.get(dueEvents.indexOf(event));
    final String sameTimer = "timer " + event + " due " + time(job.getDueAt()) + " occurrence "
        + job.getOccurrence() + " ";
    assertTrue(skipped.picture.stream().noneMatch(line -> line.startsWith(sameTimer)), when
        + ": the instance of the candidate still had the deadline that was due: "
        + skipped.picture);
    assertEquals(skipped.armedAgain, skipped.picture.stream().anyMatch(line -> line.startsWith(
        "timer " + event + " ")), when + ": whether the instance has another deadline for the"
            + " event");
    
    final List<String> before = beforeJobOfReference.get(event);
    assertTrue(before != null, when + ": the reference has to have gone on with the job; it"
        + " executed the jobs of " + beforeJobOfReference.keySet());
    // the reference has taken the job of the event out of its repository at that moment
    assertSamePicture(withoutTimer(before, event), withoutTimer(skipped.picture, event), when
        + ", up to the turn of that timer");
    // so what it held for the event is taken from the moment after the job before: nothing if
    // the event was disarmed, the timer with its new due time if it was armed again
    final List<String> heldBefore = timersBeforeJobOfReference.get(event);
    assertTrue(heldBefore != null, when + ": the reference has to have executed a job before the"
        + " one of the event; it executed the jobs of " + beforeJobOfReference.keySet());
    assertEquals(onlyTimer(heldBefore, event), onlyTimer(skipped.picture, event), when
        + ": the timer of the event as the reference held it after the job before (expected) and"
        + " as the candidate held it when the turn of the timer came");
    
    final int entries = (int) before.stream().filter(line -> line.startsWith("log ")).count();
    final List<HistoryEvent> history = reference.getHistory().findByInstanceId(referenceId);
    assertTrue(history.size() > entries, when + ": the reference wrote nothing about the timer");
    final HistoryEvent next = history.get(entries);
    final BPMNLogKind kind = logKindOf(next.getType());
    assertEquals(event, next.getElementName(), when + ": the next entry of the reference is " + kind
        + " '" + next.getElementName() + "' '" + neutral(next.getDetail()) + "'");
    if (skipped.armedAgain) {
      assertTrue(kind == BPMNLogKind.EVENT_OCCURRED || kind == BPMNLogKind.STEP_FAILED, when
          + ": the next entry of the reference is of the kind " + kind);
    }
    else {
      assertEquals(BPMNLogKind.STEP_FAILED, kind, when + ": the next entry of the reference");
    }
    
    coverage.staleTimers++;
    if (kind == BPMNLogKind.STEP_FAILED) {
      coverage.staleTimersFailed++;
    }
    else {
      coverage.staleTimersExecuted++;
    }
    if (coverage.firstStaleTimer.isEmpty()) {
      coverage.firstStaleTimer = when + "; the reference wrote " + kind + " '" + event + "'";
    }
    coverage.calls++;
    coverage.timerCalls++;
    endedAtStaleTimer = true;
    Log.getFindings().clear();
  }
  
  /** @return the lines of a picture of an instance without the one of the timer of an event */
  protected List<String> withoutTimer(final List<String> picture, final String event) {
    return picture.stream().filter(line -> !line.startsWith("timer " + event + " ")).collect(
        Collectors.toList());
  }
  
  /** @return of the lines of a picture of an instance the one of the timer of an event, if any */
  protected List<String> onlyTimer(final List<String> picture, final String event) {
    return picture.stream().filter(line -> line.startsWith("timer " + event + " ")).collect(
        Collectors.toList());
  }
  
  /**
   * Looks at the timers of the instance that are due now. For timers that are due at the same
   * point in time, the candidate has a rule: first those of the waiting events in the order in
   * which the events were armed, then those of the boundary events in the order of the model.
   * The reference has none; it executes them in the order in which its job repository holds them
   * ({@code JobRepository#findDue} promises "earliest first" and nothing else). That is the order
   * of the rule if one call armed the timers and none of their jobs has been stored again since,
   * which is checked here. In every other case the jobs of the reference are put into the order
   * of the rule before the call, so that the comparison goes on; how often is counted.
   *
   * @return how many timers of the instance are due at a point in time at which another one of
   * them is due as well
   */
  protected int orderTies(final String when) {
    final List<Job> due = reference.getJobs().findDue(clock.now).stream().filter(job -> job
        .getInstanceId().equals(referenceId) && job.isExecutable()).collect(Collectors.toList());
    coverage.maxTimersDueAtOnce = Math.max(coverage.maxTimersDueAtOnce, due.size());
    final List<String> waiting = reference.findInstance(referenceId).orElseThrow().getState()
        .getWaiting();
    final List<Job> ruled = new ArrayList<>(due);
    ruled.sort(Comparator.comparing(Job::getDueAt).thenComparingInt(job -> waiting.contains(job
        .getEventName()) ? waiting.indexOf(job.getEventName()) : Integer.MAX_VALUE)
        .thenComparingInt(job -> events.indexOf(job.getEventName())));
    final Map<Instant, List<Job>> tied = new LinkedHashMap<>();
    due.forEach(job -> tied.computeIfAbsent(job.getDueAt(), dueAt -> new ArrayList<>()).add(job));
    boolean reorder = false;
    int ties = 0;
    for (List<Job> group : tied.values()) {
      if (group.size() < 2) {
        continue;
      }
      ties += group.size();
      final List<Job> groupAsRuled = ruled.stream().filter(group::contains).collect(Collectors
          .toList());
      if (!group.equals(groupAsRuled)) {
        final boolean armedTogether = group.stream().map(job -> firstStoredByCall.get(job.getId()))
            .distinct().count() == 1 && group.stream().noneMatch(job -> storedAgain.contains(job
                .getId()));
        assertTrue(!armedTogether, when + ": one call armed the timers " + eventsOf(groupAsRuled)
            + ", so the reference has to execute them in that order, but it holds them as "
            + eventsOf(group));
        reorder = true;
      }
    }
    if (reorder) {
      ruled.forEach(job -> reference.getJobs().delete(job.getId()));
      ruled.forEach(reference.getJobs()::save);
      coverage.tiesReordered++;
      if (coverage.firstTieReordered.isEmpty()) {
        coverage.firstTieReordered = when + ": the reference held " + eventsOf(due)
            + ", the rule says " + eventsOf(ruled);
      }
    }
    return ties;
  }
  
  protected List<String> eventsOf(final List<Job> jobs) {
    return jobs.stream().map(Job::getEventName).collect(Collectors.toList());
  }
  
  /**
   * Replaces both engines by new ones over the same stores. The reference loses what it holds in
   * memory beyond its repositories: the parsed models, and the state of every instance goes
   * through its JSON form, as if it had been read from a database.
   */
  protected void restart(final String label) {
    final String when = label + "both engines replaced by new ones over the same stores";
    reference.getDefinitions().findAll().forEach(definition -> definition.setProcess(null));
    for (ProcessInstance instance : reference.getInstances().findAll()) {
      instance.setState(ProcessStateJson.fromJson(ProcessStateJson.toJson(instance.getState())),
          instance.getUpdatedAt());
    }
    reference = newReference((InMemoryProcessDefinitionRepository) reference.getDefinitions(),
        (InMemoryProcessInstanceRepository) reference.getInstances(),
        (InMemoryJobRepository) reference.getJobs(), (InMemoryHistoryLog) reference.getHistory());
    candidate = newCandidate();
    coverage.restarts++;
    final int findings = Log.getFindings().size();
    final List<String> expected = pictureOfReference();
    final List<String> expectedLogged = loggedSince(findings);
    final int between = Log.getFindings().size();
    final List<String> actual = pictureOfCandidate(candidate.findInstance(candidateId)
        .orElseThrow(), true);
    assertEquals(expectedLogged, loggedSince(between), when + ": what reading the instance logged");
    assertSamePicture(expected, actual, when);
    Log.getFindings().clear();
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
        differences.append(System.lineSeparator()).append("  reference: ").append(expectedLine)
            .append(System.lineSeparator()).append("  candidate: ").append(actualLine);
      }
    }
    assertEquals(String.join(System.lineSeparator(), expected), String.join(System.lineSeparator(),
        actual), when + ": the instances differ in" + differences + System.lineSeparator());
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
  
  /** Adds something that no engine accepts: a data object that does not exist or a wrong value. */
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
   * @return a value that fits the data object and that both engines can hold: a truth value, a
   * number or a text; for a collection a list of texts; for a class of a class diagram a map of
   * its attributes, which the reference stores as JSON and the candidate refers to. {@code null}
   * if no such value is known for the type.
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
   * Takes out of a value what only comes from the JSON form in which the reference stores maps and
   * lists: the classes of the maps and lists and the classes of the numbers in them. A whole
   * number becomes a {@code Long}, every other number a {@code Double}; the content stays. A value
   * that is no map and no list is left as it is, with its class.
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
   * and the same errors, and to leave the same in the log. The two engines have exception classes
   * of their own with the same names.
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
    if (thrown instanceof de.monticore.bpmn.engine.ProcessExecutionException failure) {
      text.append(System.lineSeparator()).append("errors ").append(neutral(failure.getErrors()));
    }
    else if (thrown instanceof ProcessExecutionException failure) {
      text.append(System.lineSeparator()).append("errors ").append(neutral(failure.getErrors()));
    }
    else if (thrown instanceof de.monticore.bpmn.engine.ProcessDeploymentException failure) {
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
    if (referenceId != null) {
      result = result.replace(referenceId, PLACEHOLDER);
    }
    if (candidateId != null) {
      result = result.replace(candidateId, PLACEHOLDER);
    }
    return result;
  }
  
  protected List<String> neutral(final List<String> texts) {
    return texts.stream().map(this::neutral).collect(Collectors.toList());
  }
  
  /** @return a point in time of the reference the way the candidate keeps it */
  protected String time(final Instant instant) {
    return String.valueOf(StateTime.of(instant));
  }
  
  /** @return the kind of log entry of the candidate that an entry of the history stands for */
  protected BPMNLogKind logKindOf(final HistoryEvent.Type type) {
    return type == HistoryEvent.Type.EVENT_THROWN ? BPMNLogKind.EVENT_OCCURRED : BPMNLogKind
        .valueOf(type.name());
  }
  
  /**
   * Compares everything an application can see of the instance of the run in the two engines.
   *
   * @param returned what the call on the candidate returned, {@code null} if it returned no
   * instance; an instance that a call returns has to be the one that is stored
   */
  protected void assertSameInstance(final Outcome returned, final String when) {
    if (referenceId == null) {
      return;
    }
    final int findings = Log.getFindings().size();
    final List<String> expected = pictureOfReference();
    final List<String> expectedLogged = loggedSince(findings);
    final int between = Log.getFindings().size();
    final BPMNInstance stored = candidate.findInstance(candidateId).orElseThrow();
    final List<String> actual = pictureOfCandidate(stored, true);
    assertEquals(expectedLogged, loggedSince(between), when + ": what reading the instance logged");
    assertSamePicture(expected, actual, when);
    if (returned != null && returned.thrown == null) {
      assertSamePicture(pictureOfCandidate(stored, false), pictureOfCandidate(
          (BPMNInstance) returned.result, false), when
              + ": the stored instance (as reference) and the instance the call returned");
    }
    record(stored);
    Log.getFindings().clear();
  }
  
  protected void record(final BPMNInstance instance) {
    final PersistentProcessState state = reference.findInstance(referenceId).orElseThrow()
        .getState();
    coverage.maxTokens = Math.max(coverage.maxTokens, state.getTokens().size());
    coverage.maxRunning = Math.max(coverage.maxRunning, state.getRunning().size());
    coverage.maxWaiting = Math.max(coverage.maxWaiting, state.getWaiting().size());
    state.getIterations().values().forEach(iterations -> coverage.maxIterations = Math.max(
        coverage.maxIterations, iterations));
    coverage.maxTimers = Math.max(coverage.maxTimers, reference.getJobs().findByInstanceId(
        referenceId).size());
    state.getVariables().values().forEach(value -> coverage.valueKinds.merge(value.getKind().name(),
        1, Integer::sum));
    final List<HistoryEvent> history = reference.getHistory().findByInstanceId(referenceId);
    for (int i = countedHistory; i < history.size(); i++) {
      coverage.logKinds.merge(logKindOf(history.get(i).getType()).name(), 1, Integer::sum);
      countCodes(history.get(i).getDetail());
    }
    countedHistory = history.size();
    
    // which jobs the reference holds now, and since which call
    callsOfTheRun++;
    final Map<String, Job> jobs = new HashMap<>();
    for (Job job : reference.getJobs().findByInstanceId(referenceId)) {
      jobs.put(job.getId(), job);
      if (!knownJobs.containsKey(job.getId())) {
        firstStoredByCall.put(job.getId(), callsOfTheRun);
      }
      else if (knownJobs.get(job.getId()) != job) {
        storedAgain.add(job.getId());
      }
    }
    firstStoredByCall.keySet().retainAll(jobs.keySet());
    storedAgain.retainAll(jobs.keySet());
    knownJobs.clear();
    knownJobs.putAll(jobs);
  }
  
  /** @return what an application sees of the instance in the reference, one line per fact */
  protected List<String> pictureOfReference() {
    return pictureOfReference(true);
  }
  
  /**
   * @param queries whether the lines that are answered by the engine, not read from its
   * repositories, are included
   * @return what an application sees of the instance in the reference, one line per fact
   */
  protected List<String> pictureOfReference(final boolean queries) {
    final ProcessInstance instance = reference.findInstance(referenceId).orElseThrow();
    final PersistentProcessState state = instance.getState();
    final List<String> lines = new ArrayList<>();
    lines.add("definition " + instance.getDefinitionId());
    lines.add("status " + instance.getStatus());
    lines.add("failure " + instance.getFailure().map(this::neutral));
    lines.add("created " + time(instance.getCreatedAt()));
    lines.add("updated " + time(instance.getUpdatedAt()));
    if (queries) {
      lines.add("signals " + reference.getEnabledSignals(referenceId));
      lines.add("activities " + reference.getOpenActivities(referenceId));
      lines.add("events " + reference.getOpenEvents(referenceId));
    }
    lines.add("tokens " + state.getTokens());
    lines.add("running " + state.getRunning().stream().map(name -> name + "(" + state
        .getIterations().getOrDefault(name, 0) + ")").collect(Collectors.toList()));
    lines.add("waiting " + state.getWaiting());
    lines.add("occurred " + state.getThrown());
    
    final Map<String, String> values = new TreeMap<>();
    final Map<String, String> kinds = new TreeMap<>();
    state.getVariables().forEach((name, value) -> {
      values.put(name, typed(plain(value.toJavaObject())));
      kinds.put(name, value.getKind() == PersistentValue.Kind.JSON ? "OBJECT" : value.getKind()
          .name());
    });
    lines.add("values " + values);
    lines.add("kinds " + kinds);
    if (queries) {
      final Map<String, String> variables = new TreeMap<>();
      reference.getVariables(referenceId).forEach((name, value) -> variables.put(name, typed(plain(
          value))));
      lines.add("variables " + variables);
      // the candidate gives the values in the order of their names
      lines.add("order of the variables " + new ArrayList<>(variables.keySet()));
    }
    
    int number = 0;
    for (HistoryEvent event : reference.getHistory().findByInstanceId(referenceId)) {
      lines.add("log " + ++number + " " + logKindOf(event.getType()) + " '" + event.getElementName()
          + "' '" + neutral(event.getDetail()) + "' " + time(event.getOccurredAt()));
    }
    lines.addAll(timersOfReference());
    return lines;
  }
  
  /** @return the timers of the instance as the reference holds them, one line per timer */
  protected List<String> timersOfReference() {
    final List<Job> jobs = new ArrayList<>(reference.getJobs().findByInstanceId(referenceId));
    jobs.sort(Comparator.comparing(Job::getEventName));
    final List<String> lines = new ArrayList<>();
    for (Job job : jobs) {
      lines.add("timer " + job.getEventName() + " due " + time(job.getDueAt()) + " occurrence "
          + job.getOccurrence() + " retries " + job.getRetries() + " failure " + job.getFailure()
              .map(this::neutral));
    }
    return lines;
  }
  
  /**
   * @param instance the instance as the candidate stores or returns it
   * @param queries whether the lines that are answered by the engine, not read from the instance,
   * are included
   * @return what an application sees of the instance in the candidate, one line per fact, in the
   * form of {@link #pictureOfReference()}
   */
  protected List<String> pictureOfCandidate(final BPMNInstance instance, final boolean queries) {
    final List<String> lines = new ArrayList<>();
    lines.add("definition " + instance.getDefinition().getId());
    lines.add("status " + instance.getStatus());
    lines.add("failure " + instance.getFailure().map(this::neutral));
    lines.add("created " + instance.getCreatedAt());
    lines.add("updated " + instance.getUpdatedAt());
    if (queries) {
      lines.add("signals " + candidate.getEnabledSignals(candidateId));
      lines.add("activities " + candidate.getOpenActivities(candidateId));
      lines.add("events " + candidate.getOpenEvents(candidateId));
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
      final List<String> parts = new ArrayList<>();
      value.getBooleanVal().ifPresent(part -> parts.add("BOOLEAN"));
      value.getIntVal().ifPresent(part -> parts.add("INT"));
      value.getDoubleVal().ifPresent(part -> parts.add("DOUBLE"));
      value.getStringVal().ifPresent(part -> parts.add("STRING"));
      value.getObjectVal().ifPresent(part -> parts.add("OBJECT"));
      assertTrue(parts.size() <= 1, "the value of '" + value.getName() + "' has the parts "
          + parts);
      assertTrue(values.put(value.getName(), typed(plain(ProcessStateMapper.toJavaObject(value))))
          == null, "the instance has two values for '" + value.getName() + "'");
      kinds.put(value.getName(), parts.isEmpty() ? "NULL" : parts.get(0));
    }
    lines.add("values " + values);
    lines.add("kinds " + kinds);
    if (queries) {
      final Map<String, Object> answered = candidate.getVariables(candidateId);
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
