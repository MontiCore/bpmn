/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types3.SymTypeRelations;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * An engine builds one interpreter per deployed version and executes all instances of the version
 * with it. The comparison with the Workflow engine drives one instance per engine, so there the
 * interpreter of a version never executes two instances. Here an instance that is alone in its
 * engine is compared, call by call, with an instance that gets the same calls in an engine in
 * which a second instance of the same version is driven in between and in which the timers of both
 * are executed together.
 */
public class ProcessEngineSharedInterpreterTest extends AbstractProcessEngineTest {
  
  protected static final Instant START = Instant.parse("2026-12-05T08:00:00Z");
  
  protected static final int[] INTEGERS = { -1, 0, 1, 2, 3, 5, 10, 99, 100, 101, 150, 1000 };
  
  protected static final Duration[] PERIODS = { Duration.ofMinutes(30), Duration.ofHours(1),
      Duration.ofHours(2), Duration.ofDays(1), Duration.ofDays(7), Duration.ofDays(30) };
  
  /** The seeds per model. */
  protected static final int SEEDS = 12;
  
  /** The calls of a run, at most. */
  protected static final int MAX_CALLS = 25;
  
  protected int models;
  
  protected int calls;
  
  protected int timerCalls;
  
  /** @return values for some of the data objects of a process, of the kinds an engine holds */
  protected Map<String, Object> values(final ProcessEngine engine, final String definitionId,
      final Random random) {
    final Map<String, Object> values = new LinkedHashMap<>();
    for (VariableSymbol variable : engine.deployed.get(definitionId).getInterpreter()
        .getVariableSymbols()) {
      if (random.nextInt(3) != 0) {
        continue;
      }
      final SymTypeExpression type = SymTypeRelations.normalize(variable.getType());
      if (NativeStorageSelector.isStoredAsBoolean(type)) {
        values.put(variable.getName(), random.nextBoolean());
      }
      else if (NativeStorageSelector.isStoredAsInt(type)) {
        values.put(variable.getName(), INTEGERS[random.nextInt(INTEGERS.length)]);
      }
      else if (NativeStorageSelector.isStoredAsDouble(type)) {
        values.put(variable.getName(), INTEGERS[random.nextInt(INTEGERS.length)] / 2.0);
      }
      else if (type.print().endsWith("String")) {
        values.put(variable.getName(), "text" + random.nextInt(3));
      }
    }
    return values;
  }
  
  /** Makes one call on an instance; returns how it ended, without the id of the instance. */
  protected String call(final ProcessEngine engine, final String id, final int kind,
      final int choice, final Map<String, Object> values) {
    try {
      final List<String> signals = engine.getEnabledSignals(id);
      if (kind == 0) {
        engine.setVariables(id, values);
      }
      else if (kind == 1) {
        engine.signal(id, "NoSuchElement", values);
      }
      else if (signals.isEmpty()) {
        engine.setVariables(id, Map.of());
      }
      else {
        engine.signal(id, signals.get(choice % signals.size()), values);
      }
      return "succeeded";
    }
    catch (RuntimeException e) {
      return (e.getClass().getSimpleName() + ": " + e.getMessage()).replace(id, "<id>");
    }
  }
  
  protected String seen(final ProcessEngine engine, final String id) {
    return picture(engine, id).replace(id, "<id>");
  }
  
  protected ProcessEngine newEngine(final MovableClock clock) {
    return new ProcessEngine(new EngineRuns.TextOrderLoader(), new InMemoryBPMNStateStore(),
        new TimerCalculator(ZoneOffset.UTC)).withClock(clock);
  }
  
  protected void compare(final String name, final String source, final long seed) {
    setUp();
    final MovableClock clock = new MovableClock(START);
    final ProcessEngine alone = newEngine(clock);
    final ProcessEngine shared = newEngine(clock);
    final String processName;
    try {
      processName = alone.deploy(source).getProcessModelName();
      shared.deploy(source);
    }
    catch (RuntimeException e) {
      return; // a model that needs more than its text, or that is refused
    }
    final String definitionId = processName + ":1";
    final Random random = new Random(seed);
    final Random other = new Random(seed * 31 + 7);
    final Map<String, Object> initial = values(alone, definitionId, random);
    final String aloneId;
    try {
      aloneId = alone.start(processName, initial).getInstanceId();
    }
    catch (RuntimeException e) {
      return;
    }
    // the other instance is started first and is at another point of the process
    String otherId = null;
    try {
      otherId = shared.start(processName, values(shared, definitionId, other)).getInstanceId();
    }
    catch (RuntimeException e) {
      // the other instance could not be started with its values
    }
    final String sharedId = shared.start(processName, initial).getInstanceId();
    assertEquals(seen(alone, aloneId), seen(shared, sharedId), name + " after the start");
    
    for (int step = 0; step < MAX_CALLS; step++) {
      // the other instance moves in between
      if (otherId != null && shared.findInstance(otherId).orElseThrow().isActive()) {
        call(shared, otherId, other.nextInt(6), other.nextInt(1000), values(shared, definitionId,
            other));
      }
      if (!alone.findInstance(aloneId).orElseThrow().isActive()) {
        break;
      }
      final String when = name + ", seed " + seed + ", step " + step;
      if (random.nextInt(6) == 0) {
        clock.now = clock.now.plus(PERIODS[random.nextInt(PERIODS.length)]);
        final long ofAlone = alone.executeDueDeadlines().size();
        final long ofShared = shared.executeDueDeadlines().stream().filter(instance -> instance
            .getInstanceId().equals(sharedId)).count();
        assertEquals(ofAlone, ofShared, when + ": timers executed");
        timerCalls++;
      }
      else {
        final int kind = random.nextInt(6);
        final int choice = random.nextInt(1000);
        final Map<String, Object> values = values(alone, definitionId, random);
        assertEquals(call(alone, aloneId, kind, choice, values), call(shared, sharedId, kind,
            choice, values), when + ": how the call ended");
      }
      calls++;
      assertEquals(seen(alone, aloneId), seen(shared, sharedId), when);
      Log.getFindings().clear();
    }
  }
  
  @Test
  public void testAnInstanceIsNotInfluencedByAnotherInstanceOfItsVersion() throws IOException {
    final List<Path> files = new ArrayList<>();
    for (Path folder : List.of(CORPUS, Path.of(
        "src/test/resources/de/monticore/bpmn/workflow/engine/timers"))) {
      try (
          Stream<Path> models = Files.list(folder)
      ) {
        files.addAll(models.filter(file -> file.toString().endsWith(".wfm")).sorted().collect(
            Collectors.toList()));
      }
    }
    for (Path file : files) {
      final String source = Files.readString(file);
      final int before = calls;
      for (long seed = 1; seed <= SEEDS; seed++) {
        compare(file.getFileName().toString(), source, seed);
      }
      if (calls > before) {
        models++;
      }
    }
    assertTrue(models > 50 && calls > 5000 && timerCalls > 500, "too little was driven: " + models
        + " models, " + calls + " calls, " + timerCalls + " calls that executed timers");
  }
  
}
