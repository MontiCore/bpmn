/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.cd4analysis.CD4AnalysisMill;
import de.monticore.cd4analysis._parser.CD4AnalysisParser;
import de.monticore.cdassociation._ast.ASTCDAssocSide;
import de.monticore.cdassociation._ast.ASTCDAssociation;
import de.monticore.cdbasis._ast.ASTCDAttribute;
import de.monticore.cdbasis._ast.ASTCDClass;
import de.monticore.cdbasis._ast.ASTCDCompilationUnit;
import de.monticore.cdbasis._ast.ASTCDDefinition;
import de.monticore.cdinterfaceandenum._ast.ASTCDEnum;
import de.monticore.cdinterfaceandenum._ast.ASTCDEnumConstant;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The class diagrams of the state and the Java classes of the state say the same. The classes of
 * the engine are the union of two diagrams: {@code BPMNState}, which an application hands to its
 * generator as it is, and {@code BPMNObjectValue}, which adds the reference of a value to an object
 * in its general form. Both are read with the parser of CD4A and united the way the merge of class
 * diagrams does it: a class that both declare has the attributes of both. The union is compared
 * with the classes by reflection, in both directions: what the diagrams declare exists in Java, and
 * the Java classes hold nothing the diagrams do not declare.
 */
public class BPMNStateDiagramTest {
  
  protected static final String PACKAGE = "de.monticore.bpmn.workflow.engine.state";
  
  protected static final Path SOURCES = Path.of(
      "src/main/java/de/monticore/bpmn/workflow/engine/state");
  
  /** The store belongs to the package of the state, but it is no part of the state. */
  protected static final Set<String> NO_STATE = Set.of("BPMNStateStore", "InMemoryBPMNStateStore");
  
  /** The types that the diagrams use without declaring them, and what they are in Java. */
  protected static final Map<String, String> KNOWN_TYPES = Map.of("String", "java.lang.String",
      "int", "int", "LocalDateTime", "java.time.LocalDateTime", "Boolean", "java.lang.Boolean",
      "Integer", "java.lang.Integer", "Double", "java.lang.Double", "Object", "java.lang.Object",
      "Optional", "java.util.Optional");
  
  /** The types of the attributes that a generator for a relational database maps to a column. */
  protected static final Set<String> COLUMN_TYPES = Set.of("boolean", "int", "double", "String",
      "LocalDateTime", "BPMNStatus", "BPMNTokenKind", "BPMNLogKind");
  
  /** What may stand in an {@code Optional}: a type of a column, a primitive one as its wrapper. */
  protected static final Set<String> OPTIONAL_COLUMN_TYPES = Set.of("Boolean", "Integer", "Double",
      "boolean", "int", "double", "String", "LocalDateTime", "BPMNStatus", "BPMNTokenKind",
      "BPMNLogKind");
  
  /** The diagram {@code BPMNState} as a file. */
  protected ASTCDCompilationUnit stateUnit;
  
  /** The diagram {@code BPMNObjectValue} as a file. */
  protected ASTCDCompilationUnit objectValueUnit;
  
  protected ASTCDDefinition state;
  
  protected ASTCDDefinition objectValue;
  
  /** The union of both diagrams: the attributes of every class, by the name of the class. */
  protected Map<String, List<ASTCDAttribute>> classes;
  
  @BeforeEach
  public void setUp() throws IOException {
    Log.init();
    Log.enableFailQuick(false);
    CD4AnalysisMill.init();
    stateUnit = parse("BPMNState.cd");
    objectValueUnit = parse("BPMNObjectValue.cd");
    state = stateUnit.getCDDefinition();
    objectValue = objectValueUnit.getCDDefinition();
    
    // classes of the same name are one class with the attributes of both
    classes = new LinkedHashMap<>();
    for (ASTCDDefinition diagram : diagrams()) {
      for (ASTCDClass type : diagram.getCDClassesList()) {
        final List<ASTCDAttribute> attributes = classes.computeIfAbsent(type.getName(),
            name -> new ArrayList<>());
        for (ASTCDAttribute attribute : type.getCDAttributeList()) {
          assertTrue(attributes.stream().noneMatch(other -> other.getName().equals(attribute
              .getName())), type.getName() + "." + attribute.getName() + " is declared twice");
          attributes.add(attribute);
        }
      }
    }
  }
  
  /** Reads a diagram from where the classes of the state are: it is delivered with the engine. */
  protected ASTCDCompilationUnit parse(final String name) throws IOException {
    final CD4AnalysisParser parser = CD4AnalysisMill.parser();
    try (
        InputStream resource = BPMNDefinition.class.getResourceAsStream(name)
    ) {
      assertNotNull(resource, name + " lies next to the classes of the state.");
      final Optional<ASTCDCompilationUnit> parsed = parser.parse_String(new String(resource
          .readAllBytes(), StandardCharsets.UTF_8));
      assertFalse(parser.hasErrors(), name + " is CD4A: " + Log.getFindings());
      assertTrue(Log.getFindings().isEmpty(), name + " is CD4A: " + Log.getFindings());
      return parsed.orElseThrow();
    }
  }
  
  protected List<ASTCDDefinition> diagrams() {
    return List.of(state, objectValue);
  }
  
  protected List<ASTCDEnum> enums() {
    return diagrams().stream().flatMap(diagram -> diagram.getCDEnumsList().stream()).collect(
        Collectors.toList());
  }
  
  protected List<ASTCDAssociation> associations() {
    return diagrams().stream().flatMap(diagram -> diagram.getCDAssociationsList().stream()).collect(
        Collectors.toList());
  }
  
  /* ======================================================================
   * The two diagrams
   * ====================================================================== */
  
  @Test
  public void testTheStateDiagramDeclaresSixClassesAndThreeEnumerations() {
    assertEquals("BPMNState", state.getName());
    assertEquals(List.of("BPMNDefinition", "BPMNInstance", "BPMNToken", "BPMNValue", "BPMNLogEntry",
        "BPMNDeadline"), state.getCDClassesList().stream().map(ASTCDClass::getName).collect(
            Collectors.toList()));
    assertEquals(List.of("BPMNStatus", "BPMNTokenKind", "BPMNLogKind"), state.getCDEnumsList()
        .stream().map(ASTCDEnum::getName).collect(Collectors.toList()));
    assertTrue(state.getCDInterfacesList().isEmpty());
    assertEquals(5, state.getCDAssociationsList().size());
    // the union has no class beyond these
    assertEquals(state.getCDClassesList().stream().map(ASTCDClass::getName).collect(Collectors
        .toList()), new ArrayList<>(classes.keySet()));
  }
  
  /**
   * An application puts a copy of the diagram into the folder of its models. A generator checks
   * the package of a diagram against the folder of its file, so the diagram must not name one.
   */
  @Test
  public void testTheDiagramsHaveNoPackage() {
    assertFalse(stateUnit.isPresentMCPackageDeclaration(), "BPMNState");
    assertFalse(objectValueUnit.isPresentMCPackageDeclaration(), "BPMNObjectValue");
  }
  
  /**
   * The diagram of the state is handed to a generator for a relational database as it is, so every
   * attribute has a type that becomes a column: a truth value, a number, a text, an enumeration of
   * the diagram or a point in time, each also as an optional one. A reference to any object, a
   * point in time with a zone or a collection has no column.
   */
  @Test
  public void testTheStateDiagramOnlyUsesTypesThatBecomeAColumn() {
    assertEquals(List.of("java.time.LocalDateTime"), stateUnit.getMCImportStatementList().stream()
        .map(statement -> statement.getQName()).collect(Collectors.toList()));
    int attributes = 0;
    for (ASTCDClass type : state.getCDClassesList()) {
      for (ASTCDAttribute attribute : type.getCDAttributeList()) {
        final String printed = attribute.getMCType().printType().replace(" ", "");
        final Matcher optional = Pattern.compile("Optional<([^<>,]*)>").matcher(printed);
        final boolean column = COLUMN_TYPES.contains(printed) || optional.matches()
            && OPTIONAL_COLUMN_TYPES.contains(optional.group(1));
        assertTrue(column, type.getName() + "." + attribute.getName() + " has the type '" + printed
            + "', which no column can hold.");
        attributes++;
      }
    }
    assertEquals(28, attributes);
    // the enumerations that the attributes use are those of the diagram
    assertEquals(Set.of("BPMNStatus", "BPMNTokenKind", "BPMNLogKind"), state.getCDEnumsList()
        .stream().map(ASTCDEnum::getName).collect(Collectors.toSet()));
  }
  
  /**
   * A generator derives the name of the table of an association from its name. Without a name it
   * builds one from the classes and the role, which is longer than a database allows for a table.
   */
  @Test
  public void testEveryAssociationHasAShortNameOfItsOwn() {
    final List<String> names = new ArrayList<>();
    for (ASTCDAssociation association : state.getCDAssociationsList()) {
      assertTrue(association.isPresentName(), "The association to " + typeOf(association.getRight())
          + " has a name.");
      final String name = association.getName();
      assertTrue(Character.isLowerCase(name.charAt(0)), name + " starts with a lower-case letter");
      assertTrue(name.matches("[A-Za-z][A-Za-z0-9]*"), name);
      assertFalse(names.contains(name), name + " is used once");
      names.add(name);
    }
    // where an association stands in the diagram has no meaning
    assertEquals(Set.of("bpmnInstanceDefinition", "bpmnInstanceTokens", "bpmnInstanceValues",
        "bpmnInstanceLog", "bpmnInstanceDeadlines"), Set.copyOf(names));
  }
  
  /**
   * The second diagram holds what only the engine itself can keep: the reference to an object of
   * any class. It adds exactly that to the class of the values and nothing else.
   */
  @Test
  public void testTheObjectValueDiagramAddsOneAttributeToOneClass() {
    assertEquals("BPMNObjectValue", objectValue.getName());
    assertTrue(objectValueUnit.getMCImportStatementList().isEmpty());
    assertEquals(List.of("BPMNValue"), objectValue.getCDClassesList().stream().map(
        ASTCDClass::getName).collect(Collectors.toList()));
    assertEquals(List.of("Optional<Object> objectVal"), objectValue.getCDClassesList().get(0)
        .getCDAttributeList().stream().map(attribute -> attribute.getMCType().printType().replace(
            " ", "") + " " + attribute.getName()).collect(Collectors.toList()));
    assertTrue(objectValue.getCDEnumsList().isEmpty());
    assertTrue(objectValue.getCDInterfacesList().isEmpty());
    assertTrue(objectValue.getCDAssociationsList().isEmpty());
    
    // the diagram of the state does not have it, the union does
    final ASTCDClass value = state.getCDClassesList().stream().filter(type -> type.getName().equals(
        "BPMNValue")).findFirst().orElseThrow();
    assertEquals(List.of("name", "booleanVal", "intVal", "doubleVal", "stringVal"), value
        .getCDAttributeList().stream().map(ASTCDAttribute::getName).collect(Collectors.toList()));
    assertEquals(List.of("name", "booleanVal", "intVal", "doubleVal", "stringVal", "objectVal"),
        classes.get("BPMNValue").stream().map(ASTCDAttribute::getName).collect(Collectors
            .toList()));
  }
  
  /* ======================================================================
   * The union of the diagrams and the Java classes
   * ====================================================================== */
  
  @Test
  public void testTheStatePackageConsistsOfTheTypesOfTheDiagramsAndTheStore() throws IOException {
    final Set<String> expected = new TreeSet<>(NO_STATE);
    expected.addAll(classes.keySet());
    enums().forEach(type -> expected.add(type.getName()));
    
    final Set<String> sources = new TreeSet<>();
    try (
        Stream<Path> files = Files.list(SOURCES)
    ) {
      files.forEach(file -> sources.add(file.getFileName().toString().replace(".java", "")));
    }
    assertEquals(expected, sources);
  }
  
  @Test
  public void testEveryClassHoldsExactlyTheAttributesAndRolesOfTheDiagrams() throws Exception {
    for (ASTCDDefinition diagram : diagrams()) {
      for (ASTCDClass type : diagram.getCDClassesList()) {
        // state that is inherited would not be in the class of the diagram
        assertTrue(type.getSuperclassList().isEmpty() && type.getInterfaceList().isEmpty(), type
            .getName());
      }
    }
    for (Map.Entry<String, List<ASTCDAttribute>> type : classes.entrySet()) {
      final Class<?> javaClass = Class.forName(PACKAGE + "." + type.getKey());
      assertFalse(javaClass.isInterface() || javaClass.isEnum(), type.getKey());
      assertTrue(Modifier.isPublic(javaClass.getModifiers()), type.getKey());
      assertSame(Object.class, javaClass.getSuperclass(), type.getKey());
      
      final Map<String, String> expected = new TreeMap<>();
      for (ASTCDAttribute attribute : type.getValue()) {
        expected.put(attribute.getName(), javaTypeOf(attribute.getMCType().printType()));
      }
      expected.putAll(rolesOf(type.getKey()));
      
      // every field of an object is state; a class of the state has no state of its own class
      final Map<String, String> actual = new TreeMap<>();
      for (Field field : javaClass.getDeclaredFields()) {
        if (field.isSynthetic()) {
          continue; // added by the measurement of the test coverage
        }
        assertFalse(Modifier.isStatic(field.getModifiers()), type.getKey() + "." + field.getName()
            + " is static");
        actual.put(field.getName(), field.getGenericType().getTypeName());
      }
      assertEquals(expected, actual, type.getKey());
    }
  }
  
  @Test
  public void testEveryAttributeAndRoleHasAGetterAndASetter() throws Exception {
    for (Map.Entry<String, List<ASTCDAttribute>> type : classes.entrySet()) {
      final Class<?> javaClass = Class.forName(PACKAGE + "." + type.getKey());
      final List<String> names = new ArrayList<>();
      type.getValue().forEach(attribute -> names.add(attribute.getName()));
      names.addAll(rolesOf(type.getKey()).keySet());
      for (String name : names) {
        final Field field = javaClass.getDeclaredField(name);
        final String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        final Method getter = javaClass.getMethod("get" + suffix);
        assertEquals(field.getGenericType(), getter.getGenericReturnType(), type.getKey() + "."
            + getter.getName());
        final Method setter = javaClass.getMethod("set" + suffix, field.getType());
        assertEquals(field.getGenericType(), setter.getGenericParameterTypes()[0], type.getKey()
            + "." + setter.getName());
        assertSame(void.class, setter.getReturnType(), type.getKey() + "." + setter.getName());
      }
    }
  }
  
  @Test
  public void testEveryEnumerationHasExactlyTheConstantsOfTheDiagram() throws Exception {
    assertEquals(3, enums().size());
    for (ASTCDEnum type : enums()) {
      final Class<?> javaClass = Class.forName(PACKAGE + "." + type.getName());
      assertTrue(javaClass.isEnum(), type.getName());
      assertEquals(type.getCDEnumConstantList().stream().map(ASTCDEnumConstant::getName).collect(
          Collectors.toList()), Arrays.stream(javaClass.getEnumConstants()).map(
              constant -> ((Enum<?>) constant).name()).collect(Collectors.toList()), type
                  .getName());
      // a constant of an enumeration of the diagram has no attributes
      for (Field field : javaClass.getDeclaredFields()) {
        assertTrue(field.isEnumConstant() || field.isSynthetic(), type.getName() + "." + field
            .getName());
      }
    }
  }
  
  @Test
  public void testEveryAssociationLeadsFromItsLeftClassToItsRightClass() {
    final Map<String, String> roles = new LinkedHashMap<>();
    for (ASTCDAssociation association : associations()) {
      // the diagram only has roles on the right side, so only the left class holds a reference
      assertTrue(association.getCDAssocDir().isDefinitiveNavigableRight(),
          "navigable to the right");
      assertFalse(association.getCDAssocDir().isDefinitiveNavigableLeft(), "not to the left");
      assertFalse(association.getLeft().isPresentCDRole(), "no role on the left");
      assertFalse(association.getLeft().isPresentCDCardinality(), "no cardinality on the left");
      assertTrue(association.getRight().isPresentCDRole(), "a role on the right");
      assertTrue(association.getRight().isPresentCDCardinality(), "a cardinality on the right");
      roles.put(association.getRight().getCDRole().getName(), (association.getCDAssocType()
          .isComposition() ? "composition " : "association ") + typeOf(association.getLeft())
          + " -> " + typeOf(association.getRight()) + (association.getRight().getCDCardinality()
              .isOne() ? " [1]" : "") + (association.getRight().getCDCardinality().isMult() ? " [*]"
                  : ""));
    }
    final Map<String, String> expected = new LinkedHashMap<>();
    expected.put("definition", "association BPMNInstance -> BPMNDefinition [1]");
    expected.put("tokens", "composition BPMNInstance -> BPMNToken [*]");
    expected.put("values", "composition BPMNInstance -> BPMNValue [*]");
    expected.put("log", "composition BPMNInstance -> BPMNLogEntry [*]");
    expected.put("deadlines", "composition BPMNInstance -> BPMNDeadline [*]");
    assertEquals(expected, roles);
  }
  
  /**
   * In Java a composition and an association are both a field. What tells them apart is to whom
   * the object belongs: a part is copied with its whole, an associated object is not.
   */
  @Test
  public void testAPartIsCopiedWithItsWholeAndAnAssociatedObjectIsNot() throws Exception {
    for (ASTCDAssociation association : associations()) {
      final String role = association.getRight().getCDRole().getName();
      final String suffix = Character.toUpperCase(role.charAt(0)) + role.substring(1);
      final Class<?> whole = Class.forName(PACKAGE + "." + typeOf(association.getLeft()));
      final Class<?> other = Class.forName(PACKAGE + "." + typeOf(association.getRight()));
      final boolean many = association.getRight().getCDCardinality().isMult();
      
      final Object original = whole.getDeclaredConstructor().newInstance();
      final Object target = other.getDeclaredConstructor().newInstance();
      whole.getMethod("set" + suffix, many ? List.class : other).invoke(original, many ? List.of(
          target) : target);
      final Object copy = whole.getMethod("copy").invoke(original);
      assertNotSame(original, copy, role);
      
      final Object copied = whole.getMethod("get" + suffix).invoke(copy);
      final Object reached = many ? ((List<?>) copied).get(0) : copied;
      if (many) {
        assertEquals(1, ((List<?>) copied).size(), role);
        assertNotSame(whole.getMethod("get" + suffix).invoke(original), copied, role);
      }
      if (association.getCDAssocType().isComposition()) {
        assertNotSame(target, reached, role + " is a part and is copied");
      }
      else {
        assertSame(target, reached, role + " is no part and is not copied");
      }
    }
  }
  
  /* ======================================================================
   * Reading the diagrams
   * ====================================================================== */
  
  protected String typeOf(final ASTCDAssocSide side) {
    return String.join(".", side.getMCQualifiedType().getNameList());
  }
  
  /** @return the roles that are fields of a class, with their type in Java */
  protected Map<String, String> rolesOf(final String className) {
    final Map<String, String> roles = new TreeMap<>();
    for (ASTCDAssociation association : associations()) {
      if (!typeOf(association.getLeft()).equals(className)) {
        continue;
      }
      final String target = javaTypeOf(typeOf(association.getRight()));
      final String type;
      if (association.getRight().getCDCardinality().isOne()) {
        type = target;
      }
      else if (association.getRight().getCDCardinality().isOpt()) {
        type = "java.util.Optional<" + target + ">";
      }
      else {
        type = "java.util.List<" + target + ">";
      }
      roles.put(association.getRight().getCDRole().getName(), type);
    }
    return roles;
  }
  
  /**
   * @param type a type as a diagram prints it, e.g., {@code Optional<String>}
   * @return the name of that type in Java, e.g., {@code java.util.Optional<java.lang.String>}
   */
  protected String javaTypeOf(final String type) {
    final Set<String> declared = new TreeSet<>(classes.keySet());
    enums().forEach(declaredType -> declared.add(declaredType.getName()));
    
    final StringBuilder java = new StringBuilder();
    final Matcher names = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*").matcher(type.replace(" ", ""));
    int end = 0;
    while (names.find()) {
      java.append(type.replace(" ", ""), end, names.start());
      final String name = names.group();
      if (declared.contains(name)) {
        java.append(PACKAGE).append('.').append(name);
      }
      else {
        assertTrue(KNOWN_TYPES.containsKey(name), "The diagrams use the type '" + name
            + "', for which the test knows no Java type.");
        java.append(KNOWN_TYPES.get(name));
      }
      end = names.end();
    }
    java.append(type.replace(" ", "").substring(end));
    return java.toString();
  }
  
}
