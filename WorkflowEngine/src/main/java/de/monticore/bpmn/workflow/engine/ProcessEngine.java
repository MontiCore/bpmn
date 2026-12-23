/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerTimer;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.bpmn.workflow.interpreter.ProcessFrame;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreterBuilder;
import de.monticore.bpmn.workflow.interpreter.ProcessTraceEntry;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A workflow engine for the Workflow language, embedded as a library into an application. It
 * executes the instances of the deployed processes with the {@link ProcessInterpreter} and keeps
 * their state as objects of the class diagram {@code BPMNState}.
 *
 * <p>The engine itself holds no state between two calls: everything it needs is in the
 * {@link BPMNStateStore}. A call loads the instance, builds its frame from the stored state,
 * performs a step and stores the new state again. That is what makes the state durable: the engine
 * can be replaced by a new one over the same store at any point and the instances continue where
 * they were. What the engine keeps in memory is the interpreter of every deployed version, which
 * it builds once and uses for all instances of that version.
 *
 * <pre>
 * ProcessEngine engine = new ProcessEngine();
 * BPMNDefinition definition = engine.deploy(source); // version 1
 * BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
 * instance = engine.completeTask(instance.getInstanceId(), "Check");
 * instance = engine.triggerEvent(instance.getInstanceId(), "PaymentReceived");
 * engine.executeDueDeadlines(); // timers that elapsed
 * </pre>
 *
 * <p>A call is atomic. If it cannot be performed, e.g., because a condition cannot be evaluated,
 * the engine throws a {@link ProcessExecutionException} and the instance stays as it was; only its
 * log gets an entry of the kind {@link BPMNLogKind#STEP_FAILED}. That holds for the tasks as well
 * that the engine performs on its own within the call, cf.
 * {@link #withTaskHandler(String, String, TaskHandler)}.
 *
 * <p>The value of a data object is a truth value, a number, a text or an object of the
 * application. An object is not copied, the instance refers to it; the process reads its
 * attributes when it evaluates a condition.
 *
 * <p>The engine may be called from several threads. It performs one call at a time, because the
 * language infrastructure it builds on keeps its state in static fields.
 */
public class ProcessEngine {
  
  /** How often the engine tries to execute a deadline before it gives up. */
  public static final int DEFAULT_RETRIES = 3;
  
  /** How many tasks the engine completes on its own within one call before the call fails. */
  public static final int MAX_AUTOMATIC_COMPLETIONS = 1000;
  
  /** MontiCore keeps the symbol table and the log in static fields; they are used one at a time. */
  protected static final Object MONTICORE = new Object();
  
  /**
   * The instances that a call advances right now, whichever engine performs the call. It belongs
   * to the lock {@link #MONTICORE}: it is read and written only by the thread that holds the lock,
   * so it holds something only while that thread is inside a call, e.g., in a task handler.
   */
  protected static final Set<String> ADVANCING = new HashSet<>();
  
  protected final ProcessModelLoader loader;
  
  protected final BPMNStateStore store;
  
  protected final TimerCalculator timers;
  
  /** What has been built from the model of a version, by the id of its definition. */
  protected final Map<String, DeployedProcess> deployed = new ConcurrentHashMap<>();
  
  /** The task handlers by the name of the process and the name of the activity. */
  protected final Map<String, Map<String, TaskHandler>> handlers = new ConcurrentHashMap<>();
  
  protected Clock clock = Clock.systemUTC();
  
  public ProcessEngine() {
    this(new InMemoryBPMNStateStore());
  }
  
  public ProcessEngine(final BPMNStateStore store) {
    this(new ProcessModelLoader(), store, new TimerCalculator());
  }
  
  public ProcessEngine(final ProcessModelLoader loader, final BPMNStateStore store,
      final TimerCalculator timers) {
    this.loader = Objects.requireNonNull(loader);
    this.store = Objects.requireNonNull(store);
    this.timers = Objects.requireNonNull(timers);
  }
  
  /** Where symbol files of imported models are looked up. */
  public ProcessEngine withSymbolPath(final Path... paths) {
    loader.withSymbolPath(paths);
    return this;
  }
  
  /**
   * Replaces the clock, e.g., to test timers without waiting. What the clock says enters the state
   * in UTC and cut to microseconds, whatever its zone and its precision are, cf. {@link StateTime}.
   */
  public ProcessEngine withClock(final Clock clock) {
    this.clock = Objects.requireNonNull(clock);
    return this;
  }
  
  /**
   * Lets the engine perform a task on its own. Whenever a call leaves the activity open, the
   * engine executes the handler and completes the activity with the values the handler set, and
   * goes on like that until no open activity has a handler anymore. All of it belongs to the call
   * that reached the activity: if a handler fails, the call fails as a whole. A call completes at
   * most {@link #MAX_AUTOMATIC_COMPLETIONS} activities this way.
   *
   * <p>The handler holds for all versions of the process. An activity that is open already when
   * the handler is registered is performed with the next call for its instance.
   *
   * @param processName the name of the process
   * @param activityName the name of the activity in the model; for an activity inside a
   * sub-process its qualified name, e.g., {@code Shipping.Pack}, or its plain name if no other
   * activity or event of the process has it
   * @param handler what the application does for the activity
   * @return this engine
   */
  public ProcessEngine withTaskHandler(final String processName, final String activityName,
      final TaskHandler handler) {
    Objects.requireNonNull(activityName);
    Objects.requireNonNull(handler);
    handlers.computeIfAbsent(processName, name -> new ConcurrentHashMap<>()).put(activityName,
        handler);
    return this;
  }
  
  public BPMNStateStore getStore() { return store; }
  
  /* ======================================================================
   * Deployment and versioning
   * ====================================================================== */
  
  /**
   * Deploys a process model. Every deployment of the same process gets the next version; instances
   * that are already running keep the version they were started with.
   *
   * @param source the source of the process model
   * @return the deployed version
   * @throws ProcessDeploymentException if the model cannot be parsed or violates a context
   * condition; nothing is deployed then
   */
  public BPMNDefinition deploy(final String source) {
    return guarded(() -> {
      final int findings = Log.getFindings().size();
      final Optional<ASTWorkflowCompilationUnit> ast;
      try {
        ast = loader.load(source);
      }
      catch (RuntimeException e) {
        // the front end gives up on some models instead of reporting what is wrong with them
        throw new ProcessDeploymentException("The process model could not be deployed: " + e,
            errorsSince(findings));
      }
      final List<String> errors = errorsSince(findings);
      if (ast.isEmpty() || !errors.isEmpty()) {
        throw new ProcessDeploymentException("The process model could not be deployed.", errors);
      }
      final ASTWFProcess process = ast.get().getWFProcess();
      final String processName = process.getName();
      final int version = store.findLatestDefinition(processName).map(latest -> latest.getVersion()
          + 1).orElse(1);
      final BPMNDefinition definition = new BPMNDefinition(processName, version, source, now());
      final DeployedProcess built;
      try {
        built = new DeployedProcess(process);
      }
      catch (RuntimeException e) {
        throw new ProcessDeploymentException("The process model could not be deployed: " + e,
            errorsSince(findings));
      }
      if (!built.getMapper().getNameClashes().isEmpty()) {
        // the state of an instance could not tell the elements apart that share a name
        throw new ProcessDeploymentException("The process model could not be deployed.", built
            .getMapper().getNameClashes());
      }
      built.getLimitations().forEach(Log::warn);
      store.saveDefinition(definition);
      deployed.put(definition.getId(), built);
      return definition;
    });
  }
  
  public BPMNDefinition deployFile(final Path file) {
    try {
      return deploy(Files.readString(file));
    }
    catch (IOException e) {
      throw new IllegalArgumentException("The file '" + file + "' could not be read.", e);
    }
  }
  
  /**
   * @param definitionId the id of a deployed version, e.g., {@code Order:2}
   * @return the deployed version
   * @throws IllegalArgumentException if there is no such version
   */
  public BPMNDefinition getDefinition(final String definitionId) {
    final int separator = definitionId == null ? -1 : definitionId.lastIndexOf(':');
    Optional<BPMNDefinition> definition = Optional.empty();
    if (separator > 0) {
      try {
        definition = store.findDefinition(definitionId.substring(0, separator), Integer.parseInt(
            definitionId.substring(separator + 1)));
      }
      catch (NumberFormatException e) {
        // no id of a version
      }
    }
    return definition.orElseThrow(() -> new IllegalArgumentException("Unknown process definition '"
        + definitionId + "'."));
  }
  
  /**
   * @param definitionId the id of a deployed version, e.g., {@code Order:2}
   * @return the constructs of the model that the engine does not execute as BPMN defines them, one
   * message per construct; empty if the process is executed as modelled
   */
  public List<String> getLimitations(final String definitionId) {
    return guarded(() -> deployedProcess(getDefinition(definitionId)).getLimitations());
  }
  
  /**
   * @param definitionId the id of a deployed version, e.g., {@code Order:2}
   * @return the model of that version; it is parsed again from its source if it is not in memory,
   * e.g., after a restart
   */
  public ASTWFProcess getProcess(final String definitionId) {
    return guarded(() -> deployedProcess(getDefinition(definitionId)).getProcess());
  }
  
  /* ======================================================================
   * Instances
   * ====================================================================== */
  
  public BPMNInstance start(final String processName) {
    return start(processName, Map.of());
  }
  
  /**
   * Starts an instance of the latest version of a process.
   *
   * @param processName the name of the process
   * @param variables the initial values of the data objects
   * @return the new instance
   * @throws ProcessExecutionException if the instance cannot be started; no instance exists then
   */
  public BPMNInstance start(final String processName, final Map<String, Object> variables) {
    return guarded(() -> {
      final BPMNDefinition definition = store.findLatestDefinition(processName).orElseThrow(
          () -> new IllegalArgumentException("No process '" + processName
              + "' has been deployed."));
      return startInstance(definition, variables);
    });
  }
  
  /** Starts an instance of one specific version, cf. {@link #start(String, Map)}. */
  public BPMNInstance startVersion(final String processName, final int version,
      final Map<String, Object> variables) {
    return guarded(() -> {
      final BPMNDefinition definition = store.findDefinition(processName, version).orElseThrow(
          () -> new IllegalArgumentException("Version " + version + " of '" + processName
              + "' has not been deployed."));
      return startInstance(definition, variables);
    });
  }
  
  protected BPMNInstance startInstance(final BPMNDefinition definition,
      final Map<String, Object> variables) {
    final DeployedProcess process = deployedProcess(definition);
    final ProcessInterpreter interpreter = process.getInterpreter();
    final BPMNInstance instance = new BPMNInstance(UUID.randomUUID().toString(), definition,
        BPMNStatus.ACTIVE, now());
    final String message = "The process '" + definition.getProcessModelName()
        + "' could not be started.";
    
    final int findings = Log.getFindings().size();
    final ProcessFrame frame = interpreter.newInstance();
    // a value that does not fit is a mistake of the caller, who gets the exception as it is
    variables.forEach((name, value) -> process.getMapper().setVariable(frame, name, value));
    final List<String> errors;
    try {
      interpreter.start(frame);
      final List<ProcessTraceEntry> trace = new ArrayList<>(interpreter.getTrace(frame));
      performTasks(process, instance, frame, trace, findings);
      errors = errorsSince(findings);
      if (errors.isEmpty()) {
        append(instance, BPMNLogKind.INSTANCE_STARTED, "", "");
        finish(process, instance, frame, trace);
      }
    }
    catch (RuntimeException e) {
      throw new ProcessExecutionException(message, e);
    }
    if (!errors.isEmpty()) {
      throw new ProcessExecutionException(message, errors);
    }
    return instance;
  }
  
  /**
   * Signals that a user or a system finished an activity of an instance.
   *
   * @param instanceId the instance
   * @param activityName the name of the activity in the model
   * @return the instance after the call
   * @throws ProcessExecutionException if the call cannot be performed; the instance is unchanged
   */
  public BPMNInstance completeTask(final String instanceId, final String activityName) {
    return completeTask(instanceId, activityName, Map.of());
  }
  
  /**
   * Signals that a user or a system finished an activity of an instance and hands over its result.
   *
   * @param instanceId the instance
   * @param activityName the name of the activity in the model
   * @param variables the values the activity produced, by the name of the data object
   * @return the instance after the call
   * @throws ProcessExecutionException if the call cannot be performed; the instance is unchanged
   */
  public BPMNInstance completeTask(final String instanceId, final String activityName,
      final Map<String, Object> variables) {
    return advance(instanceId, activityName, variables, mapper -> {
      final ASTWFActivity activity = mapper.findActivity(activityName).orElseThrow(
          () -> new IllegalArgumentException("The process has no activity '" + activityName
              + "'."));
      return (interpreter, frame) -> interpreter.complete(frame, activity);
    }, instance -> {
    });
  }
  
  /**
   * Signals that an event of an instance occurred, e.g., that a message arrived.
   *
   * @param instanceId the instance
   * @param eventName the name of the event in the model
   * @return the instance after the call
   * @throws ProcessExecutionException if the call cannot be performed; the instance is unchanged
   */
  public BPMNInstance triggerEvent(final String instanceId, final String eventName) {
    return triggerEvent(instanceId, eventName, Map.of());
  }
  
  /**
   * Signals that an event of an instance occurred and hands over the data that came with it.
   *
   * @param instanceId the instance
   * @param eventName the name of the event in the model
   * @param variables the values that came with the event, by the name of the data object
   * @return the instance after the call
   * @throws ProcessExecutionException if the call cannot be performed; the instance is unchanged
   */
  public BPMNInstance triggerEvent(final String instanceId, final String eventName,
      final Map<String, Object> variables) {
    return advance(instanceId, eventName, variables, mapper -> occurrenceOf(mapper, eventName),
        instance -> {
        });
  }
  
  /** @return the step that lets the event of that name occur */
  protected Signal occurrenceOf(final ProcessStateMapper mapper, final String eventName) {
    final ASTWFEvent event = mapper.findEvent(eventName).orElseThrow(
        () -> new IllegalArgumentException("The process has no event '" + eventName + "'."));
    return (interpreter, frame) -> interpreter.occur(frame, event);
  }
  
  /**
   * Signals an activity or an event by its name: completes the activity of that name, or triggers
   * the event of that name if the process has no such activity.
   *
   * @param instanceId the instance
   * @param name the name of an activity or of an event in the model
   * @param variables the values that come with the signal, by the name of the data object
   * @return the instance after the call
   */
  public BPMNInstance signal(final String instanceId, final String name,
      final Map<String, Object> variables) {
    return advance(instanceId, name, variables, mapper -> {
      final Optional<ASTWFActivity> activity = mapper.findActivity(name);
      if (activity.isPresent()) {
        return (interpreter, frame) -> interpreter.complete(frame, activity.get());
      }
      final ASTWFEvent event = mapper.findEvent(name).orElseThrow(
          () -> new IllegalArgumentException("The process has neither an activity nor an event '"
              + name + "'."));
      return (interpreter, frame) -> interpreter.occur(frame, event);
    }, instance -> {
    });
  }
  
  /**
   * Changes the values of data objects of an instance without signalling anything.
   *
   * @param instanceId the instance
   * @param variables the new values, by the name of the data object
   * @return the instance after the call
   */
  public BPMNInstance setVariables(final String instanceId, final Map<String, Object> variables) {
    return advance(instanceId, "", variables, mapper -> (interpreter, frame) -> {
    }, instance -> {
    });
  }
  
  public Optional<BPMNInstance> findInstance(final String instanceId) {
    return store.findInstance(instanceId);
  }
  
  /**
   * @return the current values of the data objects of an instance that count as assigned, by
   * their names and in the order of their names. An object of the application is given as it is,
   * not as a copy; a data object that holds nothing has the value {@code null}.
   */
  public Map<String, Object> getVariables(final String instanceId) {
    final BPMNInstance instance = requireInstance(instanceId);
    // a store need not keep the order of the values, so the order comes from the names
    final Map<String, Object> values = new TreeMap<>();
    instance.getValues().forEach(value -> values.put(value.getName(), ProcessStateMapper
        .toJavaObject(value)));
    return values;
  }
  
  /**
   * @return what the environment may signal next for this instance: the activities that wait for
   * their completion, the events that wait for their trigger and the boundary events of the
   * running activities
   */
  public List<String> getEnabledSignals(final String instanceId) {
    return enabledSignals(instanceId, element -> true);
  }
  
  /** @return the activities of an instance that wait for {@link #completeTask} */
  public List<String> getOpenActivities(final String instanceId) {
    return enabledSignals(instanceId, element -> element instanceof ASTWFActivity);
  }
  
  /** @return the events of an instance that may be triggered with {@link #triggerEvent} */
  public List<String> getOpenEvents(final String instanceId) {
    return enabledSignals(instanceId, element -> element instanceof ASTWFEvent);
  }
  
  protected List<String> enabledSignals(final String instanceId,
      final Predicate<ASTFlowElement> filter) {
    return guarded(() -> {
      final BPMNInstance instance = requireInstance(instanceId);
      if (!instance.isActive()) {
        return List.<String> of();
      }
      final DeployedProcess process = deployedProcess(instance.getDefinition());
      final ProcessFrame frame;
      try {
        frame = process.getMapper().restoreControlFlow(instance);
      }
      catch (RuntimeException e) {
        // a query stores nothing, so it leaves no entry in the log of the instance
        throw new ProcessExecutionException("The instance '" + instanceId + "' could not be read.",
            e);
      }
      return process.getInterpreter().getEnabledSignals(frame).stream().filter(filter).map(process
          .getMapper()::nameOf).collect(Collectors.toList());
    });
  }
  
  /* ======================================================================
   * Deadlines
   * ====================================================================== */
  
  /** Triggers every timer event that is due now, cf. {@link #executeDueDeadlines(Instant)}. */
  public List<BPMNInstance> executeDueDeadlines() {
    return executeDueDeadlines(clock.instant());
  }
  
  /**
   * Triggers every timer event that is due. Call this from a timer thread, a cron job or a message
   * queue; the engine does not start threads on its own.
   *
   * <p>A deadline that cannot be executed does not stop the others. It is kept with one retry less
   * and the reason, and tried again with the next call until its retries are used up, cf.
   * {@link BPMNDeadline}.
   *
   * <p>The deadlines are executed in an order that only depends on what is stored, not on the order
   * in which the store returns it: by their due date; deadlines that are due at the same time by
   * their instance, the one that was started first comes first (instances that were started at the
   * same time by their id); inside an instance first those of the events that wait for their
   * trigger, in the order in which the events were armed, i.e., by the number of the token of the
   * kind {@link BPMNTokenKind#EVENT} that waits for the event; then those of the boundary events,
   * which no token waits for, in the order in which the model declares the events. That is the
   * order in which a call arms the timers of an instance.
   *
   * <p>The call considers the deadlines that are due when it begins. Executing one of them can
   * disarm the event of another one, e.g., an interrupting boundary timer cancels the activity of
   * a second boundary timer, and the flow can arm that event again. So a deadline is executed only
   * if its instance, as it is stored when the turn of the deadline comes, is still active and still
   * has that very deadline: for the same event, due at the same point in time, for the same
   * occurrence. Otherwise it is skipped: the event does not occur, nothing is written to the log,
   * no retry is taken, and the instance is not in the result for it. A deadline that is armed
   * during the call waits for the next call, even if it is due already. A deadline is recognised
   * by these three attributes and by nothing else: a timer that is armed again with the due time
   * and the occurrence it had, e.g., a timer for a fixed date that has passed or the first
   * occurrence of a repeating timer with a start date, has the deadline that was due when the call
   * began, and that deadline is executed.
   *
   * @param now the point in time to execute for; it is cut to the precision of the state, cf.
   * {@link StateTime}
   * @return one entry per deadline that was executed, in the order of execution: the instance
   * after its timer event occurred
   */
  public List<BPMNInstance> executeDueDeadlines(final Instant now) {
    return guarded(() -> {
      final List<BPMNInstance> executed = new ArrayList<>();
      for (DueDeadline due : dueDeadlines(StateTime.of(now))) {
        final String instanceId = due.getInstanceId();
        if (!due.getDeadline().isExecutable()) {
          continue; // failed too often, kept for inspection
        }
        final Optional<BPMNInstance> instance = store.findInstance(instanceId);
        if (instance.isEmpty()) {
          continue;
        }
        if (!instance.get().isActive()) {
          // the instance has ended, the deadline is stale
          skipped(instance.get(), due.getDeadline());
          if (removeDeadline(instance.get(), due.getDeadline().getEvent())) {
            store.saveInstance(instance.get());
          }
          continue;
        }
        // an earlier deadline of this call may have disarmed the event or armed it again
        final Optional<BPMNDeadline> current = sameDeadline(instance.get(), due.getDeadline());
        if (current.isEmpty()) {
          skipped(instance.get(), due.getDeadline());
          continue;
        }
        final BPMNDeadline deadline = current.get();
        if (!deadline.isExecutable()) {
          continue;
        }
        try {
          // a deadline is executed once; a timer that occurs repeatedly gets one for its next
          // occurrence
          final Optional<BPMNDeadline> next = nextOccurrence(instance.get(), deadline);
          executed.add(advance(instanceId, deadline.getEvent(), Map.of(), mapper -> occurrenceOf(
              mapper, deadline.getEvent()), working -> {
                removeDeadline(working, deadline.getEvent());
                next.ifPresent(working.getDeadlines()::add);
              }));
        }
        catch (RuntimeException e) {
          keepAfterFailure(instanceId, deadline, e.getMessage());
        }
      }
      return executed;
    });
  }
  
  /**
   * @param now a point in time of the state
   * @return the deadlines of all instances that are due, in the order in which they are executed,
   * cf. {@link #executeDueDeadlines(Instant)}. The order is defined by the content of the rows;
   * neither the order of the instances nor the order of the deadlines and the tokens of an
   * instance as the store returns them has an influence.
   */
  protected List<DueDeadline> dueDeadlines(final LocalDateTime now) {
    final List<DueDeadline> due = new ArrayList<>();
    for (BPMNInstance instance : store.findInstances()) {
      for (BPMNDeadline deadline : instance.getDeadlines()) {
        if (deadline.isDue(now)) {
          due.add(new DueDeadline(instance, deadline, () -> positionInModel(instance, deadline
              .getEvent())));
        }
      }
    }
    due.sort(Comparator.comparing((final DueDeadline entry) -> entry.getDeadline().getDueAt())
        .thenComparing(DueDeadline::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(DueDeadline::getInstanceId).thenComparingInt(DueDeadline::getArmed)
        .thenComparingInt(DueDeadline::getPosition).thenComparing(entry -> entry.getDeadline()
            .getEvent()));
    return due;
  }
  
  /**
   * @return the position of an event among the nodes of the process of an instance, in the order
   * of the model; {@link Integer#MAX_VALUE} for an event that the process does not have
   */
  protected int positionInModel(final BPMNInstance instance, final String event) {
    final DeployedProcess process;
    try {
      process = deployedProcess(instance.getDefinition());
    }
    catch (RuntimeException e) {
      // the model of the instance cannot be built; executing the deadline fails for that reason
      // and records it with the deadline, and the other deadlines are executed nevertheless
      return Integer.MAX_VALUE;
    }
    final int position = process.getMapper().findEvent(event).map(process.getInterpreter()
        .getNodes()::indexOf).orElse(-1);
    return position < 0 ? Integer.MAX_VALUE : position;
  }
  
  /** A deadline that is due, with what decides when it is executed among the others. */
  protected static class DueDeadline {
    
    protected final String instanceId;
    
    /** When the instance of the deadline has been started. */
    protected final LocalDateTime createdAt;
    
    protected final BPMNDeadline deadline;
    
    /**
     * The number of the token that waits for the event of the deadline, i.e., the position of the
     * event among the waiting events of the instance in the order in which they were armed;
     * {@link Integer#MAX_VALUE} if no token waits for it, as for a boundary event.
     */
    protected final int armed;
    
    /** Finds the position of the event in the model; asked only if nothing else decides. */
    protected final IntSupplier positionInModel;
    
    /** The position of the event in the model once it has been asked for, -1 before. */
    protected int position = -1;
    
    protected DueDeadline(final BPMNInstance instance, final BPMNDeadline deadline,
        final IntSupplier positionInModel) {
      this.instanceId = instance.getInstanceId();
      this.createdAt = instance.getCreatedAt();
      this.deadline = deadline;
      this.armed = instance.getTokens().stream().filter(token -> token.getKind()
          == BPMNTokenKind.EVENT && token.getElement().equals(deadline.getEvent())).mapToInt(
              BPMNToken::getNumber).min().orElse(Integer.MAX_VALUE);
      this.positionInModel = positionInModel;
    }
    
    protected String getInstanceId() { return instanceId; }
    
    protected LocalDateTime getCreatedAt() { return createdAt; }
    
    protected BPMNDeadline getDeadline() { return deadline; }
    
    protected int getArmed() { return armed; }
    
    /**
     * @return the position of the event of the deadline in the model. It only decides between
     * deadlines of one instance that are due at the same time and whose events no token waits
     * for, so the model is not looked at before that happens.
     */
    protected int getPosition() {
      if (position < 0) {
        position = positionInModel.getAsInt();
      }
      return position;
    }
    
  }
  
  /**
   * @param instance an instance as it is stored now
   * @param deadline a deadline as it was stored when the call began
   * @return the deadline of the instance that is that very deadline: for the same event, due at
   * the same point in time and for the same occurrence; empty if the instance does not have it
   * anymore, i.e., the event has been disarmed or armed again since
   */
  protected Optional<BPMNDeadline> sameDeadline(final BPMNInstance instance,
      final BPMNDeadline deadline) {
    return instance.getDeadlines().stream().filter(candidate -> candidate.getEvent().equals(deadline
        .getEvent()) && Objects.equals(candidate.getDueAt(), deadline.getDueAt()) && candidate
            .getOccurrence() == deadline.getOccurrence()).findFirst();
  }
  
  /**
   * Is called for every deadline that was due when a call of
   * {@link #executeDueDeadlines(Instant)} began and that the call does not execute, because the
   * instance has ended meanwhile or does not have that deadline anymore. Nothing has to be done
   * for such a deadline; a subclass can observe it here.
   *
   * @param instance the instance as it has been loaded for the deadline
   * @param deadline the deadline as it was stored when the call began
   */
  protected void skipped(final BPMNInstance instance, final BPMNDeadline deadline) {
    // nothing to do
  }
  
  /** @return whether the instance had a deadline for the event */
  protected boolean removeDeadline(final BPMNInstance instance, final String event) {
    return instance.getDeadlines().removeIf(deadline -> deadline.getEvent().equals(event));
  }
  
  /** @return the deadline for the next occurrence of a repeating timer, empty for other timers */
  protected Optional<BPMNDeadline> nextOccurrence(final BPMNInstance instance,
      final BPMNDeadline deadline) {
    final Optional<ASTWFEventTriggerTimer> timer = deployedProcess(instance.getDefinition())
        .getMapper().findEvent(deadline.getEvent()).flatMap(this::timerOf);
    if (timer.isEmpty() || !timers.isRepeating(timer.get().getCondition())) {
      return Optional.empty();
    }
    return timers.nextOccurrence(timer.get().getCondition(), StateTime.toInstant(deadline
        .getDueAt()), deadline.getOccurrence()).map(dueAt -> new BPMNDeadline(deadline.getEvent(),
            StateTime.of(dueAt), deadline.getOccurrence() + 1, DEFAULT_RETRIES, Optional.empty()));
  }
  
  /**
   * Stores a deadline whose execution failed again: with one retry less and the reason. This is
   * the one thing besides the log entry that is stored of a call that failed.
   */
  protected void keepAfterFailure(final String instanceId, final BPMNDeadline deadline,
      final String reason) {
    final Optional<BPMNInstance> stored = store.findInstance(instanceId);
    if (stored.isEmpty()) {
      return;
    }
    removeDeadline(stored.get(), deadline.getEvent());
    stored.get().getDeadlines().add(new BPMNDeadline(deadline.getEvent(), deadline.getDueAt(),
        deadline.getOccurrence(), deadline.getRetries() - 1, Optional.ofNullable(reason)));
    store.saveInstance(stored.get());
  }
  
  /**
   * Keeps the deadlines of an instance in sync with its state. A timer starts to run when its
   * event is armed: when a catching event gets its token and when the activity of a boundary event
   * starts. It gets a deadline at that moment, and it loses the deadline as soon as the event is
   * not armed anymore.
   */
  protected void syncDeadlines(final DeployedProcess process, final BPMNInstance instance,
      final ProcessFrame frame, final List<ProcessTraceEntry> trace) {
    if (!instance.isActive()) {
      instance.getDeadlines().clear();
      return;
    }
    final ProcessInterpreter interpreter = process.getInterpreter();
    final Set<ASTWFEvent> armedInThisCall = new LinkedHashSet<>();
    for (ProcessTraceEntry entry : trace) {
      if (entry.getKind() == ProcessTraceEntry.Kind.EVENT_ARMED) {
        armedInThisCall.add((ASTWFEvent) entry.getElement());
      }
      else if (entry.getKind() == ProcessTraceEntry.Kind.ACTIVITY_STARTED) {
        interpreter.getBoundaryOwners().forEach((event, owner) -> {
          if (owner == entry.getElement()) {
            armedInThisCall.add(event);
          }
        });
      }
    }
    final Set<String> armed = new LinkedHashSet<>();
    for (ASTWFEvent event : armedEvents(interpreter, frame)) {
      final Optional<ASTWFEventTriggerTimer> timer = timerOf(event);
      if (timer.isEmpty()) {
        continue;
      }
      final String name = process.getMapper().nameOf(event);
      armed.add(name);
      if (armedInThisCall.contains(event)) {
        timers.nextDueDate(timer.get().getCondition(), StateTime.toInstant(now())).ifPresent(
            dueAt -> putDeadline(instance, new BPMNDeadline(name, StateTime.of(dueAt), 1,
                DEFAULT_RETRIES, Optional.empty())));
      }
    }
    instance.getDeadlines().removeIf(deadline -> !armed.contains(deadline.getEvent()));
  }
  
  /** Adds a deadline; it takes the place of the one the instance has for the same event. */
  protected void putDeadline(final BPMNInstance instance, final BPMNDeadline deadline) {
    final List<BPMNDeadline> deadlines = instance.getDeadlines();
    for (int i = 0; i < deadlines.size(); i++) {
      if (deadlines.get(i).getEvent().equals(deadline.getEvent())) {
        deadlines.set(i, deadline);
        return;
      }
    }
    deadlines.add(deadline);
  }
  
  protected Optional<ASTWFEventTriggerTimer> timerOf(final ASTWFEvent event) {
    if (event.isPresentTrigger() && event.getTrigger() instanceof ASTWFEventTriggerTimer timer) {
      return Optional.of(timer);
    }
    return Optional.empty();
  }
  
  /** @return the events that may be triggered right now, including armed boundary events */
  protected Set<ASTWFEvent> armedEvents(final ProcessInterpreter interpreter,
      final ProcessFrame frame) {
    final Set<ASTWFEvent> armed = new LinkedHashSet<>(interpreter.getWaiting(frame));
    interpreter.getBoundaryOwners().forEach((event, owner) -> {
      if (interpreter.isRunning(frame, owner)) {
        armed.add(event);
      }
    });
    return armed;
  }
  
  /* ======================================================================
   * Internals
   * ====================================================================== */
  
  /** One step of the interpreter on the frame of an instance. */
  @FunctionalInterface
  protected interface Signal {
    
    void apply(ProcessInterpreter interpreter, ProcessFrame frame);
    
  }
  
  /**
   * Performs one call for an instance: load, restore, step, perform the tasks that have a handler,
   * capture, store. Nothing is stored if the call fails, except an entry in the log.
   *
   * @param instanceId the instance to advance
   * @param element the name of the element the call is about, for the log
   * @param variables values to give to data objects before the step
   * @param action resolves what the interpreter should do; resolving fails for unknown names
   * @param preparation changes the instance as it has been loaded before the step, as a part of
   * the call
   * @return the instance after the call
   */
  protected BPMNInstance advance(final String instanceId, final String element,
      final Map<String, Object> variables, final Function<ProcessStateMapper, Signal> action,
      final Consumer<BPMNInstance> preparation) {
    return guarded(() -> {
      final BPMNInstance instance = requireInstance(instanceId);
      if (!instance.isActive()) {
        throw new IllegalStateException("The instance '" + instanceId + "' is " + instance
            .getStatus() + " and cannot be advanced.");
      }
      if (ADVANCING.contains(instanceId)) {
        // the call inside would load what is stored and the call around would overwrite its result,
        // whichever engine the call inside is made on
        throw new IllegalStateException("0xWFE0207 A call is advancing the instance '" + instanceId
            + "' right now. A task handler must not signal the instance that executes it.");
      }
      final DeployedProcess process = deployedProcess(instance.getDefinition());
      try {
        process.getMapper().check(instance);
      }
      catch (RuntimeException e) {
        throw failed(instanceId, element, new ProcessExecutionException(stepFailed(instanceId,
            element), e), String.valueOf(e));
      }
      final Signal signal = action.apply(process.getMapper());
      ADVANCING.add(instanceId);
      try {
        return perform(process, instance, element, variables, signal, preparation);
      }
      finally {
        ADVANCING.remove(instanceId);
      }
    });
  }
  
  protected BPMNInstance perform(final DeployedProcess process, final BPMNInstance instance,
      final String element, final Map<String, Object> variables, final Signal signal,
      final Consumer<BPMNInstance> preparation) {
    final String instanceId = instance.getInstanceId();
    final ProcessInterpreter interpreter = process.getInterpreter();
    final int findings = Log.getFindings().size();
    final ProcessFrame frame;
    try {
      preparation.accept(instance);
      frame = process.getMapper().restore(instance);
    }
    catch (RuntimeException e) {
      throw failed(instanceId, element, new ProcessExecutionException(stepFailed(instanceId,
          element), e), String.valueOf(e));
    }
    // a value that does not fit is a mistake of the caller, who gets the exception as it is
    variables.forEach((name, value) -> process.getMapper().setVariable(frame, name, value));
    final List<String> errors;
    try {
      signal.apply(interpreter, frame);
      final List<ProcessTraceEntry> trace = new ArrayList<>(interpreter.getTrace(frame));
      performTasks(process, instance, frame, trace, findings);
      errors = errorsSince(findings);
      if (errors.isEmpty()) {
        finish(process, instance, frame, trace);
      }
    }
    catch (RuntimeException e) {
      throw failed(instanceId, element, new ProcessExecutionException(stepFailed(instanceId,
          element), e), String.valueOf(e));
    }
    if (!errors.isEmpty()) {
      throw failed(instanceId, element, new ProcessExecutionException(stepFailed(instanceId,
          element), errors), String.join(" ", errors));
    }
    return instance;
  }
  
  protected String stepFailed(final String instanceId, final String element) {
    return "The step '" + element + "' of the instance '" + instanceId + "' failed.";
  }
  
  /**
   * Records in the log of the stored instance that a call failed. The instance is loaded again
   * for that, so nothing else of the call is stored.
   *
   * @return the exception for the caller
   */
  protected ProcessExecutionException failed(final String instanceId, final String element,
      final ProcessExecutionException failure, final String detail) {
    try {
      final Optional<BPMNInstance> stored = store.findInstance(instanceId);
      if (stored.isPresent()) {
        append(stored.get(), BPMNLogKind.STEP_FAILED, element, detail);
        store.saveInstance(stored.get());
      }
    }
    catch (RuntimeException e) {
      // the caller learns why the call failed; that this could not be recorded comes with it
      failure.addSuppressed(e);
    }
    return failure;
  }
  
  /**
   * Performs the tasks that the application left to the engine: as long as an open activity has a
   * handler, the handler is executed and the activity is completed with the values the handler
   * set. The steps are made on the frame of the call, so they are stored or dropped with it.
   *
   * @param trace what happened in the call so far; what the completions do is added
   * @param findings the size of the log before the call; a step that logged an error ends it
   */
  protected void performTasks(final DeployedProcess process, final BPMNInstance instance,
      final ProcessFrame frame, final List<ProcessTraceEntry> trace, final int findings) {
    final String processName = instance.getDefinition().getProcessModelName();
    final ProcessInterpreter interpreter = process.getInterpreter();
    final ProcessStateMapper mapper = process.getMapper();
    int completions = 0;
    while (errorsSince(findings).isEmpty()) {
      final Optional<ASTWFActivity> next = nextTaskWithHandler(process, processName, frame);
      if (next.isEmpty()) {
        return;
      }
      final ASTWFActivity activity = next.get();
      final String name = mapper.nameOf(activity);
      if (completions == MAX_AUTOMATIC_COMPLETIONS) {
        throw new IllegalStateException("0xWFE0202 The call completed " + MAX_AUTOMATIC_COMPLETIONS
            + " activities on its own and the activity '" + name
            + "' is open again. The task handlers have to let the instance come to rest.");
      }
      final TaskContext context = new TaskContext(instance.getInstanceId(), processName, name,
          mapper.readVariables(frame));
      try {
        handlerOf(processName, mapper, activity).orElseThrow().execute(context);
        context.getChanges().forEach((variable, value) -> mapper.setVariable(frame, variable,
            value));
      }
      catch (RuntimeException e) {
        throw new IllegalStateException("0xWFE0206 The task handler of the activity '" + name
            + "' failed: " + e, e);
      }
      interpreter.complete(frame, activity);
      trace.addAll(interpreter.getTrace(frame));
      completions++;
    }
  }
  
  /** @return the open activity that started first among those that have a handler */
  protected Optional<ASTWFActivity> nextTaskWithHandler(final DeployedProcess process,
      final String processName, final ProcessFrame frame) {
    if (!handlers.containsKey(processName)) {
      return Optional.empty();
    }
    for (ASTFlowElement element : process.getInterpreter().getEnabledSignals(frame)) {
      if (element instanceof ASTWFActivity activity && handlerOf(processName, process.getMapper(),
          activity).isPresent()) {
        return Optional.of(activity);
      }
    }
    return Optional.empty();
  }
  
  /**
   * @return the handler that has been registered for the activity: under its qualified name, or
   * under its plain name if that identifies the activity
   */
  protected Optional<TaskHandler> handlerOf(final String processName,
      final ProcessStateMapper mapper, final ASTWFActivity activity) {
    final Map<String, TaskHandler> ofProcess = handlers.get(processName);
    if (ofProcess == null) {
      return Optional.empty();
    }
    final TaskHandler qualified = ofProcess.get(mapper.nameOf(activity));
    if (qualified != null) {
      return Optional.of(qualified);
    }
    if (mapper.findActivity(activity.getName()).orElse(null) == activity) {
      return Optional.ofNullable(ofProcess.get(activity.getName()));
    }
    return Optional.empty();
  }
  
  /**
   * Ends a call that succeeded: reads the state from the frame, determines the status, writes the
   * log, updates the deadlines and stores the instance, once.
   */
  protected void finish(final DeployedProcess process, final BPMNInstance instance,
      final ProcessFrame frame, final List<ProcessTraceEntry> trace) {
    final ProcessInterpreter interpreter = process.getInterpreter();
    process.getMapper().capture(frame, instance);
    instance.setUpdatedAt(now());
    if (interpreter.isFailed(frame)) {
      instance.setStatus(BPMNStatus.FAILED);
      instance.setFailure(Optional.of(interpreter.getFailure(frame).orElse("")));
    }
    else if (interpreter.isTerminated(frame)) {
      instance.setStatus(BPMNStatus.TERMINATED);
    }
    else if (interpreter.isFinished(frame)) {
      instance.setStatus(BPMNStatus.COMPLETED);
    }
    else if (interpreter.isDeadlocked(frame)) {
      final List<String> running = elementsOf(instance, BPMNTokenKind.ACTIVITY);
      instance.setStatus(BPMNStatus.FAILED);
      instance.setFailure(Optional.of(
          "Deadlock: nothing can be signalled anymore, but tokens are left on " + elementsOf(
              instance, BPMNTokenKind.FLOW) + (running.isEmpty() ? "" : " and in " + running)
              + "."));
    }
    else {
      instance.setStatus(BPMNStatus.ACTIVE);
    }
    
    writeLog(process, instance, trace);
    process.getMapper().checkEvents(frame, instance);
    syncDeadlines(process, instance, frame, trace);
    store.saveInstance(instance);
  }
  
  /** @return the elements of the tokens of one kind, in the order of their numbers */
  protected List<String> elementsOf(final BPMNInstance instance, final BPMNTokenKind kind) {
    return instance.getTokens().stream().filter(token -> token.getKind() == kind).sorted(Comparator
        .comparingInt(BPMNToken::getNumber)).map(BPMNToken::getElement).collect(Collectors
            .toList());
  }
  
  /** Writes the log of a call from what the interpreter recorded during it. */
  protected void writeLog(final DeployedProcess process, final BPMNInstance instance,
      final List<ProcessTraceEntry> trace) {
    for (ProcessTraceEntry entry : trace) {
      final String name = process.getMapper().nameOf(entry.getElement());
      switch (entry.getKind()) {
        case ACTIVITY_STARTED -> append(instance, BPMNLogKind.ACTIVITY_STARTED, name, "");
        case ACTIVITY_REPEATED -> {
          append(instance, BPMNLogKind.ACTIVITY_ENDED, name, "");
          append(instance, BPMNLogKind.ACTIVITY_STARTED, name, "");
        }
        case ACTIVITY_COMPLETED -> append(instance, BPMNLogKind.ACTIVITY_ENDED, name, "");
        case ACTIVITY_CANCELLED -> append(instance, BPMNLogKind.ACTIVITY_CANCELLED, name, "");
        case EVENT_OCCURRED -> append(instance, BPMNLogKind.EVENT_OCCURRED, name, "");
        default -> {
          // arming and disarming an event is no entry of the log
        }
      }
    }
    switch (instance.getStatus()) {
      case COMPLETED -> append(instance, BPMNLogKind.INSTANCE_COMPLETED, "", "");
      case TERMINATED -> append(instance, BPMNLogKind.INSTANCE_TERMINATED, "", "");
      case FAILED -> append(instance, BPMNLogKind.INSTANCE_FAILED, "", instance.getFailure().orElse(
          ""));
      default -> {
        // the instance continues
      }
    }
  }
  
  /**
   * Appends an entry to the log of an instance. It gets the number after the highest one in the
   * log, wherever the entry with that number stands in the list.
   */
  protected void append(final BPMNInstance instance, final BPMNLogKind kind, final String element,
      final String detail) {
    final int last = instance.getLog().stream().mapToInt(BPMNLogEntry::getNumber).max().orElse(0);
    instance.getLog().add(new BPMNLogEntry(last + 1, kind, element, detail, now()));
  }
  
  /**
   * @return what has been built from the model of a version. A version that is not in memory,
   * e.g., after a restart, is parsed again from its stored source and its interpreter is built,
   * once.
   */
  protected DeployedProcess deployedProcess(final BPMNDefinition definition) {
    final String definitionId = definition.getId();
    final DeployedProcess known = deployed.get(definitionId);
    if (known != null) {
      return known;
    }
    final int findings = Log.getFindings().size();
    final Optional<ASTWorkflowCompilationUnit> ast = loader.load(definition.getSource());
    if (ast.isEmpty()) {
      throw new IllegalStateException("The stored model of '" + definitionId
          + "' could not be parsed. " + String.join(" ", errorsSince(findings)));
    }
    final DeployedProcess built = new DeployedProcess(ast.get().getWFProcess());
    if (!built.getMapper().getNameClashes().isEmpty()) {
      // a model that this engine would not have deployed
      throw new IllegalStateException("The stored model of '" + definitionId
          + "' cannot be executed. " + String.join(" ", built.getMapper().getNameClashes()));
    }
    deployed.put(definitionId, built);
    return built;
  }
  
  protected BPMNInstance requireInstance(final String instanceId) {
    return store.findInstance(instanceId).orElseThrow(() -> new IllegalArgumentException(
        "Unknown process instance '" + instanceId + "'."));
  }
  
  /**
   * Performs an operation of the engine. One operation runs at a time, and an error that the
   * language infrastructure logs meanwhile is reported to the caller instead of ending the JVM,
   * which is what the log does by default.
   */
  protected <T> T guarded(final Supplier<T> operation) {
    synchronized (MONTICORE) {
      Log.ensureInitialization();
      final boolean failQuick = Log.isFailQuickEnabled();
      final int findings = Log.getFindings().size();
      Log.enableFailQuick(false);
      try {
        return operation.get();
      }
      finally {
        // the caller got the errors as an exception; left in the log they would end the JVM as
        // soon as the log fails quickly again
        final List<Finding> all = Log.getFindings();
        for (int i = all.size() - 1; i >= Math.min(findings, all.size()); i--) {
          if (!all.get(i).isWarning()) {
            all.remove(i);
          }
        }
        Log.enableFailQuick(failQuick);
      }
    }
  }
  
  /** @return the errors that have been logged since the log had the given number of findings */
  protected List<String> errorsSince(final int findings) {
    final List<Finding> all = Log.getFindings();
    final List<String> errors = new ArrayList<>();
    for (int i = Math.min(findings, all.size()); i < all.size(); i++) {
      if (!all.get(i).isWarning()) {
        errors.add(all.get(i).toString());
      }
    }
    return errors;
  }
  
  /** @return what the clock says, as a point in time of the state, cf. {@link StateTime} */
  protected LocalDateTime now() {
    return StateTime.of(clock.instant());
  }
  
  /**
   * What the engine builds from the model of a deployed version and keeps in memory: the
   * interpreter of the process, which is built once and executes all instances of the version, and
   * the mapper between its frames and the stored state.
   */
  protected static class DeployedProcess {
    
    protected final ASTWFProcess process;
    
    protected final ProcessInterpreter interpreter;
    
    protected final ProcessStateMapper mapper;
    
    protected final List<String> limitations;
    
    protected DeployedProcess(final ASTWFProcess process) {
      this.process = process;
      this.interpreter = ProcessInterpreterBuilder.buildDefault(process);
      this.mapper = new ProcessStateMapper(interpreter);
      final List<String> all = new ArrayList<>(interpreter.getLimitations());
      all.addAll(mapper.getLimitations());
      this.limitations = List.copyOf(all);
    }
    
    protected ASTWFProcess getProcess() { return process; }
    
    protected ProcessInterpreter getInterpreter() { return interpreter; }
    
    protected ProcessStateMapper getMapper() { return mapper; }
    
    protected List<String> getLimitations() { return limitations; }
    
  }
  
}
