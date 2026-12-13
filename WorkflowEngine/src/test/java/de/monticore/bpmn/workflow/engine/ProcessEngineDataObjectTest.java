/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Data objects whose type is defined by a class diagram: the scenarios of {@code DataObjectTest} of
 * the existing engine. The existing engine stores a map of attributes as JSON and an object of the
 * application as a reference that a resolver looks up. The new engine does neither: every object is
 * held by reference, a map as well. The scenarios that are about JSON and the resolver are
 * therefore replaced by what corresponds to them here.
 */
public class ProcessEngineDataObjectTest extends AbstractProcessEngineTest {
  
  /** The class diagram OrderToDelivery is available as a symbol file next to the examples. */
  protected static final Path SYMBOLS = Path.of("examples");
  
  protected static final String STOCK =
      """
          import de.monticore.bpmn.cds.OrderToDelivery.*;
          
          process Stock {
            data order : Order;
            data checker : InventoryAvailabilityChecker;
          
            start event Start;
            task Count;
            split xor Available;
            task Ship;
            task Reorder;
            task Insure;
            merge xor Join;
            end event Done;
          
            Start -> Count -> Available;
            Available -> [checker.allProductsAvailable && order.numberOfOrderedProducts > 0] Ship -> Join;
            Available -> [order.checker.allProductsAvailable && order.totalCost > 1000.0] Insure
              -> Join;
            Available -> [_] Reorder -> Join;
            Join -> Done;
          }
          """;
  
  /** A process with a text as a data object, for the scenario about texts. */
  protected static final String REMARK = """
      process Remark {
        data remark : String;
        start event Start;
        task Read;
        end event Done;
        Start -> Read -> Done;
      }
      """;
  
  protected static Map<String, Object> order(final int products, final double cost,
      final boolean available) {
    final Map<String, Object> order = new LinkedHashMap<>();
    order.put("orderID", "O-1");
    order.put("numberOfOrderedProducts", products);
    order.put("totalCost", cost);
    order.put("checker", Map.of("allProductsAvailable", available));
    return order;
  }
  
  @Test
  public void testConditionsReadAttributesOfObjectsGivenAsPlainData() {
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    
    BPMNInstance instance = engine.start("Stock", Map.of("order", order(2, 50.0, false), "checker",
        Map.of("allProductsAvailable", true)));
    instance = engine.completeTask(instance.getInstanceId(), "Count");
    assertEquals(List.of("Ship"), engine.getEnabledSignals(instance.getInstanceId()));
    
    // the object changes with the task: nothing is ordered anymore, nested attribute and double
    instance = engine.start("Stock", Map.of("order", order(2, 50.0, false), "checker", Map.of(
        "allProductsAvailable", true)));
    instance = engine.completeTask(instance.getInstanceId(), "Count", Map.of("order", order(0,
        5000.0, true)));
    assertEquals(List.of("Insure"), engine.getEnabledSignals(instance.getInstanceId()));
    
    instance = engine.start("Stock", Map.of("order", order(1, 1.0, false), "checker", Map.of(
        "allProductsAvailable", false)));
    instance = engine.completeTask(instance.getInstanceId(), "Count");
    assertEquals(List.of("Reorder"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  /** Replaces {@code testPlainDataIsStoredWithTheInstance}: a map is not turned into JSON. */
  @Test
  public void testAMapIsHeldByReferenceWithTheInstance() {
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    final Map<String, Object> order = order(2, 50.0, true);
    final BPMNInstance instance = engine.start("Stock", Map.of("order", order, "checker", Map.of(
        "allProductsAvailable", true)));
    
    // the value of the instance refers to the object, and it has no other part
    final BPMNValue stored = value(instance, "order");
    assertSame(order, stored.getObjectVal().orElseThrow());
    assertTrue(stored.getBooleanVal().isEmpty() && stored.getIntVal().isEmpty() && stored
        .getDoubleVal().isEmpty() && stored.getStringVal().isEmpty());
    // the store keeps the reference as well: what it hands out refers to the same object
    assertSame(order, value(engine.findInstance(instance.getInstanceId()).orElseThrow(), "order")
        .getObjectVal().orElseThrow());
    
    // nothing converted the object on its way: the number is the Integer it was
    final Object read = engine.getVariables(instance.getInstanceId()).get("order");
    assertSame(order, read);
    assertEquals(2, ((Map<?, ?>) read).get("numberOfOrderedProducts"));
  }
  
  /** Replaces {@code testTextsInPlainDataAreStoredAsTheyAre}: no escape sequences anywhere. */
  @Test
  public void testTextsAreStoredAsTheyAre() {
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    engine.deploy(REMARK);
    final String text = "A&B <urgent> = 'O-1'";
    
    // a text inside an object of the application
    final Map<String, Object> order = order(2, 50.0, true);
    order.put("orderID", text);
    final BPMNInstance stock = engine.start("Stock", Map.of("order", order, "checker", Map.of(
        "allProductsAvailable", true)));
    final Object read = engine.getVariables(stock.getInstanceId()).get("order");
    assertEquals(text, ((Map<?, ?>) read).get("orderID"));
    
    // a text as the value of a data object: it is a part of the value, character by character
    final BPMNInstance remark = engine.start("Remark", Map.of("remark", text));
    assertEquals(Optional.of(text), value(remark, "remark").getStringVal());
    assertTrue(value(remark, "remark").getObjectVal().isEmpty());
    final ProcessEngine restarted = new ProcessEngine(engine.getStore());
    assertEquals(text, restarted.getVariables(remark.getInstanceId()).get("remark"));
  }
  
  @Test
  public void testAMissingAttributeFailsTheStep() {
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    final BPMNInstance instance = engine.start("Stock", Map.of("order", order(2, 50.0, true),
        "checker", Map.of("somethingElse", true)));
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(instance.getInstanceId(), "Count"));
    assertTrue(e.getMessage().contains("allProductsAvailable"));
    assertEquals(List.of("Count"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  /** A class of the application; the engine does not know it and reads it via its getters. */
  public static class Checker {
    
    protected final String id;
    
    protected boolean available;
    
    public Checker(final String id, final boolean available) {
      this.id = id;
      this.available = available;
    }
    
    public String getId() { return id; }
    
    public boolean isAllProductsAvailable() { return available; }
    
    public void setAllProductsAvailable(final boolean available) { this.available = available; }
    
    public Optional<String> getComment() { return Optional.empty(); }
    
  }
  
  /**
   * The scenario of the same name of the existing engine, without the resolver: the instance holds
   * the reference itself.
   */
  @Test
  public void testObjectsOfTheApplicationAreStoredAsReferencesAndReadLive() {
    final Checker checker = new Checker("c-1", false);
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    
    BPMNInstance instance = engine.start("Stock", Map.of("order", order(2, 50.0, false), "checker",
        checker));
    // the engine keeps the reference, not a copy of the object
    assertSame(checker, value(instance, "checker").getObjectVal().orElseThrow());
    assertSame(checker, value(engine.findInstance(instance.getInstanceId()).orElseThrow(),
        "checker").getObjectVal().orElseThrow());
    
    // the application changes its object; the process sees the change in its next step
    checker.setAllProductsAvailable(true);
    instance = engine.completeTask(instance.getInstanceId(), "Count");
    assertEquals(List.of("Ship"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
  /**
   * Replaces {@code testAnObjectThatCannotBeStoredIsRejected}: there is no object that cannot be
   * stored anymore, an object of any class is held by reference.
   */
  @Test
  public void testAnObjectOfAnyClassIsAccepted() {
    final ProcessEngine engine = new ProcessEngine().withSymbolPath(SYMBOLS);
    engine.deploy(STOCK);
    
    final Checker checker = new Checker("c-1", true);
    final BPMNInstance instance = engine.start("Stock", Map.of("order", order(1, 1.0, true),
        "checker", checker));
    
    assertEquals(1, engine.getStore().findInstances().size());
    assertSame(checker, engine.getVariables(instance.getInstanceId()).get("checker"));
    engine.completeTask(instance.getInstanceId(), "Count");
    assertEquals(List.of("Ship"), engine.getEnabledSignals(instance.getInstanceId()));
  }
  
}
