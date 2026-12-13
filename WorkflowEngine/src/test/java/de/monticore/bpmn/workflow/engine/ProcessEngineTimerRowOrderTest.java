/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import java.util.List;

/**
 * The scenarios of {@link ProcessEngineTimerJobTest} over stores that return their rows in an
 * arbitrary order, cf. {@link ProcessEngineRowOrderTest}. The scenarios with deadlines that are
 * due at the same time run over a store per seed; the other ones over the store of the first seed.
 */
public class ProcessEngineTimerRowOrderTest extends ProcessEngineTimerJobTest {
  
  @Override
  protected List<BPMNStateStore> newStores() {
    return shufflingStores();
  }
  
}
