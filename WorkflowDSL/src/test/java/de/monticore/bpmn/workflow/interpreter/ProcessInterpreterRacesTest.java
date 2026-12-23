/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Plays random runs on an exclusive event based gateway that tokens reach while its alternatives
 * are still waiting, and compares the instance after every step with {@link Races}. That is the
 * same rule written down in another way: it gives every token of the gateway a number, whereas the
 * interpreter only knows how many tokens lie on a flow and which iteration an activity is in.
 */
public class ProcessInterpreterRacesTest extends AbstractScenarioTest {
  
  protected static final int RUNS = 300;
  
  protected static final int STEPS = 40;
  
  /** How many races may be open at the same time. */
  protected static final int OPEN_RACES = 4;
  
  /** The alternatives in the order of the flows of the gateway: two loops and two events. */
  protected static final List<String> ALTERNATIVES = List.of("GetCall", "GetMail", "Alarm",
      "TooLate");
  
  /** The data objects of the conditions of the loops, in an order that is the same in every run. */
  protected static final Map<String, String> CONDITIONS = new TreeMap<>(Map.of("GetCall",
      "callAgain", "GetMail", "mailAgain"));
  
  /**
   * The races at the gateway. Every token that arrives is a race. An alternative takes part in one
   * race at a time, in the order in which the tokens arrived. The first event that occurs, the
   * first iteration that is completed and a loop that is skipped decide the race.
   */
  protected static class Races {
    
    /** The conditions of the loops, they change between the steps. */
    protected final Map<String, Boolean> again;
    
    /** The races an alternative has not taken part in yet. */
    protected final Map<String, Deque<Integer>> ahead = new TreeMap<>();
    
    /** The race an alternative takes part in, or that it has won while it still repeats. */
    protected final Map<String, Integer> current = new TreeMap<>();
    
    protected final Map<String, Integer> iterations = new TreeMap<>();
    
    protected final Set<Integer> decided = new HashSet<>();
    
    protected int races;
    
    protected int skipped;
    
    /** How often an alternative won while another one was still busy with an earlier race. */
    protected int wonBesideABusyTask;
    
    /** How many branches went on; in the end one per race. */
    protected int branches;
    
    protected Races(final Map<String, Boolean> again) {
      this.again = again;
      ALTERNATIVES.forEach(name -> ahead.put(name, new ArrayDeque<>()));
    }
    
    protected int open() { return races - decided.size(); }
    
    protected void arrive() {
      races++;
      ahead.values().forEach(waiting -> waiting.addLast(races));
      begin();
    }
    
    /** The alternative occurs resp. its iteration is completed. */
    protected void signal(final String name) {
      decide(current.get(name), name);
      if (CONDITIONS.containsKey(name) && again.get(name)) {
        iterations.merge(name, 1, Integer::sum);
      }
      else {
        current.remove(name);
        branches++;
      }
      begin();
    }
    
    /** Lets every alternative that is free take part in its next race. */
    protected void begin() {
      boolean changed = true;
      while (changed) {
        changed = false;
        for (String name : ALTERNATIVES) {
          if (!current.containsKey(name) && !ahead.get(name).isEmpty()) {
            takePart(name, ahead.get(name).removeFirst());
            changed = true;
          }
        }
      }
    }
    
    protected void takePart(final String name, final int race) {
      if (CONDITIONS.containsKey(name) && !again.get(name)) {
        decide(race, name);
        skipped++;
        branches++;
      }
      else {
        current.put(name, race);
        iterations.put(name, 0);
      }
    }
    
    protected void decide(final int race, final String winner) {
      if (!decided.add(race)) {
        return; // the winner repeats
      }
      if (current.values().stream().anyMatch(other -> other < race)) {
        wonBesideABusyTask++;
      }
      for (String name : ALTERNATIVES) {
        if (!name.equals(winner)) {
          ahead.get(name).removeIf(waiting -> waiting == race);
          current.remove(name, race);
        }
      }
    }
    
    /** @return per alternative what is seen of it, and the number of branches that went on */
    protected List<String> state() {
      final List<String> state = new ArrayList<>();
      for (String name : ALTERNATIVES) {
        state.add(ProcessInterpreterRacesTest.state(name, current.containsKey(name), iterations
            .getOrDefault(name, 0), ahead.get(name).size()));
      }
      state.add("Done " + branches);
      return state;
    }
    
  }
  
  protected static String state(final String name, final boolean active, final int iterations,
      final int waitingTokens) {
    return name + (active ? " active, iteration " + iterations : " free") + ", " + waitingTokens
        + " tokens";
  }
  
  /** @return the same for an instance of the process */
  protected List<String> state(final Scenario scenario) {
    final List<String> state = new ArrayList<>();
    for (String name : ALTERNATIVES) {
      final boolean loop = CONDITIONS.containsKey(name);
      final List<String> active = loop ? scenario.running() : scenario.waiting();
      state.add(state(name, active.contains(name), loop ? scenario.iterations(name) : 0,
          (int) scenario.tokens().stream().filter(("FromWaitTo" + name)::equals).count()));
    }
    state.add("Done " + scenario.thrown().stream().filter("Done"::equals).count());
    return state;
  }
  
  @Test
  public void testEveryTokenIsARaceOfItsOwn() {
    final ASTWFProcess process = load(MODELS + "EventBasedRaces");
    int skipped = 0;
    int wonBesideABusyTask = 0;
    int wonByAnEvent = 0;
    for (int run = 0; run < RUNS; run++) {
      final Random random = new Random(run);
      final Map<String, Boolean> again = new TreeMap<>();
      final Scenario scenario = new Scenario(process);
      final Races races = new Races(again);
      final List<String> signals = new ArrayList<>();
      scenario.start();
      for (int step = 0; step < STEPS; step++) {
        CONDITIONS.forEach((task, condition) -> {
          again.put(task, random.nextInt(3) > 0);
          scenario.set(condition, again.get(task));
        });
        final List<String> enabled = new ArrayList<>(races.current.keySet());
        if (races.open() < OPEN_RACES) {
          enabled.add("More");
        }
        final String signal = enabled.get(random.nextInt(enabled.size()));
        signals.add(signal + " " + again);
        if (signal.equals("More")) {
          races.arrive();
          scenario.complete(signal);
        }
        else if (CONDITIONS.containsKey(signal)) {
          races.signal(signal);
          scenario.complete(signal);
        }
        else {
          races.signal(signal);
          scenario.occur(signal);
          wonByAnEvent++;
        }
        assertEquals(List.of(), scenario.findings, "run " + run + " " + signals);
        assertEquals(races.state(), state(scenario), "run " + run + " " + signals);
      }
      skipped += races.skipped;
      wonBesideABusyTask += races.wonBesideABusyTask;
    }
    // the runs reached what they are there for
    assertTrue(skipped > RUNS, "" + skipped);
    assertTrue(wonBesideABusyTask > RUNS, "" + wonBesideABusyTask);
    assertTrue(wonByAnEvent > RUNS, "" + wonByAnEvent);
  }
  
}
