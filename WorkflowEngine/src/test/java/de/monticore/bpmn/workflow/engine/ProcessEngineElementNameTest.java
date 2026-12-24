/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The stored state names a token, a deadline, a log entry, a value and what may be signalled by the
 * name of an element. Every such name has to stand for one element of the process; a model for
 * which that does not hold is not deployed.
 */
public class ProcessEngineElementNameTest extends AbstractProcessEngineTest {
  
  /** Two tasks whose boundary events have the same name; the front end accepts the model. */
  protected static final String TWO_LATE = """
      process TwoLate {
        start event Start;
        split and Fork;
        task Alpha {
          boundary event Late catch noninterrupt timer [after PT1H];
        }
        task Beta {
          boundary event Late catch noninterrupt timer [after PT3H];
        }
        merge and Join;
        end event Done;
      
        Start -> Fork;
        Fork -> Alpha -> Join;
        Fork -> Beta -> Join;
        Join -> Done;
      }
      """;
  
  /** The same two tasks with boundary events of different names. */
  protected static final String TWO_NAMES = TWO_LATE.replace("TwoLate", "TwoNames").replace(
      "event Late catch noninterrupt timer [after PT3H]",
      "event Later catch noninterrupt timer [after PT3H]");
  
  /**
   * Two sub-processes with a data object of the same name each, which are two data objects; the
   * front end accepts the model.
   */
  protected static final String TWO_NOTES = """
      process TwoNotes {
        start event Start;
        subprocess Draft {
          data note : int;
          start event DraftStart;
          task Write;
          end event DraftDone;
      
          DraftStart -> Write -> DraftDone;
        }
        subprocess Review {
          data note : int;
          start event ReviewStart;
          task Read;
          end event ReviewDone;
      
          ReviewStart -> Read -> ReviewDone;
        }
        end event Done;
      
        Start -> Draft -> Review -> Done;
      }
      """;
  
  protected static final Path LANGUAGE_RESOURCES = Path.of("../WorkflowDSL/src/test/resources");
  
  protected static final String DEFAULT_TYPES = "de.monticore.bpmn._types.ocl.DefaultTypes";
  
  /** @return the names that more than one of the given elements has */
  protected static List<String> shared(final List<String> names) {
    final Map<String, Integer> counts = new LinkedHashMap<>();
    names.forEach(name -> counts.merge(name, 1, Integer::sum));
    return counts.entrySet().stream().filter(entry -> entry.getValue() > 1).map(Map.Entry::getKey)
        .collect(Collectors.toList());
  }
  
  /**
   * @return the stored names that more than one element of a deployed process has, found by
   * walking over the nodes and the flows of the process and asking for the name of each
   */
  protected static List<String> sharedNames(final ProcessEngine engine, final String definitionId) {
    final ProcessInterpreter interpreter = engine.deployed.get(definitionId).getInterpreter();
    final ProcessStateMapper mapper = engine.deployed.get(definitionId).getMapper();
    final List<String> nodes = new ArrayList<>();
    final List<String> flows = new ArrayList<>();
    final List<SequenceFlow> seen = new ArrayList<>();
    for (ASTFlowElement node : interpreter.getNodes()) {
      if (node instanceof ASTWFActivity || node instanceof ASTWFEvent) {
        nodes.add(mapper.nameOf(node));
      }
      final List<SequenceFlow> ofNode = new ArrayList<>(node.getOutgoingsList());
      ofNode.addAll(node.getIncomingsList());
      for (SequenceFlow flow : ofNode) {
        if (seen.stream().noneMatch(known -> known == flow)) {
          seen.add(flow);
          flows.add(mapper.flowKeyOf(flow));
        }
      }
    }
    final List<String> dataObjects = interpreter.getVariableSymbols().stream().map(
        VariableSymbol::getName).toList();
    final List<String> result = new ArrayList<>();
    shared(nodes).forEach(name -> result.add("element " + name));
    shared(flows).forEach(name -> result.add("flow " + name));
    shared(dataObjects).forEach(name -> result.add("data object " + name));
    return result;
  }
  
  @Test
  public void testAModelWhoseBoundaryEventsShareAStoredNameIsNotDeployed() {
    final ProcessEngine engine = new ProcessEngine();
    
    final ProcessDeploymentException e = assertThrows(ProcessDeploymentException.class, () -> engine
        .deploy(TWO_LATE));
    
    assertEquals(1, e.getErrors().size(), e.getErrors().toString());
    final String error = e.getErrors().get(0);
    assertTrue(error.startsWith("0xWFE0208 The name 'Late' stands for 2 elements of the process"
        + " 'TwoLate': the boundary event of 'Alpha' at StringReader:<5,"), error);
    assertTrue(error.contains(", the boundary event of 'Beta' at StringReader:<8,"), error);
    // nothing is deployed
    assertTrue(engine.getStore().findDefinitions().isEmpty());
    assertThrows(IllegalArgumentException.class, () -> engine.start("TwoLate"));
    assertThrows(IllegalArgumentException.class, () -> engine.getDefinition("TwoLate:1"));
  }
  
  @Test
  public void testBoundaryTimersOfDifferentNamesAtTwoTasksBothGetADeadline() {
    final MovableClock clock = new MovableClock(java.time.Instant.parse("2026-12-05T08:00:00Z"));
    final ProcessEngine engine = new ProcessEngine().withClock(clock);
    engine.deploy(TWO_NAMES);
    
    final String id = engine.start("TwoNames").getInstanceId();
    
    assertEquals(List.of(), sharedNames(engine, "TwoNames:1"));
    assertEquals(List.of("Alpha", "Beta", "Late", "Later"), engine.getEnabledSignals(id));
    assertEquals(2, deadlines(engine, id).size(), deadlines(engine, id).toString());
    clock.now = clock.now.plus(java.time.Duration.ofHours(1));
    assertEquals(1, engine.executeDueDeadlines().size());
    assertEquals(1, deadlines(engine, id).size());
    assertEquals("Later", deadlines(engine, id).get(0).getEvent());
    assertEquals(utc(clock.now.plus(java.time.Duration.ofHours(2))), deadlines(engine, id).get(0)
        .getDueAt());
  }
  
  @Test
  public void testAModelWhoseDataObjectsShareANameIsNotDeployed() {
    final ProcessEngine engine = new ProcessEngine();
    
    final ProcessDeploymentException e = assertThrows(ProcessDeploymentException.class, () -> engine
        .deploy(TWO_NOTES));
    
    assertEquals(1, e.getErrors().size(), e.getErrors().toString());
    final String error = e.getErrors().get(0);
    assertTrue(error.startsWith("0xWFE0208 The name 'note' stands for 2 data objects of the process"
        + " 'TwoNotes', at StringReader:<4,"), error);
    assertTrue(error.contains(", StringReader:<12,"), error);
    assertTrue(engine.getStore().findDefinitions().isEmpty());
    
    // one of the process and one of a sub-process are two data objects as well
    final ProcessDeploymentException nested = assertThrows(ProcessDeploymentException.class,
        () -> engine.deploy(TWO_NOTES.replaceFirst("subprocess Draft \\{\n    data note : int;",
            "data note : int;\n  subprocess Draft {")));
    assertEquals(1, nested.getErrors().size(), nested.getErrors().toString());
    assertTrue(nested.getErrors().get(0).startsWith("0xWFE0208 The name 'note' stands for 2 data"
        + " objects of the process 'TwoNotes', at StringReader:<3,"), nested.getErrors().get(0));
  }
  
  @Test
  public void testDataObjectsOfDifferentNamesInTwoSubProcessesKeepTheirValues() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(TWO_NOTES.replaceFirst("(?s)(subprocess Review.*?)data note", "$1data remark"));
    
    final String id = engine.start("TwoNotes").getInstanceId();
    engine.completeTask(id, "Write", Map.of("note", 1));
    engine.completeTask(id, "Read", Map.of("remark", 2));
    
    assertEquals(List.of(), sharedNames(engine, "TwoNotes:1"));
    assertEquals(Map.of("note", 1, "remark", 2), engine.getVariables(id));
  }
  
  /**
   * A model that was stored without this check, e.g., by another version of the engine, is not
   * executed either.
   */
  @Test
  public void testAStoredModelWhoseElementsShareAStoredNameIsNotExecuted() {
    final BPMNStateStore store = new InMemoryBPMNStateStore();
    store.saveDefinition(new BPMNDefinition("TwoLate", 1, TWO_LATE, LocalDateTime.parse(
        "2026-12-05T08:00:00")));
    final ProcessEngine engine = new ProcessEngine(store);
    
    final IllegalStateException e = assertThrows(IllegalStateException.class, () -> engine.start(
        "TwoLate"));
    
    assertTrue(e.getMessage().startsWith("The stored model of 'TwoLate:1' cannot be executed."
        + " 0xWFE0208 The name 'Late' stands for 2 elements"), e.getMessage());
    assertTrue(store.findInstances().isEmpty());
  }
  
  /**
   * Every model of the tests that the engine deploys has one element per stored name, and none of
   * them is refused because of its names.
   */
  @Test
  public void testEveryDeployedModelOfTheTestsHasOneElementPerStoredName() {
    final Path interpreterModels = LANGUAGE_RESOURCES.resolve(
        "de/monticore/bpmn/workflow/interpreter");
    final Map<Path, List<Path>> symbolPaths = new LinkedHashMap<>();
    symbolPaths.put(interpreterModels, List.of(LANGUAGE_RESOURCES));
    symbolPaths.put(interpreterModels.resolve("corpus"), List.of(LANGUAGE_RESOURCES));
    symbolPaths.put(Path.of("examples"), List.of(Path.of("examples")));
    symbolPaths.put(Path.of("src/test/resources/de/monticore/bpmn/workflow/engine/timers"), List
        .of());
    int deployed = 0;
    final List<String> refusedForNames = new ArrayList<>();
    for (Map.Entry<Path, List<Path>> folder : symbolPaths.entrySet()) {
      for (Path file : modelsIn(folder.getKey())) {
        setUp(); // the models share the global state of MontiCore
        final ProcessModelLoader loader = new ProcessModelLoader();
        if (!folder.getValue().isEmpty()) {
          loader.withSymbolPath(folder.getValue().toArray(new Path[0])).withDefaultImport(
              DEFAULT_TYPES);
        }
        final ProcessEngine engine = new ProcessEngine(loader, new InMemoryBPMNStateStore(),
            new TimerCalculator());
        final BPMNDefinition definition;
        try {
          definition = engine.deployFile(file);
        }
        catch (ProcessDeploymentException e) {
          if (e.getMessage().contains("0xWFE0208")) {
            refusedForNames.add(file.getFileName() + ": " + e.getMessage());
          }
          continue;
        }
        deployed++;
        assertEquals(List.of(), sharedNames(engine, definition.getId()), file.toString());
      }
    }
    assertEquals(List.of(), refusedForNames);
    assertTrue(deployed >= 150, "only " + deployed + " models were deployed");
  }
  
  /** @return the model files of a folder, in the order of their names */
  protected static List<Path> modelsIn(final Path folder) {
    try (
        Stream<Path> files = Files.list(folder)
    ) {
      return files.filter(file -> file.getFileName().toString().endsWith(".wfm")).sorted().collect(
          Collectors.toList());
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
  
}
