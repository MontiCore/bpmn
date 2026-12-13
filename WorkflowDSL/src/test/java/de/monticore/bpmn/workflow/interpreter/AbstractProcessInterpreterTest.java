/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.AbstractTest;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFGateway;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow._parser.WorkflowParser;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** What the tests of the {@link ProcessInterpreter} share: loading models and finding nodes. */
public abstract class AbstractProcessInterpreterTest extends AbstractTest {
  
  /** The models of the tests of {@code BPMNInterpreter}. */
  protected static final String INTERPRETER_MODELS = "de.monticore.bpmn.interpreter.";
  
  /** The models of the tests of {@link ProcessInterpreter}. */
  protected static final String MODELS = "de.monticore.bpmn.workflow.interpreter.";
  
  /** The examples of the engine, relative to the directory of this module. */
  protected static final String EXAMPLES_DIR = "../WorkflowEngine/examples/";
  
  /**
   * @param qualifiedName the qualified name of a model in the test resources
   * @return its process; the model has no findings
   */
  protected ASTWFProcess load(final String qualifiedName) {
    final ASTWFProcess process = loadModel(qualifiedName).getWFProcess();
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    return process;
  }
  
  /**
   * @param name the name of an example of the engine
   * @return its process; the model has no findings
   */
  protected ASTWFProcess loadExample(final String name) {
    final WorkflowParser parser = WorkflowMill.parser();
    final Optional<ASTWorkflowCompilationUnit> ast;
    try {
      ast = parser.parse(EXAMPLES_DIR + name + ".wfm");
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    assertTrue(ast.isPresent());
    assertFalse(parser.hasErrors());
    completeModel(ast.get());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    return ast.get().getWFProcess();
  }
  
  /**
   * Sets the number of branches that a complex merge waits for. The grammar has no syntax for it,
   * so a model cannot state it.
   *
   * @param process the process
   * @param gateway the name of a complex gateway on the level of the process
   * @param count the number of activations
   */
  protected void setActivationCount(final ASTWFProcess process, final String gateway,
      final String count) {
    final ASTWFGateway node = (ASTWFGateway) process.getFlowElementList().stream().filter(
        element -> element instanceof ASTWFGateway && element.getName().equals(gateway)).findFirst()
        .orElseThrow();
    node.setActivationCount(WorkflowMill.natLiteralBuilder().setDigits(count).build());
  }
  
  protected ASTFlowElement node(final ProcessInterpreter interpreter, final String name) {
    return interpreter.getNodes().stream().filter(node -> interpreter.getQualifiedName(node).equals(
        name)).findFirst().orElseThrow();
  }
  
  protected ASTWFActivity activity(final ProcessInterpreter interpreter, final String name) {
    return (ASTWFActivity) node(interpreter, name);
  }
  
  protected ASTWFEvent event(final ProcessInterpreter interpreter, final String name) {
    return (ASTWFEvent) node(interpreter, name);
  }
  
  protected VariableSymbol variable(final ProcessInterpreter interpreter, final String name) {
    return interpreter.getVariableSymbols().stream().filter(symbol -> symbol.getName().equals(name))
        .findFirst().orElseThrow();
  }
  
  protected List<String> names(final Collection<? extends ASTFlowElement> elements) {
    return elements.stream().map(ASTFlowElement::getName).toList();
  }
  
}
