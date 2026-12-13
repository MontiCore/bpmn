/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.bpmn.collectors.WorkflowCollectors;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTConstantsWorkflow;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTGatewayType;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFCallActivity;
import de.monticore.bpmn.workflow._ast.ASTWFDataObject;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerCompensate;
import de.monticore.bpmn.workflow._ast.ASTWFGateway;
import de.monticore.bpmn.workflow._ast.ASTWFInlineGateway;
import de.monticore.bpmn.workflow._ast.ASTWFLane;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWFSubProcess;
import de.monticore.bpmn.workflow._ast.ASTWFTask;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.interpreter.frames.MIFrame;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.symbols.basicsymbols.interpreter.frames.MIFrameLayoutForBasicSymbols;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types.check.SymTypeExpressionFactory;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What does not change while a process runs: its flow nodes in the order the interpreter considers
 * them, the level each node is on, the names that identify the nodes, and where the state of an
 * instance lies in a frame.
 *
 * <p>The layout is derived from the process once, by {@link WorkflowInterpreter}, before any
 * calculation is built. It collects the nodes and declares one slot of the frame for everything an
 * instance has to remember:
 * <ul>
 * <li>per data object its value and whether it has one, cf. {@link DataPlace},
 * <li>per sequence flow the number of its tokens and when the first one arrived, cf.
 * {@link TokenPlace},
 * <li>per activity whether it is running and its completed iterations, cf. {@link ActivityPlace},
 * <li>per event whether it is waiting, cf. {@link EventPlace},
 * <li>one counter that hands out sequence numbers.
 * </ul>
 * The getters and setters of the slots are built here, once. All instances of the process share
 * the layout, each instance has a {@link ProcessFrame} of its own.
 *
 * <p>The layout itself does not change, but it is also where an instance is looked at and changed
 * as a whole: the class holds the operations on a frame that need all places of the process, i.e.,
 * listing the tokens, the running activities and the waiting events in their order, telling whether
 * an instance has been touched or is finished, printing its configuration, and clearing it when it
 * is terminated or fails, cf. the section "The configuration of an instance". What concerns one
 * place is in the class of that place.
 */
public class ProcessLayout {
  
  protected static final String NO_GATEWAY = "'%s' is no gateway.";
  
  protected final ASTWFProcess process;
  
  /** The layout of the frames of the instances; the slots are declared into it. */
  protected final MIFrameLayoutForBasicSymbols frameLayout;
  
  /** All flow nodes of the process including those of its sub-processes, in model order. */
  protected final List<ASTFlowElement> nodes = new ArrayList<>();
  
  /** Maps a node inside a sub-process to that sub-process; nodes of the process are absent. */
  protected final Map<ASTFlowElement, ASTWFSubProcess> scopes = new IdentityHashMap<>();
  
  /** Maps a boundary event to the activity it is attached to. */
  protected final Map<ASTWFEvent, ASTWFActivity> boundaryOwners = new LinkedHashMap<>();
  
  /** The names that identify the nodes within the process, e.g., {@code Shipping.Pack}. */
  protected final Map<ASTFlowElement, String> qualifiedNames = new IdentityHashMap<>();
  
  /** The data objects of the process, i.e., the variables that expressions may refer to. */
  protected final List<VariableSymbol> variables = new ArrayList<>();
  
  protected final Map<VariableSymbol, DataPlace> dataPlaces = new LinkedHashMap<>();
  
  protected final Map<SequenceFlow, TokenPlace> tokenPlaces = new LinkedHashMap<>();
  
  protected final Map<ASTWFActivity, ActivityPlace> activityPlaces = new LinkedHashMap<>();
  
  protected final Map<ASTWFEvent, EventPlace> eventPlaces = new LinkedHashMap<>();
  
  /** The type of the slots that count, created once per layout. */
  protected final SymTypeExpression intType;
  
  /** The type of the slots that hold a flag, created once per layout. */
  protected final SymTypeExpression booleanType;
  
  /**
   * The source of the sequence numbers of an instance. It is never reset as long as a frame lives;
   * a frame that is rebuilt from stored state counts from the beginning again.
   */
  protected final IntSlot counter;
  
  protected final TokenPlace[] allTokenPlaces;
  
  protected final ActivityPlace[] allActivityPlaces;
  
  protected final EventPlace[] allEventPlaces;
  
  /**
   * The places of the activities that the environment completes: all activities but the
   * sub-processes whose inner flow the interpreter executes.
   */
  protected final ActivityPlace[] openActivityPlaces;
  
  /**
   * The boundary events that the environment may trigger while their activity is running, i.e.,
   * all but compensation events, in the order of {@link #boundaryOwners}.
   */
  protected final EventPlace[] enabledBoundaryEvents;
  
  /** The places of the activities that {@link #enabledBoundaryEvents} are attached to. */
  protected final ActivityPlace[] enabledBoundaryOwners;
  
  /**
   * @param process the process
   * @param frameLayout the layout of the frame that the calculations are built for; the slots of
   * the process are declared into it
   */
  public ProcessLayout(final ASTWFProcess process, final MIFrameLayoutForBasicSymbols frameLayout) {
    this.process = checkNotNull(process);
    this.frameLayout = checkNotNull(frameLayout);
    this.intType = SymTypeExpressionFactory.createPrimitive("int");
    this.booleanType = SymTypeExpressionFactory.createPrimitive("boolean");
    
    collectFlowNodes(process.getFlowElementList(), null);
    collectInlineGateways();
    declareDataObjects();
    this.counter = declareInt("sequenceCounter");
    declareControlFlow();
    this.allTokenPlaces = tokenPlaces.values().toArray(TokenPlace[]::new);
    this.allActivityPlaces = activityPlaces.values().toArray(ActivityPlace[]::new);
    this.allEventPlaces = eventPlaces.values().toArray(EventPlace[]::new);
    this.openActivityPlaces = activityPlaces.values().stream().filter(place -> !isExecutedInside(
        place.getActivity())).toArray(ActivityPlace[]::new);
    final List<ASTWFEvent> enabled = boundaryOwners.keySet().stream().filter(
        event -> !isCompensation(event)).toList();
    this.enabledBoundaryEvents = enabled.stream().map(eventPlaces::get).toArray(EventPlace[]::new);
    this.enabledBoundaryOwners = enabled.stream().map(event -> activityPlaces.get(boundaryOwners
        .get(event))).toArray(ActivityPlace[]::new);
  }
  
  public ASTWFProcess getProcess() { return process; }
  
  public MIFrameLayoutForBasicSymbols getFrameLayout() { return frameLayout; }
  
  /** @return all flow nodes of the process, in the order the interpreter considers them */
  public List<ASTFlowElement> getNodes() {
    return Collections.unmodifiableList(nodes);
  }
  
  /** @return the data objects of the process that are available as interpreter variables */
  public List<VariableSymbol> getVariableSymbols() {
    return Collections.unmodifiableList(variables);
  }
  
  /** @return the boundary events of the process and the activity each one is attached to */
  public Map<ASTWFEvent, ASTWFActivity> getBoundaryOwners() {
    return Collections.unmodifiableMap(boundaryOwners);
  }
  
  /** @return the sub-process that directly contains the node, empty for nodes of the process */
  public Optional<ASTWFSubProcess> getScope(final ASTFlowElement node) {
    return Optional.ofNullable(scopes.get(node));
  }
  
  /**
   * The name that identifies a node within the process. A node of the process itself is identified
   * by its name, a node inside a sub-process is prefixed with the names of the sub-processes around
   * it, as it is in the model: {@code Shipping.Pack}.
   *
   * @param node a node of this process
   * @return its qualified name
   */
  public String getQualifiedName(final ASTFlowElement node) {
    return qualifiedNames.getOrDefault(node, node.getName());
  }
  
  /* ======================================================================
   * Setup: the flow nodes
   * ====================================================================== */
  
  /**
   * Collects the flow nodes of one level and, recursively, of the sub-processes on it. Lanes only
   * group nodes, they do not form a level of their own.
   *
   * @param elements the elements of the level
   * @param scope the sub-process that forms the level, {@code null} for the process itself
   */
  protected void collectFlowNodes(final List<ASTFlowElement> elements,
      final ASTWFSubProcess scope) {
    for (ASTFlowElement element : elements) {
      if (element instanceof ASTWFLane lane) {
        collectFlowNodes(lane.getFlowElementList(), scope);
      }
      else if (element instanceof ASTWFActivity activity) {
        final ASTWFSubProcess inner = activity instanceof ASTWFSubProcess
            ? (ASTWFSubProcess) activity : null;
        addNode(activity, scope, scope);
        for (ASTWFEvent boundaryEvent : boundaryEventsOf(activity)) {
          // the boundary event of a sub-process is declared in it but belongs to the level around
          addNode(boundaryEvent, scope, inner != null ? inner : scope);
          boundaryOwners.put(boundaryEvent, activity);
        }
        if (inner != null) {
          collectFlowNodes(inner.getFlowElementList(), inner);
        }
      }
      else if (element instanceof ASTWFEvent || element instanceof ASTWFGateway) {
        addNode(element, scope, scope);
      }
    }
  }
  
  /** Inline gateways are no elements of a level, they are only reachable via the flows. */
  protected void collectInlineGateways() {
    for (int i = 0; i < nodes.size(); i++) {
      final ASTFlowElement node = nodes.get(i);
      final List<SequenceFlow> flows = new ArrayList<>(node.getOutgoingsList());
      flows.addAll(node.getIncomingsList());
      for (SequenceFlow flow : flows) {
        for (ASTFlowElement neighbor : List.of(flow.getSource(), flow.getTarget())) {
          if (neighbor instanceof ASTWFInlineGateway && !qualifiedNames.containsKey(neighbor)) {
            addNode(neighbor, scopes.get(node), scopes.get(node));
          }
        }
      }
    }
  }
  
  /**
   * Adds a flow node to the nodes of the process.
   *
   * @param node the flow node
   * @param scope the sub-process on whose level the node lies, {@code null} for the process itself
   * @param namespace the sub-process whose qualified name prefixes the name of the node,
   * {@code null} for none
   */
  protected void addNode(final ASTFlowElement node, final ASTWFSubProcess scope,
      final ASTWFSubProcess namespace) {
    nodes.add(node);
    if (scope != null) {
      scopes.put(node, scope);
    }
    qualifiedNames.put(node, namespace == null ? node.getName() : getQualifiedName(namespace) + "."
        + node.getName());
  }
  
  /** @return the boundary events that are attached to the activity, in the order of the model */
  protected List<ASTWFEvent> boundaryEventsOf(final ASTWFActivity activity) {
    if (activity instanceof ASTWFTask task) {
      return task.getBoundaryEventList();
    }
    if (activity instanceof ASTWFSubProcess subProcess) {
      return subProcess.getBoundaryEventList();
    }
    if (activity instanceof ASTWFCallActivity callActivity) {
      return callActivity.getBoundaryEventList();
    }
    return List.of();
  }
  
  /* ======================================================================
   * Setup: the slots of the frame
   * ====================================================================== */
  
  /** Declares one slot per data object of the process and one that tells whether it has a value. */
  protected void declareDataObjects() {
    for (ASTWFDataObject dataObject : WorkflowCollectors.toDataObjectsLocal(process)) {
      if (!dataObject.isPresentSymbol()) {
        continue;
      }
      final VariableSymbol symbol = dataObject.getSymbol();
      if (symbol.getType() == null) {
        Log.warn("0xWFM9200 No type for data object '" + symbol.getName()
            + "'; it is not available in the interpreter. Has the symbol table been completed?");
        continue;
      }
      frameLayout.declareVariable(symbol);
      final VariableSymbol assigned = declare("assigned(" + symbol.getName() + ")", booleanType);
      variables.add(symbol);
      dataPlaces.put(symbol, new DataPlace(symbol, frameLayout.getVariableGetter(symbol)
          .asCalculationValue(), frameLayout.getVariableSetter(symbol), frameLayout
              .getVariableGetter(assigned).asCalculationBoolean(), frameLayout.getVariableSetter(
                  assigned).asSetterBoolean()));
    }
  }
  
  /**
   * Declares the slots of the token game: for every sequence flow of a node, for every activity
   * and for every event, whatever its kind. So the frame can hold every state that can be written
   * into it when an instance is restored.
   */
  protected void declareControlFlow() {
    for (ASTFlowElement node : nodes) {
      final List<SequenceFlow> flows = new ArrayList<>(node.getOutgoingsList());
      flows.addAll(node.getIncomingsList());
      for (SequenceFlow flow : flows) {
        if (!tokenPlaces.containsKey(flow)) {
          final String key = getQualifiedName(flow.getSource()) + "->" + getQualifiedName(flow
              .getTarget());
          tokenPlaces.put(flow, new TokenPlace(flow, declareInt("tokens(" + key + ")"), declareInt(
              "firstToken(" + key + ")"), counter));
        }
      }
      final String name = getQualifiedName(node);
      if (node instanceof ASTWFActivity activity) {
        activityPlaces.put(activity, new ActivityPlace(activity, declareInt("running(" + name
            + ")"), declareInt("iterations(" + name + ")"), counter));
      }
      else if (node instanceof ASTWFEvent event) {
        eventPlaces.put(event, new EventPlace(event, declareInt("waiting(" + name + ")"), counter));
      }
    }
  }
  
  protected IntSlot declareInt(final String name) {
    final VariableSymbol symbol = declare(name, intType);
    return new IntSlot(frameLayout.getVariableGetter(symbol).asCalculationInt(), frameLayout
        .getVariableSetter(symbol).asSetterInt());
  }
  
  /**
   * Declares a slot for state that has no symbol in the model. Its symbol is in no scope, so no
   * expression of the model can refer to it.
   */
  protected VariableSymbol declare(final String name, final SymTypeExpression type) {
    final VariableSymbol symbol = WorkflowMill.variableSymbolBuilder().setName(name).setType(type)
        .build();
    frameLayout.declareVariable(symbol);
    return symbol;
  }
  
  /* ======================================================================
   * The places
   * ====================================================================== */
  
  public boolean isPresentDataPlace(final VariableSymbol variable) {
    return dataPlaces.containsKey(variable);
  }
  
  public DataPlace getDataPlace(final VariableSymbol variable) {
    checkArgument(dataPlaces.containsKey(variable), "VariableSymbol %s had not been registered"
        + " in any (accessible) scope.", variable.getFullName());
    return dataPlaces.get(variable);
  }
  
  public boolean isPresentTokenPlace(final SequenceFlow flow) {
    return tokenPlaces.containsKey(flow);
  }
  
  public TokenPlace getTokenPlace(final SequenceFlow flow) {
    checkArgument(tokenPlaces.containsKey(flow), "'%s' is no sequence flow of the process '%s'.",
        flow.getName(), process.getName());
    return tokenPlaces.get(flow);
  }
  
  /** @return the places of the flows, in the order of the flows */
  public TokenPlace[] getTokenPlaces(final List<SequenceFlow> flows) {
    return flows.stream().map(this::getTokenPlace).toArray(TokenPlace[]::new);
  }
  
  public boolean isPresentActivityPlace(final ASTWFActivity activity) {
    return activityPlaces.containsKey(activity);
  }
  
  public ActivityPlace getActivityPlace(final ASTWFActivity activity) {
    checkArgument(activityPlaces.containsKey(activity), "'%s' is no activity of the process '%s'.",
        activity.getName(), process.getName());
    return activityPlaces.get(activity);
  }
  
  public boolean isPresentEventPlace(final ASTWFEvent event) {
    return eventPlaces.containsKey(event);
  }
  
  public EventPlace getEventPlace(final ASTWFEvent event) {
    checkArgument(eventPlaces.containsKey(event), "'%s' is no event of the process '%s'.", event
        .getName(), process.getName());
    return eventPlaces.get(event);
  }
  
  /** @return the places of all activities of the process and of its sub-processes */
  public ActivityPlace[] getActivityPlaces() {
    return allActivityPlaces.clone();
  }
  
  /** @return the places of all events of the process and of its sub-processes */
  public EventPlace[] getEventPlaces() {
    return allEventPlaces.clone();
  }
  
  /** @return the places of the flows whose source lies inside the sub-process */
  public TokenPlace[] getTokenPlacesInside(final ASTWFSubProcess subProcess) {
    return tokenPlaces.values().stream().filter(place -> isInside(place.getFlow().getSource(),
        subProcess)).toArray(TokenPlace[]::new);
  }
  
  /** @return the places of the activities inside the sub-process */
  public ActivityPlace[] getActivityPlacesInside(final ASTWFSubProcess subProcess) {
    return activityPlaces.values().stream().filter(place -> isInside(place.getActivity(),
        subProcess)).toArray(ActivityPlace[]::new);
  }
  
  /** @return the places of the events inside the sub-process */
  public EventPlace[] getEventPlacesInside(final ASTWFSubProcess subProcess) {
    return eventPlaces.values().stream().filter(place -> isInside(place.getEvent(), subProcess))
        .toArray(EventPlace[]::new);
  }
  
  /**
   * @param flow an incoming flow of the merge
   * @param merge an inclusive merge
   * @return the places of the flows from whose target a token can still get onto the flow without
   * passing the merge; a token on such a flow is on its way to that target. The flows into the
   * merge itself are left out.
   */
  public TokenPlace[] getTokenPlacesReaching(final SequenceFlow flow, final ASTFlowElement merge) {
    final Set<SequenceFlow> flows = Set.of(flow);
    return tokenPlaces.values().stream().filter(place -> place.getFlow().getTarget() != merge
        && reaches(place.getFlow().getTarget(), flows, merge)).toArray(TokenPlace[]::new);
  }
  
  /**
   * @param flow an incoming flow of the merge
   * @param merge an inclusive merge
   * @return the places of the activities from which a token can still get onto the flow without
   * passing the merge
   */
  public ActivityPlace[] getActivityPlacesReaching(final SequenceFlow flow,
      final ASTFlowElement merge) {
    final Set<SequenceFlow> flows = Set.of(flow);
    return activityPlaces.values().stream().filter(place -> reaches(place.getActivity(), flows,
        merge)).toArray(ActivityPlace[]::new);
  }
  
  /**
   * @param flow an incoming flow of the merge
   * @param merge an inclusive merge
   * @return the places of the events from which a token can still get onto the flow without
   * passing the merge
   */
  public EventPlace[] getEventPlacesReaching(final SequenceFlow flow, final ASTFlowElement merge) {
    final Set<SequenceFlow> flows = Set.of(flow);
    return eventPlaces.values().stream().filter(place -> reaches(place.getEvent(), flows, merge))
        .toArray(EventPlace[]::new);
  }
  
  /* ======================================================================
   * Static properties of the nodes
   * ====================================================================== */
  
  /**
   * @param scope a sub-process, {@code null} for the process itself
   * @return the nodes of that level, in node order
   */
  public List<ASTFlowElement> getLevel(final ASTWFSubProcess scope) {
    return nodes.stream().filter(node -> scopes.get(node) == scope).toList();
  }
  
  /** @return whether the activity is a sub-process whose inner flow the interpreter executes */
  public boolean isExecutedInside(final ASTWFActivity activity) {
    return activity instanceof ASTWFSubProcess && scopes.containsValue(activity);
  }
  
  /** @return whether the node lies inside the sub-process, directly or in a nested one */
  public boolean isInside(final ASTFlowElement node, final ASTWFSubProcess subProcess) {
    for (ASTWFSubProcess scope = scopes.get(node); scope != null; scope = scopes.get(scope)) {
      if (scope == subProcess) {
        return true;
      }
    }
    return false;
  }
  
  /** @return whether the activity only exists to compensate another one */
  public boolean isCompensationHandler(final ASTFlowElement node) {
    if (!(node instanceof ASTWFActivity activity)) {
      return false;
    }
    if (activity.isPresentSymbol() && activity.getSymbol().isCompensating()) {
      return true;
    }
    return boundaryOwners.keySet().stream().anyMatch(event -> event.isPresentCompensationHandler()
        && event.getCompensationHandler().getActivity().equals(activity.getName()));
  }
  
  /** @return whether the event is triggered by a compensation */
  public boolean isCompensation(final ASTWFEvent event) {
    return event.isPresentTrigger() && event.getTrigger() instanceof ASTWFEventTriggerCompensate;
  }
  
  /** @return whether the node is a gateway, named or inline */
  public boolean isGateway(final ASTFlowElement node) {
    return node instanceof ASTWFGateway || node instanceof ASTWFInlineGateway;
  }
  
  /**
   * @param node a gateway, named or inline
   * @return its type
   */
  public ASTGatewayType gatewayType(final ASTFlowElement node) {
    checkArgument(isGateway(node), NO_GATEWAY, node.getName());
    return node instanceof ASTWFGateway gateway ? gateway.getType() : ((ASTWFInlineGateway) node)
        .getType();
  }
  
  /**
   * @param node a gateway, named or inline
   * @return whether it merges its incoming flows
   */
  public boolean isMerging(final ASTFlowElement node) {
    checkArgument(isGateway(node), NO_GATEWAY, node.getName());
    final int direction = node instanceof ASTWFGateway gateway ? gateway.getDirection()
        : ((ASTWFInlineGateway) node).getDirection();
    return direction == ASTConstantsWorkflow.MERGE;
  }
  
  /** @return the number of branches a complex merge waits for, if the model states one */
  public OptionalInt getActivationCount(final ASTFlowElement node) {
    if (node instanceof ASTWFGateway gateway && gateway.isPresentActivationCount()) {
      return OptionalInt.of(gateway.getActivationCount().getValue());
    }
    return OptionalInt.empty();
  }
  
  /**
   * Follows the flows of the process, which do not change while it runs. So from where a flow can
   * be reached is decided once, when the calculations are built.
   *
   * @return whether a token at the node can get onto one of the flows without passing the merge
   */
  public boolean reaches(final ASTFlowElement from, final Set<SequenceFlow> flows,
      final ASTFlowElement merge) {
    final Set<ASTFlowElement> visited = new LinkedHashSet<>();
    final Deque<ASTFlowElement> open = new ArrayDeque<>();
    open.add(from);
    while (!open.isEmpty()) {
      final ASTFlowElement node = open.poll();
      if (node == merge || !visited.add(node)) {
        continue;
      }
      final List<SequenceFlow> outgoing = new ArrayList<>(node.getOutgoingsList());
      // an activity may also be left via its boundary events
      boundaryOwners.forEach((event, owner) -> {
        if (owner == node) {
          outgoing.addAll(event.getOutgoingsList());
        }
      });
      for (SequenceFlow flow : outgoing) {
        if (flows.contains(flow)) {
          return true;
        }
        open.add(flow.getTarget());
      }
    }
    return false;
  }
  
  /* ======================================================================
   * The configuration of an instance
   * ====================================================================== */
  
  /** @return one entry per token, grouped by flow, the flows in the order they got a token */
  public List<SequenceFlow> getTokens(final MIFrame frame) {
    final List<SequenceFlow> result = new ArrayList<>();
    for (TokenPlace place : TokenPlace.marked(frame, allTokenPlaces)) {
      result.addAll(Collections.nCopies(place.countTokens(frame), place.getFlow()));
    }
    return result;
  }
  
  /** @return the activities that are running, in the order they started */
  public Set<ASTWFActivity> getRunning(final MIFrame frame) {
    final Set<ASTWFActivity> result = new LinkedHashSet<>();
    ActivityPlace.running(frame, allActivityPlaces).forEach(place -> result.add(place
        .getActivity()));
    return result;
  }
  
  /** @return the events that are waiting for their trigger, in the order they began to wait */
  public Set<ASTWFEvent> getWaiting(final MIFrame frame) {
    final Set<ASTWFEvent> result = new LinkedHashSet<>();
    EventPlace.waiting(frame, allEventPlaces).forEach(place -> result.add(place.getEvent()));
    return result;
  }
  
  /**
   * @return the running activities that the environment has to complete, in the order they
   * started; a sub-process whose inner flow is executed completes on its own and is left out. They
   * are the first part of what may be signalled, cf.
   * {@link ProcessInterpreter#getEnabledSignals(ProcessFrame)}.
   */
  public List<ASTWFActivity> getOpenActivities(final MIFrame frame) {
    return ActivityPlace.running(frame, openActivityPlaces).stream().map(ActivityPlace::getActivity)
        .toList();
  }
  
  /**
   * @return the boundary events that the environment may trigger, i.e., those of the running
   * activities except compensation events, in the order of {@link #getBoundaryOwners()}. They are
   * the third part of what may be signalled, cf.
   * {@link ProcessInterpreter#getEnabledSignals(ProcessFrame)}.
   */
  public List<ASTWFEvent> getEnabledBoundaryEvents(final MIFrame frame) {
    final List<ASTWFEvent> result = new ArrayList<>();
    for (int i = 0; i < enabledBoundaryEvents.length; i++) {
      if (enabledBoundaryOwners[i].isRunning(frame)) {
        result.add(enabledBoundaryEvents[i].getEvent());
      }
    }
    return result;
  }
  
  /** @return whether the token game of the instance has ever been played or written */
  public boolean isTouched(final ProcessFrame frame) {
    if (counter.get(frame) != 0 || frame.isTerminated() || frame.isFailed() || !frame.getThrown()
        .isEmpty()) {
      return true;
    }
    for (ActivityPlace place : allActivityPlaces) {
      if (place.getIterations(frame) != 0) {
        return true;
      }
    }
    return false;
  }
  
  /**
   * @return whether the instance has ended: it has been terminated or has failed, or nothing is
   * left in it, i.e., no token, no running activity and no waiting event
   */
  public boolean isFinished(final ProcessFrame frame) {
    if (frame.isTerminated() || frame.isFailed()) {
      return true;
    }
    for (TokenPlace place : allTokenPlaces) {
      if (place.hasToken(frame)) {
        return false;
      }
    }
    for (ActivityPlace place : allActivityPlaces) {
      if (place.isRunning(frame)) {
        return false;
      }
    }
    for (EventPlace place : allEventPlaces) {
      if (place.isWaiting(frame)) {
        return false;
      }
    }
    return true;
  }
  
  /** Kills the instance: all tokens are removed, nothing can be triggered anymore. */
  public void terminate(final ProcessFrame frame) {
    clear(frame);
    frame.setTerminated();
  }
  
  /**
   * Ends the instance abnormally: all tokens are removed, nothing can be triggered anymore.
   *
   * @param frame the frame of the instance
   * @param reason why the instance cannot continue
   */
  public void fail(final ProcessFrame frame, final String reason) {
    clear(frame);
    frame.setFailure(reason);
  }
  
  /**
   * Removes the tokens, the running activities, the waiting events and the iteration counters.
   * The events that occurred, the trace and the data objects stay.
   */
  protected void clear(final MIFrame frame) {
    for (TokenPlace place : allTokenPlaces) {
      place.removeAllTokens(frame);
    }
    for (ActivityPlace place : allActivityPlaces) {
      place.removeRunning(frame);
      place.resetIterations(frame);
    }
    for (EventPlace place : allEventPlaces) {
      place.removeWaiting(frame);
    }
  }
  
  /**
   * @return the configuration of the instance as one line of text: the tokens, the running
   * activities and the waiting events by their names, and whether the instance has been terminated
   * or has failed. The message of a refused event shows it.
   */
  public String printState(final ProcessFrame frame) {
    return "BPMNState[tokens=" + getTokens(frame).stream().map(SequenceFlow::getName).collect(
        Collectors.joining(", ")) + "; running=" + getRunning(frame).stream().map(
            ASTWFActivity::getName).collect(Collectors.joining(", ")) + "; waiting=" + getWaiting(
                frame).stream().map(ASTWFEvent::getName).collect(Collectors.joining(", ")) + (frame
                    .isTerminated() ? "; TERMINATED" : "") + (frame.isFailed() ? "; FAILED" : "")
        + "]";
  }
  
}
