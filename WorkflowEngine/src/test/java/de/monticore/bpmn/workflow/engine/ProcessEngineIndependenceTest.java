/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The engine of this package stands beside the existing one and uses nothing of it: not its
 * classes, not the interpreter it runs on and not the library it writes JSON with. The test reads
 * the sources of the package and looks for what must not be there.
 */
public class ProcessEngineIndependenceTest {
  
  protected static final Path SOURCES = Path.of("src/main/java/de/monticore/bpmn/workflow/engine");
  
  /** Packages that must not be named anywhere in the code, not even with a wildcard. */
  protected static final List<String> FORBIDDEN_PACKAGES = List.of("de.monticore.bpmn.engine",
      "com.google.gson");
  
  /**
   * Classes of the first interpreter. They are in a package of their own, so they cannot be used
   * without naming them, also not after a wildcard import; the names are looked for as whole
   * words.
   */
  protected static final List<String> FORBIDDEN_CLASSES = List.of("BPMNInterpreter", "BPMNState",
      "BPMNInterpreterBuilder", "BPMNTraceEntry");
  
  protected static final char QUOTE = (char) 34;
  
  protected static final char APOSTROPHE = (char) 39;
  
  protected static final char BACKSLASH = (char) 92;
  
  /**
   * @param source the source of a Java file
   * @return the source without its comments and without the contents of its string and character
   * literals, so that only code is left; a text block is treated as a string that begins and ends
   * with three quotes
   */
  protected static String codeOf(final String source) {
    final StringBuilder code = new StringBuilder();
    final String textBlock = String.valueOf(QUOTE).repeat(3);
    int i = 0;
    while (i < source.length()) {
      final char c = source.charAt(i);
      if (source.startsWith("/*", i)) {
        final int end = source.indexOf("*/", i + 2);
        i = end < 0 ? source.length() : end + 2;
        code.append(' ');
      }
      else if (source.startsWith("//", i)) {
        final int end = source.indexOf('\n', i);
        i = end < 0 ? source.length() : end;
      }
      else if (source.startsWith(textBlock, i)) {
        final int end = source.indexOf(textBlock, i + 3);
        i = end < 0 ? source.length() : end + 3;
        code.append(QUOTE).append(QUOTE);
      }
      else if (c == QUOTE || c == APOSTROPHE) {
        int end = i + 1;
        while (end < source.length() && source.charAt(end) != c) {
          end += source.charAt(end) == BACKSLASH ? 2 : 1;
        }
        i = end + 1;
        code.append(c).append(c);
      }
      else {
        code.append(c);
        i++;
      }
    }
    return code.toString();
  }
  
  /** @return what the code of a source file uses although it must not, empty if it is clean */
  protected static List<String> violationsOf(final String source) {
    final String code = codeOf(source);
    // a qualified name may be broken across lines and blanks
    final String compact = code.replaceAll("\\s+", "");
    final List<String> violations = new ArrayList<>();
    for (String forbidden : FORBIDDEN_PACKAGES) {
      // the package itself or something in it, but not a package whose name only begins like it
      final Matcher matcher = Pattern.compile(Pattern.quote(forbidden) + "(?![A-Za-z0-9_$])")
          .matcher(compact);
      if (matcher.find()) {
        violations.add(forbidden);
      }
    }
    for (String forbidden : FORBIDDEN_CLASSES) {
      final Matcher matcher = Pattern.compile("(?<![A-Za-z0-9_$])" + forbidden
          + "(?![A-Za-z0-9_$])").matcher(code);
      if (matcher.find()) {
        violations.add(forbidden);
      }
    }
    return violations;
  }
  
  protected static List<Path> sources() throws IOException {
    try (
        Stream<Path> files = Files.walk(SOURCES)
    ) {
      return files.filter(file -> file.getFileName().toString().endsWith(".java")).sorted().collect(
          Collectors.toList());
    }
  }
  
  @Test
  public void testTheSourcesOfTheNewEngineUseNothingOfTheExistingOne() throws IOException {
    final List<String> violations = new ArrayList<>();
    for (Path file : sources()) {
      for (String violation : violationsOf(Files.readString(file))) {
        violations.add(SOURCES.relativize(file) + " uses " + violation);
      }
    }
    assertTrue(violations.isEmpty(), String.join(System.lineSeparator(), violations));
  }
  
  @Test
  public void testTheScanReadsAllSourcesOfThePackage() throws IOException {
    final Set<String> names = new TreeSet<>();
    for (Path file : sources()) {
      names.add(SOURCES.relativize(file).toString().replace(BACKSLASH, '/'));
      // every file is a class of the package or of its sub-package for the state
      final String code = codeOf(Files.readString(file)).replaceAll("\\s+", " ");
      assertTrue(code.contains("package de.monticore.bpmn.workflow.engine;") || code.contains(
          "package de.monticore.bpmn.workflow.engine.state;"), file.toString());
    }
    // the classes of the specification are among them, so the scan does not look at nothing
    assertTrue(names.containsAll(List.of("ProcessEngine.java", "ProcessModelLoader.java",
        "ProcessStateMapper.java", "TaskContext.java", "TaskHandler.java", "TimerCalculator.java",
        "ProcessDeploymentException.java", "ProcessExecutionException.java",
        "state/BPMNDefinition.java", "state/BPMNInstance.java", "state/BPMNToken.java",
        "state/BPMNValue.java", "state/BPMNLogEntry.java", "state/BPMNDeadline.java",
        "state/BPMNStatus.java", "state/BPMNTokenKind.java", "state/BPMNLogKind.java",
        "state/BPMNStateStore.java", "state/InMemoryBPMNStateStore.java")), names.toString());
  }
  
  @Test
  public void testTheScanFindsWhatItLooksFor() {
    final String quote = String.valueOf(QUOTE);
    // every way to use a class of another package names the package or the class
    assertEquals(List.of("de.monticore.bpmn.engine"), violationsOf(
        "import de.monticore.bpmn.engine.WorkflowEngine;"));
    assertEquals(List.of("de.monticore.bpmn.engine"), violationsOf(
        "import de.monticore.bpmn.engine.state.*;"));
    assertEquals(List.of("de.monticore.bpmn.engine"), violationsOf(
        "import static de.monticore.bpmn.engine.state.PersistentValue.of;"));
    assertEquals(List.of("de.monticore.bpmn.engine"), violationsOf(
        "Object o = new de.monticore.bpmn.engine\n    .WorkflowEngine();"));
    assertEquals(List.of("com.google.gson"), violationsOf("import com.google.gson.Gson;"));
    assertEquals(List.of("BPMNInterpreter"), violationsOf(
        "import de.monticore.bpmn.interpreter.BPMNInterpreter;"));
    assertEquals(List.of("BPMNState"), violationsOf(
        "import de.monticore.bpmn.interpreter.*;\nclass A { BPMNState state; }"));
    assertEquals(List.of("BPMNInterpreterBuilder"), violationsOf(
        "class A { Object o = BPMNInterpreterBuilder.buildDefault(null); }"));
    assertEquals(List.of("BPMNTraceEntry"), violationsOf("class A { List<BPMNTraceEntry> t; }"));
    
    // the package and the classes of the new engine are not mistaken for the forbidden ones
    assertEquals(List.of(), violationsOf("package de.monticore.bpmn.workflow.engine.state;\n"
        + "import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;\n"
        + "import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;\n"
        + "class A { BPMNStateStore store; InMemoryBPMNStateStore other; }"));
    // comments and texts are no code
    assertEquals(List.of(), violationsOf("/** The class diagram {@code BPMNState}. */\n"
        + "// unlike de.monticore.bpmn.engine.WorkflowEngine\n" + "class A { String s = " + quote
        + "BPMNState.cd of com.google.gson" + quote + "; char c = " + APOSTROPHE + QUOTE
        + APOSTROPHE + "; }"));
    // but code after a comment or a text is
    assertEquals(List.of("BPMNState"), violationsOf("class A { String s = " + quote + "a "
        + BACKSLASH + quote + " b" + quote + "; /* c */ BPMNState state; }"));
  }
  
}
