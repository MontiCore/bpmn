/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.symbols.basicsymbols.BasicSymbolsMill;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;

/**
 * Resets the global state of MontiCore between two tests and reads the stored state of an instance
 * the way the tests look at it.
 */
public abstract class AbstractProcessEngineTest {
  
  /** The models of the tests of the interpreter, relative to the directory of this module. */
  protected static final Path CORPUS = Path.of(
      "../WorkflowDSL/src/test/resources/de/monticore/bpmn/workflow/interpreter/corpus");
  
  protected static final String ORDER_V1 = """
      package de.monticore.bpmn.workflow.engine;
      
      process Order {
        data amount : int;
      
        start event Received;
        task Check;
        split xor Decision;
        task Approve;
        task Reject;
        merge xor Join;
        end event Done;
      
        Received -> Check -> Decision;
        Decision -> [amount > 100] Approve -> Join;
        Decision -> [_] Reject -> Join;
        Join -> Done;
      }
      """;
  
  /** Same process, one activity more; deployed as version 2. */
  protected static final String ORDER_V2 = """
      package de.monticore.bpmn.workflow.engine;
      
      process Order {
        data amount : int;
      
        start event Received;
        task Check;
        split xor Decision;
        task Approve;
        task Reject;
        merge xor Join;
        task Archive;
        end event Done;
      
        Received -> Check -> Decision;
        Decision -> [amount > 100] Approve -> Join;
        Decision -> [_] Reject -> Join;
        Join -> Archive -> Done;
      }
      """;
  
  @BeforeEach
  public void setUp() {
    Log.init();
    Log.enableFailQuick(false);
    WorkflowMill.init();
    WorkflowMill.globalScope().clear();
    BasicSymbolsMill.initializePrimitives();
    BasicSymbolsMill.initializeString();
    Log.getFindings().clear();
  }
  
  /**
   * @return the stores over which a scenario runs, one after the other. A subclass that overrides
   * this runs the scenarios of its superclass over other stores.
   */
  protected List<BPMNStateStore> newStores() {
    return List.of(new InMemoryBPMNStateStore());
  }
  
  /** @return a store for an engine of a test: the first one of {@link #newStores()} */
  protected BPMNStateStore newStore() {
    return newStores().get(0);
  }
  
  /** @return stores that return their rows in an arbitrary order, one per seed */
  protected static List<BPMNStateStore> shufflingStores() {
    final List<BPMNStateStore> stores = new ArrayList<>();
    for (long seed : new long[] { 1, 2, 3, 5, 8, 13, 21, 34 }) {
      stores.add(new ShufflingStore(seed));
    }
    return stores;
  }
  
  /**
   * @return the point in time as the state holds it: date and time of day in UTC. The test does
   * not cut it; where the engine has to, the expectation says so.
   */
  protected static LocalDateTime utc(final Instant instant) {
    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
  
  /** @return the source of a model of the tests of the interpreter */
  protected static String corpus(final String name) {
    try {
      return Files.readString(CORPUS.resolve(name + ".wfm"));
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
  
  /** @return the elements of the tokens of one kind, in their order */
  protected static List<String> tokens(final BPMNInstance instance, final BPMNTokenKind kind) {
    return instance.getTokens().stream().filter(token -> token.getKind() == kind).sorted(Comparator
        .comparingInt(token -> token.getNumber())).map(token -> token.getElement()).collect(
            Collectors.toList());
  }
  
  /** @return the log of an instance, one text per entry: the kind and the element */
  protected static List<String> trail(final BPMNInstance instance) {
    return instance.getLog().stream().sorted(Comparator.comparingInt(entry -> entry.getNumber()))
        .map(entry -> entry.getKind() + " " + entry.getElement()).collect(Collectors.toList());
  }
  
  /** @return the log of the instance as it is stored */
  protected static List<String> trail(final ProcessEngine engine, final String instanceId) {
    return trail(engine.findInstance(instanceId).orElseThrow());
  }
  
  /** @return the value of a data object as it is stored with the instance */
  protected static BPMNValue value(final BPMNInstance instance, final String name) {
    return instance.getValues().stream().filter(value -> value.getName().equals(name)).findFirst()
        .orElseThrow(() -> new AssertionError("The instance has no value for '" + name + "'."));
  }
  
  /** @return the deadlines of all instances, in the order in which the store returns them */
  protected static List<BPMNDeadline> deadlines(final ProcessEngine engine) {
    final List<BPMNDeadline> deadlines = new ArrayList<>();
    engine.getStore().findInstances().forEach(instance -> deadlines.addAll(instance
        .getDeadlines()));
    return deadlines;
  }
  
  /** @return the deadlines of one instance as they are stored */
  protected static List<BPMNDeadline> deadlines(final ProcessEngine engine,
      final String instanceId) {
    return engine.findInstance(instanceId).orElseThrow().getDeadlines();
  }
  
  /**
   * @return everything that is stored about an instance as a text, to compare two states. An
   * object of the application is given by its identity, because the engine does not copy it.
   *
   * <p>The rows are compared by their content, not by their position: the tokens are given by
   * their kind and their number, the values by their name, the log entries by their number and the
   * deadlines by their event. The order of the four lists of an instance says nothing, and a store
   * need not keep it; what has an order carries it as an attribute, and every attribute is part of
   * the text.
   */
  protected static String describe(final BPMNInstance instance) {
    final StringBuilder text = new StringBuilder();
    text.append(instance.getInstanceId()).append(' ').append(instance.getDefinition().getId())
        .append(' ').append(instance.getStatus()).append(' ').append(instance.getFailure()).append(
            ' ').append(instance.getCreatedAt()).append(' ').append(instance.getUpdatedAt());
    final List<String> rows = new ArrayList<>();
    instance.getTokens().stream().sorted(Comparator.comparing((final BPMNToken token) -> token
        .getKind()).thenComparingInt(BPMNToken::getNumber).thenComparing(String::valueOf)).forEach(
            token -> rows.add(String.valueOf(token)));
    instance.getValues().stream().map(value -> "value " + value.getName() + ' ' + value
        .getBooleanVal() + value.getIntVal() + value.getDoubleVal() + value.getStringVal() + value
            .getObjectVal().map(System::identityHashCode)).sorted().forEach(rows::add);
    instance.getLog().stream().sorted(Comparator.comparingInt(BPMNLogEntry::getNumber)
        .thenComparing(String::valueOf)).forEach(entry -> rows.add(String.valueOf(entry)));
    instance.getDeadlines().stream().sorted(Comparator.comparing(BPMNDeadline::getEvent)
        .thenComparing(String::valueOf)).forEach(deadline -> rows.add(String.valueOf(deadline)));
    rows.forEach(row -> text.append(System.lineSeparator()).append(row));
    return text.toString();
  }
  
  /**
   * @return what an application can see of an instance, without its id: what is stored about it and
   * what may be signalled next. Two instances that went the same way at the same times have the
   * same picture.
   */
  protected static String picture(final ProcessEngine engine, final String instanceId) {
    final BPMNInstance instance = engine.findInstance(instanceId).orElseThrow();
    final String stored = describe(instance);
    return stored.substring(instanceId.length()) + System.lineSeparator() + "signals " + engine
        .getEnabledSignals(instanceId) + System.lineSeparator() + "activities " + engine
            .getOpenActivities(instanceId) + System.lineSeparator() + "events " + engine
                .getOpenEvents(instanceId);
  }
  
  /** A clock that the test moves. */
  protected static class MovableClock extends Clock {
    
    protected Instant now;
    
    protected MovableClock(final Instant now) { this.now = now; }
    
    @Override
    public ZoneId getZone() { return ZoneOffset.UTC; }
    
    @Override
    public Clock withZone(final ZoneId zone) { return this; }
    
    @Override
    public Instant instant() { return now; }
    
  }
  
  /** A store that counts how often an instance is saved. */
  protected static class CountingStore extends InMemoryBPMNStateStore {
    
    protected int saves;
    
    @Override
    public synchronized void saveInstance(final BPMNInstance instance) {
      saves++;
      super.saveInstance(instance);
    }
    
  }
  
  /**
   * A store that returns its rows in an arbitrary order, as a database may: the tokens, the
   * values, the log and the deadlines of every instance it hands out are shuffled, and so are the
   * results of {@link #findInstances()} and {@link #findDefinitions()}. A store that is generated
   * from the class diagram does not keep the order of the parts of an instance; an engine that
   * relied on it would work on the store in memory and fail on a database.
   *
   * <p>The order comes from a random number generator with a seed, so a run can be repeated.
   */
  protected static class ShufflingStore implements BPMNStateStore {
    
    protected final BPMNStateStore rows = new InMemoryBPMNStateStore();
    
    protected final long seed;
    
    protected final Random random;
    
    /** How many lists the store handed out in another order than the one they were saved in. */
    protected int reordered;
    
    protected ShufflingStore(final long seed) {
      this.seed = seed;
      this.random = new Random(seed);
    }
    
    @Override
    public synchronized void saveDefinition(final BPMNDefinition definition) {
      rows.saveDefinition(definition);
    }
    
    @Override
    public synchronized Optional<BPMNDefinition> findDefinition(final String processName,
        final int version) {
      return rows.findDefinition(processName, version);
    }
    
    @Override
    public synchronized Optional<BPMNDefinition> findLatestDefinition(final String processName) {
      return rows.findLatestDefinition(processName);
    }
    
    @Override
    public synchronized List<BPMNDefinition> findDefinitions() {
      return shuffled(rows.findDefinitions());
    }
    
    @Override
    public synchronized void saveInstance(final BPMNInstance instance) {
      rows.saveInstance(instance);
    }
    
    @Override
    public synchronized Optional<BPMNInstance> findInstance(final String instanceId) {
      return rows.findInstance(instanceId).map(this::shuffled);
    }
    
    @Override
    public synchronized List<BPMNInstance> findInstances() {
      final List<BPMNInstance> instances = shuffled(rows.findInstances());
      instances.forEach(this::shuffled);
      return instances;
    }
    
    protected BPMNInstance shuffled(final BPMNInstance instance) {
      instance.setTokens(shuffled(instance.getTokens()));
      instance.setValues(shuffled(instance.getValues()));
      instance.setLog(shuffled(instance.getLog()));
      instance.setDeadlines(shuffled(instance.getDeadlines()));
      return instance;
    }
    
    protected <T> List<T> shuffled(final List<T> list) {
      final List<T> result = new ArrayList<>(list);
      Collections.shuffle(result, random);
      for (int i = 0; i < list.size(); i++) {
        if (list.get(i) != result.get(i)) {
          reordered++;
          break;
        }
      }
      return result;
    }
    
    @Override
    public String toString() { return "a store that shuffles its rows with the seed " + seed; }
    
  }
  
}
