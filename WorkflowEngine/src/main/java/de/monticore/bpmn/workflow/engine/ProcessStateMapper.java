/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.interpreter.ProcessFrame;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types3.SymTypeRelations;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueBoolean;
import de.monticore.values.MCValueDouble;
import de.monticore.values.MCValueInt;
import de.monticore.values.MCValueObject;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Translates between the frame of a process instance, on which the interpreter works, and the
 * objects of the class diagram {@code BPMNState}, in which the instance is stored.
 *
 * <p>This is what makes the state durable: a frame refers to the AST of the process, which only
 * exists in the memory of one JVM, while a stored instance must survive a restart. The mapper
 * therefore maps every AST object to a stable name of the model and back. Because the names come
 * from the model, a stored state stays readable in the database and can be inspected without the
 * engine.
 *
 * <p>An activity or an event is stored under its name, one inside a sub-process under its
 * qualified name, e.g., {@code Shipping.Pack}. When resolving, the plain name is accepted as well
 * as long as it is unique in the process. A sequence flow has no name in the model, it is stored
 * under the names of its ends, e.g., {@code Decision->Approve}. The value of a data object is
 * stored under the name of the data object, wherever that is declared. Such a name has to stand
 * for one element; {@link #getNameClashes()} tells whether that holds for the process.
 *
 * <p>The mapper is strict in both directions. What a stored instance names has to be a part of
 * the process, cf. {@link #check(BPMNInstance)}; nothing is left out when an instance is restored.
 * And a value is stored only if it comes back as the same value, cf.
 * {@link #toStateValue(String, Object)}; no number is stored as another number.
 *
 * <p>The events that occurred in an instance are not stored on their own. They are the entries of
 * the kind {@link BPMNLogKind#EVENT_OCCURRED} in the log of the instance, and the mapper restores
 * them from there. {@link #checkEvents(ProcessFrame, BPMNInstance)} makes sure that the log really
 * yields them.
 *
 * <p>One mapper belongs to one interpreter, i.e., to one parsed process definition.
 */
public class ProcessStateMapper {
  
  protected final ProcessInterpreter interpreter;
  
  protected final Map<String, SequenceFlow> flowsByKey = new LinkedHashMap<>();
  
  protected final Map<String, ASTWFActivity> activitiesByName = new LinkedHashMap<>();
  
  protected final Map<String, ASTWFEvent> eventsByName = new LinkedHashMap<>();
  
  protected final Map<String, VariableSymbol> variablesByName = new LinkedHashMap<>();
  
  /** The names that stand for more than one element of the process, one message per name. */
  protected final List<String> nameClashes = new ArrayList<>();
  
  public ProcessStateMapper(final ProcessInterpreter interpreter) {
    this.interpreter = Objects.requireNonNull(interpreter);
    index();
  }
  
  public ProcessInterpreter getInterpreter() { return interpreter; }
  
  /**
   * Lists the data objects of the process whose type promises more than the state holds. A data
   * object of the type {@code long} holds a whole number in the range of {@code int} only, because
   * that is what the interpreter and the stored form hold; a value beyond it is refused.
   *
   * @return one message per affected data object, empty if there is none
   */
  public List<String> getLimitations() {
    final List<String> result = new ArrayList<>();
    for (VariableSymbol variable : variablesByName.values()) {
      if (SymTypeRelations.isLong(typeOf(variable))) {
        result.add("0xWFE0211 Data object '" + variable.getName() + "' of the type 'long' holds a"
            + " whole number in the range of int only, from " + Integer.MIN_VALUE + " to "
            + Integer.MAX_VALUE + "; a value beyond it is refused.");
      }
    }
    return result;
  }
  
  protected void index() {
    // an element inside a sub-process is also found by its plain name if no other element has it
    final Map<String, Integer> plainNames = new LinkedHashMap<>();
    for (ASTFlowElement node : interpreter.getNodes()) {
      if (node instanceof ASTWFActivity || node instanceof ASTWFEvent) {
        plainNames.merge(node.getName(), 1, Integer::sum);
      }
    }
    // what shares its stored name; a clash is found here and reported by getNameClashes()
    final Map<String, List<ASTFlowElement>> nodesByName = new LinkedHashMap<>();
    final Map<String, List<SequenceFlow>> flowsWithKey = new LinkedHashMap<>();
    for (ASTFlowElement node : interpreter.getNodes()) {
      final boolean unique = plainNames.getOrDefault(node.getName(), 0) == 1;
      if (node instanceof ASTWFActivity activity) {
        activitiesByName.put(nameOf(activity), activity);
        nodesByName.computeIfAbsent(nameOf(activity), name -> new ArrayList<>()).add(activity);
        if (unique) {
          activitiesByName.putIfAbsent(activity.getName(), activity);
        }
      }
      else if (node instanceof ASTWFEvent event) {
        eventsByName.put(nameOf(event), event);
        nodesByName.computeIfAbsent(nameOf(event), name -> new ArrayList<>()).add(event);
        if (unique) {
          eventsByName.putIfAbsent(event.getName(), event);
        }
      }
      for (SequenceFlow outgoing : node.getOutgoingsList()) {
        flowsByKey.put(flowKeyOf(outgoing), outgoing);
        addOnce(flowsWithKey.computeIfAbsent(flowKeyOf(outgoing), key -> new ArrayList<>()),
            outgoing);
      }
    }
    // a frame has a place for every flow that begins or ends at a node of the process
    for (ASTFlowElement node : interpreter.getNodes()) {
      for (SequenceFlow incoming : node.getIncomingsList()) {
        flowsByKey.putIfAbsent(flowKeyOf(incoming), incoming);
        addOnce(flowsWithKey.computeIfAbsent(flowKeyOf(incoming), key -> new ArrayList<>()),
            incoming);
      }
    }
    final Map<String, List<VariableSymbol>> variablesWithName = new LinkedHashMap<>();
    for (VariableSymbol variable : interpreter.getVariableSymbols()) {
      variablesByName.put(variable.getName(), variable);
      variablesWithName.computeIfAbsent(variable.getName(), name -> new ArrayList<>()).add(
          variable);
    }
    nodesByName.forEach((name, nodes) -> {
      if (nodes.size() > 1) {
        nameClashes.add("0xWFE0208 The name '" + name + "' stands for " + nodes.size()
            + " elements of the process '" + interpreter.getProcess().getName() + "': " + nodes
                .stream().map(this::describe).collect(Collectors.joining(", "))
            + ". The stored state names an activity or an event by this name, so it has to be"
            + " the name of one element; give the elements different names.");
      }
    });
    flowsWithKey.forEach((key, flows) -> {
      if (flows.size() > 1) {
        nameClashes.add("0xWFE0208 The name '" + key + "' stands for " + flows.size()
            + " sequence flows of the process '" + interpreter.getProcess().getName()
            + "'. The stored state names a sequence flow by the names of its ends, so no two"
            + " flows may have ends of the same names; give the elements at their ends different"
            + " names.");
      }
    });
    variablesWithName.forEach((name, variables) -> {
      if (variables.size() > 1) {
        nameClashes.add("0xWFE0208 The name '" + name + "' stands for " + variables.size()
            + " data objects of the process '" + interpreter.getProcess().getName() + "', at "
            + variables.stream().map(variable -> variable.getSourcePosition().toString()).collect(
                Collectors.joining(", ")) + ". The stored state and the application name a data"
            + " object by this name, so it has to be the name of one data object; give the data"
            + " objects different names.");
      }
    });
  }
  
  /** Adds an object to a list unless the list holds that very object already. */
  protected static <T> void addOnce(final List<T> list, final T element) {
    if (list.stream().noneMatch(known -> known == element)) {
      list.add(element);
    }
  }
  
  /** @return what kind of element a node is and where the model declares it, for a message */
  protected String describe(final ASTFlowElement node) {
    final String position = " at " + node.get_SourcePositionStart();
    if (node instanceof ASTWFEvent event && interpreter.getBoundaryOwners().containsKey(event)) {
      return "the boundary event of '" + nameOf(interpreter.getBoundaryOwners().get(event)) + "'"
          + position;
    }
    return (node instanceof ASTWFEvent ? "an event" : "an activity") + position;
  }
  
  /**
   * The stored state names a token, a deadline, a log entry and what may be signalled by the name
   * of an activity or of an event, cf. {@link #nameOf(ASTFlowElement)}, and a token on a sequence
   * flow by {@link #flowKeyOf(SequenceFlow)} and a value by the name of its data object. A state
   * can only be restored if every such name stands for one element. That does not hold for every
   * model that the front end accepts: the boundary events of two tasks of one level may have the
   * same name, and they have the same qualified name then; and so may a data object of a
   * sub-process and one of another sub-process or of the process.
   *
   * @return one message per name that stands for more than one element of the process, empty if
   * the state of every instance of the process can be stored and restored
   */
  public List<String> getNameClashes() { return Collections.unmodifiableList(nameClashes); }
  
  /** @return the name under which an activity or an event is stored */
  public String nameOf(final ASTFlowElement element) {
    return interpreter.getQualifiedName(element);
  }
  
  /**
   * The stable identity of a sequence flow of this process. A flow has no name in the model, so it
   * is identified by its end points; the ordinal disambiguates several flows between the same two
   * elements.
   *
   * @param flow the flow to identify
   * @return a key such as {@code Decision->Approve}
   */
  public String flowKeyOf(final SequenceFlow flow) {
    final String base = nameOf(flow.getSource()) + "->" + nameOf(flow.getTarget());
    int ordinal = 0;
    for (SequenceFlow sibling : flow.getSource().getOutgoingsList()) {
      if (sibling == flow) {
        break;
      }
      if (sibling.getTarget() == flow.getTarget()) {
        ordinal++;
      }
    }
    return ordinal == 0 ? base : base + "#" + ordinal;
  }
  
  /* ======================================================================
   * Frame to stored state
   * ====================================================================== */
  
  /**
   * Writes where an instance stands and the values of its data objects into its stored form: the
   * tokens and the values of the instance are replaced by what the frame holds. Its log, its
   * deadlines and its status are left as they are, they are not part of a frame.
   *
   * @param frame the frame of the instance
   * @param instance the stored form of the instance
   * @throws IllegalStateException if the frame holds something that the stored form cannot keep
   */
  public void capture(final ProcessFrame frame, final BPMNInstance instance) {
    checkIterations(frame);
    final List<BPMNToken> tokens = new ArrayList<>();
    int number = 0;
    for (SequenceFlow flow : interpreter.getTokens(frame)) {
      tokens.add(new BPMNToken(BPMNTokenKind.FLOW, flowKeyOf(flow), ++number, 0));
    }
    number = 0;
    for (ASTWFActivity activity : interpreter.getRunning(frame)) {
      tokens.add(new BPMNToken(BPMNTokenKind.ACTIVITY, nameOf(activity), ++number, interpreter
          .getIterations(frame, activity)));
    }
    number = 0;
    for (ASTWFEvent event : interpreter.getWaiting(frame)) {
      tokens.add(new BPMNToken(BPMNTokenKind.EVENT, nameOf(event), ++number, 0));
    }
    instance.setTokens(tokens);
    instance.setValues(captureValues(frame));
  }
  
  /**
   * The stored form keeps the iterations of an activity with its token, so only a running activity
   * can have some. The interpreter resets the counter when an activity stops running; an instance
   * for which that does not hold would come back differently and is not stored.
   */
  protected void checkIterations(final ProcessFrame frame) {
    for (ASTFlowElement node : interpreter.getNodes()) {
      if (node instanceof ASTWFActivity activity && !interpreter.isRunning(frame, activity)
          && interpreter.getIterations(frame, activity) != 0) {
        throw new IllegalStateException("0xWFE0204 The activity '" + nameOf(activity)
            + "' is not running but has " + interpreter.getIterations(frame, activity)
            + " completed iterations. Only a running activity is stored with its iterations.");
      }
    }
  }
  
  /**
   * @param frame the frame of an instance
   * @return the values of the data objects that count as assigned, in the order of the process
   * @throws IllegalStateException if a data object holds a number that the stored form cannot
   * hold unchanged, cf. {@link #toStateValue(String, Object)}
   */
  public List<BPMNValue> captureValues(final ProcessFrame frame) {
    final List<BPMNValue> values = new ArrayList<>();
    for (Map.Entry<VariableSymbol, MCValue> variable : interpreter.snapshotVariables(frame)
        .entrySet()) {
      final Object value = toJavaObject(variable.getValue());
      final Optional<String> reason = value == null ? Optional.empty() : notStorable(value);
      if (reason.isPresent()) {
        throw new IllegalStateException("0xWFE0210 The value '" + value + "' of the data object '"
            + variable.getKey().getName() + "' of the type '" + typeOf(variable.getKey()).print()
            + "' cannot be stored: " + reason.get());
      }
      values.add(toStateValue(variable.getKey().getName(), value));
    }
    return values;
  }
  
  /** @return the type of a data object in its normal form */
  protected SymTypeExpression typeOf(final VariableSymbol variable) {
    return SymTypeRelations.normalize(variable.getType());
  }
  
  /**
   * @param frame the frame of an instance
   * @return the values of the data objects that count as assigned, by their names, in the form in
   * which they would be read from the stored instance, cf. {@link #toJavaObject(BPMNValue)}
   */
  public Map<String, Object> readVariables(final ProcessFrame frame) {
    final Map<String, Object> values = new LinkedHashMap<>();
    for (BPMNValue value : captureValues(frame)) {
      values.put(value.getName(), toJavaObject(value));
    }
    return values;
  }
  
  /** @return the value of the interpreter as a plain Java object */
  public static Object toJavaObject(final MCValue value) {
    if (value == null || value.isVoid()) {
      return null;
    }
    if (value.isBoolean()) {
      return value.asBoolean();
    }
    if (value.isInt()) {
      return value.asInt();
    }
    if (value.isDouble()) {
      return value.asDouble();
    }
    return value.asNativeObject();
  }
  
  /**
   * Converts a plain Java value into the stored form of the value of a data object. A truth value,
   * a number and a text are stored as they are; every other object is an object of the application
   * and is not copied, the stored value refers to it.
   *
   * <p>A number is never stored as another number. The stored form has a part for a whole number
   * in the range of {@code int} and a part for a {@code double}; a number that neither of them
   * holds exactly, e.g., a {@code long} beyond the range of {@code int}, is refused.
   *
   * @param name the name of the data object
   * @param value its value, {@code null} if it counts as assigned but holds nothing
   * @return the stored form: a value with at most one part
   * @throws IllegalStateException if the value is a number that the stored form cannot hold
   * unchanged
   */
  public static BPMNValue toStateValue(final String name, final Object value) {
    final BPMNValue result = new BPMNValue(name);
    if (value == null) {
      return result;
    }
    final Optional<String> reason = notStorable(value);
    if (reason.isPresent()) {
      throw new IllegalStateException("0xWFE0210 The value '" + value + "' of the data object '"
          + name + "' cannot be stored: " + reason.get());
    }
    if (value instanceof Boolean bool) {
      result.setBooleanVal(Optional.of(bool));
    }
    else if (value instanceof Integer || value instanceof Long || value instanceof Short
        || value instanceof Byte) {
      result.setIntVal(toInt((Number) value));
    }
    else if (value instanceof Number number) {
      result.setDoubleVal(toDouble(number));
    }
    else if (value instanceof String || value instanceof Character) {
      result.setStringVal(Optional.of(String.valueOf(value)));
    }
    else {
      result.setObjectVal(Optional.of(value));
    }
    return result;
  }
  
  /**
   * @param value a value of a data object, not {@code null}
   * @return why the stored form cannot hold the value unchanged; empty if it can. Only a number
   * can be affected: a whole number of a class of Java beyond the range of {@code int}, and any
   * other number that is not exactly a {@code double}.
   */
  protected static Optional<String> notStorable(final Object value) {
    if (value instanceof Integer || value instanceof Long || value instanceof Short
        || value instanceof Byte) {
      return toInt((Number) value).isPresent() ? Optional.empty() : Optional.of(
          "the state holds a whole number only in the range of int, from " + Integer.MIN_VALUE
              + " to " + Integer.MAX_VALUE + ", and does not store another number in its place.");
    }
    if (value instanceof Number number) {
      return toDouble(number).isPresent() ? Optional.empty() : Optional.of(
          "the state holds a number of the class '" + value.getClass().getName()
              + "' as a double, and this one is not known to be a double exactly; the state does"
              + " not store another number in its place.");
    }
    return Optional.empty();
  }
  
  /**
   * @param number a number
   * @return the number as an {@code int} if that is the same number: a whole number in the range
   * of {@code int}. Empty for every other number, for a number that is not a number
   * ({@code NaN}), for the infinities, and for a number of a class other than {@code Byte},
   * {@code Short}, {@code Integer}, {@code Long}, {@code Float}, {@code Double},
   * {@code BigInteger} and {@code BigDecimal}, of which it is not known how it converts.
   */
  protected static Optional<Integer> toInt(final Number number) {
    if (number instanceof Integer || number instanceof Short || number instanceof Byte) {
      return Optional.of(number.intValue());
    }
    if (number instanceof Long whole) {
      return whole >= Integer.MIN_VALUE && whole <= Integer.MAX_VALUE ? Optional.of(whole
          .intValue()) : Optional.empty();
    }
    if (number instanceof Double || number instanceof Float) {
      // NaN is no whole number and the infinities are out of the range
      final double value = number.doubleValue();
      return value == Math.rint(value) && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE
          ? Optional.of((int) value) : Optional.empty();
    }
    if (number instanceof BigInteger big) {
      return big.bitLength() < Integer.SIZE ? Optional.of(big.intValue()) : Optional.empty();
    }
    if (number instanceof BigDecimal decimal) {
      try {
        return Optional.of(decimal.intValueExact());
      }
      catch (ArithmeticException e) {
        return Optional.empty(); // it has a fraction or is out of the range
      }
    }
    return Optional.empty();
  }
  
  /**
   * @param number a number
   * @return the number as a {@code double} if that is the same number; {@code NaN} and the
   * infinities are values of a {@code double}. Empty for a number that a {@code double} does not
   * hold exactly, e.g., a {@code long} beyond 2<sup>53</sup> that would be rounded, and for a
   * number of a class other than those of {@link #toInt(Number)}.
   */
  protected static Optional<Double> toDouble(final Number number) {
    if (number instanceof Double || number instanceof Float || number instanceof Integer
        || number instanceof Short || number instanceof Byte) {
      return Optional.of(number.doubleValue());
    }
    final BigDecimal exact;
    if (number instanceof Long whole) {
      exact = BigDecimal.valueOf(whole);
    }
    else if (number instanceof BigInteger big) {
      exact = new BigDecimal(big);
    }
    else if (number instanceof BigDecimal decimal) {
      exact = decimal;
    }
    else {
      return Optional.empty();
    }
    final double value = exact.doubleValue();
    return !Double.isInfinite(value) && new BigDecimal(value).compareTo(exact) == 0 ? Optional.of(
        value) : Optional.empty();
  }
  
  /**
   * @param value the stored form of the value of a data object
   * @return the value as a plain Java object: a {@code Boolean}, an {@code Integer}, a
   * {@code Double}, a {@code String} or the object of the application it refers to; {@code null}
   * if it has no part
   * @throws IllegalStateException if the value has more than one part
   */
  public static Object toJavaObject(final BPMNValue value) {
    final List<Object> parts = new ArrayList<>();
    value.getBooleanVal().ifPresent(parts::add);
    value.getIntVal().ifPresent(parts::add);
    value.getDoubleVal().ifPresent(parts::add);
    value.getStringVal().ifPresent(parts::add);
    value.getObjectVal().ifPresent(parts::add);
    if (parts.size() > 1) {
      throw new IllegalStateException("0xWFE0205 The stored value of the data object '" + value
          .getName() + "' has " + parts.size() + " parts; a value has at most one.");
    }
    return parts.isEmpty() ? null : parts.get(0);
  }
  
  /**
   * Makes sure that the log of an instance yields the events that occurred in it. The events are
   * stored only in the log, so restoring the instance has to lead to the list that the interpreter
   * holds after the call. If it would not, the instance would come back differently and must not
   * be stored.
   *
   * @param frame the frame of the instance after a call
   * @param instance the stored form of the instance with the log entries of the call
   * @throws IllegalStateException if the log does not yield the events of the frame
   */
  public void checkEvents(final ProcessFrame frame, final BPMNInstance instance) {
    final List<ASTWFEvent> logged = new ArrayList<>();
    for (BPMNLogEntry entry : occurrences(instance)) {
      findEvent(entry.getElement()).ifPresent(logged::add);
    }
    final List<ASTWFEvent> occurred = interpreter.getThrown(frame);
    boolean same = logged.size() == occurred.size();
    for (int i = 0; same && i < logged.size(); i++) {
      same = logged.get(i) == occurred.get(i);
    }
    if (!same) {
      throw new IllegalStateException("0xWFE0203 The log of the instance '" + instance
          .getInstanceId() + "' does not yield the events that occurred in it: the log yields "
          + namesOf(logged) + ", the interpreter holds " + namesOf(occurred) + ".");
    }
  }
  
  protected List<String> namesOf(final List<ASTWFEvent> events) {
    return events.stream().map(this::nameOf).collect(Collectors.toList());
  }
  
  /* ======================================================================
   * Stored state to frame
   * ====================================================================== */
  
  /**
   * Builds the frame of a stored instance: where it stands, the events that occurred in it and the
   * values of its data objects.
   *
   * @param instance the stored form of the instance
   * @return a frame the interpreter can continue with
   * @throws IllegalStateException if the stored form names something that the process does not
   * have, cf. {@link #check(BPMNInstance)}
   */
  public ProcessFrame restore(final BPMNInstance instance) {
    check(instance);
    final ProcessFrame frame = restoreControlFlow(instance);
    restoreValues(frame, instance);
    return frame;
  }
  
  /**
   * Makes sure that everything the stored form of an instance names is a part of the process: the
   * sequence flows, the activities and the events of its tokens, the events of the log entries
   * that say that an event occurred, the data objects of its values and the events of its
   * deadlines. A stored form for which that does not hold has not been written by the engine for
   * this model, e.g., a row has been changed in the database or the instance has been given
   * another definition. Leaving out what cannot be resolved would continue another instance than
   * the one that was stored, e.g., one without a token, which counts as completed, so nothing is
   * left out.
   *
   * <p>The rows are checked in an order that does not depend on the order in which a store returns
   * them: the tokens by their kind and their number, the log entries by their number, the values
   * by their name, the deadlines by their event. The first row that does not fit is reported.
   *
   * @param instance the stored form of the instance
   * @throws IllegalStateException if the stored form names something that the process does not
   * have; the message names the instance, the element and the version of the model
   */
  public void check(final BPMNInstance instance) {
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.FLOW)) {
      required(resolveFlow(token.getElement()), "sequence flow", token.getElement(), instance);
    }
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.ACTIVITY)) {
      required(findActivity(token.getElement()), "activity", token.getElement(), instance);
    }
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.EVENT)) {
      required(findEvent(token.getElement()), "event", token.getElement(), instance);
    }
    for (BPMNLogEntry entry : occurrences(instance)) {
      required(findEvent(entry.getElement()), "event", entry.getElement(), instance);
    }
    for (BPMNValue value : valuesOf(instance)) {
      required(Optional.ofNullable(variablesByName.get(value.getName())), "data object", value
          .getName(), instance);
    }
    final List<BPMNDeadline> deadlines = new ArrayList<>(instance.getDeadlines());
    deadlines.sort(Comparator.comparing(BPMNDeadline::getEvent));
    for (BPMNDeadline deadline : deadlines) {
      required(findEvent(deadline.getEvent()), "event", deadline.getEvent(), instance);
    }
  }
  
  /**
   * @return what the stored form of an instance names, as a part of the process
   * @throws IllegalStateException if the process has no such part
   */
  protected <T> T required(final Optional<T> resolved, final String kind, final String name,
      final BPMNInstance instance) {
    return resolved.orElseThrow(() -> new IllegalStateException(
        "0xWFE0209 The stored state of the instance '" + instance.getInstanceId() + "' names the "
            + kind + " '" + name + "', which version " + instance.getDefinition().getVersion()
            + " of the process '" + instance.getDefinition().getProcessModelName() + "' ("
            + instance.getDefinition().getId() + ") does not have. The instance is not continued"
            + " with a state that does not fit its model."));
  }
  
  /**
   * Builds the frame of a stored instance without the values of its data objects.
   *
   * @param instance the stored form of the instance
   * @return a frame that tells where the instance stands
   * @throws IllegalStateException if a token or a log entry that says that an event occurred names
   * something that the process does not have
   */
  public ProcessFrame restoreControlFlow(final BPMNInstance instance) {
    final ProcessFrame frame = interpreter.newInstance();
    // ending an instance clears its frame, so the end comes first and what is stored comes after
    if (instance.getStatus() == BPMNStatus.TERMINATED) {
      interpreter.setTerminated(frame);
    }
    else if (instance.getStatus() == BPMNStatus.FAILED) {
      interpreter.setFailed(frame, instance.getFailure().orElse(""));
    }
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.FLOW)) {
      interpreter.addToken(frame, required(resolveFlow(token.getElement()), "sequence flow", token
          .getElement(), instance));
    }
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.ACTIVITY)) {
      final ASTWFActivity activity = required(findActivity(token.getElement()), "activity", token
          .getElement(), instance);
      interpreter.addRunning(frame, activity);
      if (token.getIterations() > 0) {
        interpreter.setIterations(frame, activity, token.getIterations());
      }
    }
    for (BPMNToken token : tokensOf(instance, BPMNTokenKind.EVENT)) {
      interpreter.addWaiting(frame, required(findEvent(token.getElement()), "event", token
          .getElement(), instance));
    }
    for (BPMNLogEntry entry : occurrences(instance)) {
      interpreter.addThrown(frame, required(findEvent(entry.getElement()), "event", entry
          .getElement(), instance));
    }
    return frame;
  }
  
  /**
   * @return the tokens of one kind in their order, i.e., by their numbers. The order of the list of
   * the instance has no influence: tokens with the same number, which the engine does not write,
   * are ordered by their element and their iterations.
   */
  protected List<BPMNToken> tokensOf(final BPMNInstance instance, final BPMNTokenKind kind) {
    return instance.getTokens().stream().filter(token -> token.getKind() == kind).sorted(Comparator
        .comparingInt(BPMNToken::getNumber).thenComparing(BPMNToken::getElement).thenComparingInt(
            BPMNToken::getIterations)).collect(Collectors.toList());
  }
  
  /**
   * @return the log entries that say that an event occurred, in their order, i.e., by their
   * numbers. The order of the list of the instance has no influence: entries with the same number,
   * which the engine does not write, are ordered by their element.
   */
  protected List<BPMNLogEntry> occurrences(final BPMNInstance instance) {
    return instance.getLog().stream().filter(entry -> entry.getKind() == BPMNLogKind.EVENT_OCCURRED)
        .sorted(Comparator.comparingInt(BPMNLogEntry::getNumber).thenComparing(
            BPMNLogEntry::getElement)).collect(Collectors.toList());
  }
  
  /**
   * Writes the stored values into the frame. A value without a part is not written: the data
   * object then holds nothing, and no value says so better than none.
   *
   * <p>A value is identified by the name of its data object. The values are written in the order
   * of their names, so that neither the frame nor what is reported depends on the order in which
   * a store returns them.
   *
   * @throws IllegalStateException if a value names a data object that the process does not have
   */
  protected void restoreValues(final ProcessFrame frame, final BPMNInstance instance) {
    for (BPMNValue value : valuesOf(instance)) {
      final VariableSymbol symbol = required(Optional.ofNullable(variablesByName.get(value
          .getName())), "data object", value.getName(), instance);
      final Object stored = toJavaObject(value);
      if (stored != null) {
        interpreter.setVariable(frame, symbol, toValue(symbol, stored));
      }
    }
  }
  
  /** @return the values of an instance in the order of the names of their data objects */
  protected List<BPMNValue> valuesOf(final BPMNInstance instance) {
    final List<BPMNValue> values = new ArrayList<>(instance.getValues());
    values.sort(Comparator.comparing(BPMNValue::getName));
    return values;
  }
  
  /* ======================================================================
   * Values of the application
   * ====================================================================== */
  
  /**
   * Gives a data object of an instance a value.
   *
   * @param frame the frame of the instance
   * @param name the name of the data object
   * @param value a plain Java value that fits the type of the data object; an object of the
   * application is not copied, the data object refers to it
   * @throws IllegalArgumentException if the process has no such data object or the value does not
   * fit its type
   */
  public void setVariable(final ProcessFrame frame, final String name, final Object value) {
    final VariableSymbol symbol = variablesByName.get(name);
    if (symbol == null) {
      throw new IllegalArgumentException("The process '" + interpreter.getProcess().getName()
          + "' has no data object '" + name + "'; it has " + variablesByName.keySet() + ".");
    }
    interpreter.setVariable(frame, symbol, toValue(symbol, value));
  }
  
  /**
   * Converts a plain Java value into the form in which the interpreter stores the variable. The
   * interpreter holds a data object of the types {@code byte}, {@code short}, {@code int},
   * {@code long} and {@code char} as an {@code int} and one of the types {@code float} and
   * {@code double} as a {@code double}, and so does the stored form. A number is converted only if
   * it stays the same number; no number is cut, wrapped around or rounded.
   *
   * @throws IllegalArgumentException if the value does not fit the data object, or if it is a
   * number that neither the interpreter nor the stored form holds unchanged; the message names
   * the data object, its type and the value
   */
  protected MCValue toValue(final VariableSymbol variable, final Object value) {
    final SymTypeExpression type = typeOf(variable);
    String reason = ".";
    if (NativeStorageSelector.isStoredAsBoolean(type)) {
      if (value instanceof Boolean bool) {
        return new MCValueBoolean(bool);
      }
    }
    else if (NativeStorageSelector.isStoredAsInt(type)) {
      if (value instanceof Character character) {
        return new MCValueInt(character);
      }
      if (value instanceof Number number) {
        final Optional<Integer> whole = toInt(number);
        if (whole.isPresent()) {
          return new MCValueInt(whole.get());
        }
        if (isWhole(number)) {
          reason = ": a data object of this type holds a whole number only in the range of int,"
              + " from " + Integer.MIN_VALUE + " to " + Integer.MAX_VALUE
              + ", and no other number is stored in its place.";
        }
      }
    }
    else if (NativeStorageSelector.isStoredAsDouble(type)) {
      if (value instanceof Number number) {
        final Optional<Double> exact = toDouble(number);
        if (exact.isPresent()) {
          return new MCValueDouble(exact.get());
        }
        reason = ": a data object of this type holds a double, and this number of the class '"
            + value.getClass().getName() + "' is not known to be a double exactly; no other"
            + " number is stored in its place.";
      }
    }
    else if (value != null) {
      final Optional<String> notStorable = notStorable(value);
      if (notStorable.isEmpty()) {
        return new MCValueObject(value);
      }
      reason = ": " + notStorable.get();
    }
    throw new IllegalArgumentException("The value '" + value + "' does not fit the data object '"
        + variable.getName() + "' of the type '" + type.print() + "'" + reason);
  }
  
  /**
   * @return whether the number is a whole number, whatever its size; a number of a class of which
   * that is not known is none
   */
  protected static boolean isWhole(final Number number) {
    if (number instanceof Long || number instanceof BigInteger) {
      return true;
    }
    if (number instanceof Double || number instanceof Float) {
      final double value = number.doubleValue();
      return !Double.isInfinite(value) && value == Math.rint(value);
    }
    if (number instanceof BigDecimal decimal) {
      return decimal.stripTrailingZeros().scale() <= 0;
    }
    return false;
  }
  
  /* ======================================================================
   * Name resolution
   * ====================================================================== */
  
  /** @return the sequence flow with that key, cf. {@link #flowKeyOf(SequenceFlow)} */
  public Optional<SequenceFlow> resolveFlow(final String key) {
    return Optional.ofNullable(flowsByKey.get(key));
  }
  
  /** @return the activity of that name: its qualified name, or its plain name if that is unique */
  public Optional<ASTWFActivity> findActivity(final String name) {
    return Optional.ofNullable(activitiesByName.get(name));
  }
  
  /** @return the event of that name: its qualified name, or its plain name if that is unique */
  public Optional<ASTWFEvent> findEvent(final String name) {
    return Optional.ofNullable(eventsByName.get(name));
  }
  
}
