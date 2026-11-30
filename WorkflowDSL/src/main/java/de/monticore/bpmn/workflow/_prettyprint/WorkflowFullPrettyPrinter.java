/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow._prettyprint;

import de.monticore.prettyprint.FormattingPrinter;
import de.monticore.prettyprint.IndentPrinter;
import de.monticore.siunit.siunitliterals._ast.ASTSIUnitLiteral;
import de.monticore.siunit.siunitliterals._prettyprint.SIUnitLiteralsPrettyPrinter;
import de.monticore.siunit.siunitliterals._prettyprint.SIUnitLiteralsFormattingPrettyPrinter;

/** Composes the shared printers with lexical separation for Workflow timer literals. */
public class WorkflowFullPrettyPrinter extends WorkflowFullPrettyPrinterTOP {

  public WorkflowFullPrettyPrinter(IndentPrinter printer, boolean printComments) {
    super(printer, printComments);
  }

  public WorkflowFullPrettyPrinter(IndentPrinter printer) {
    this(printer, true);
  }

  public WorkflowFullPrettyPrinter(FormattingPrinter printer, boolean printComments) {
    super(printer, printComments);
  }

  public WorkflowFullPrettyPrinter(FormattingPrinter printer) {
    this(printer, true);
  }

  @Override
  protected void initializeTraverser(IndentPrinter printer, boolean printComments) {
    super.initializeTraverser(printer, printComments);
    getTraverser().setSIUnitLiteralsHandler(new SIUnitLiteralsPrettyPrinter(printer, printComments) {
      @Override
      public void handle(ASTSIUnitLiteral node) {
        super.handle(node);
        printer.print(" ");
      }
    });
  }

  @Override
  protected void initializeFormattingTraverser(FormattingPrinter printer, boolean printComments) {
    super.initializeFormattingTraverser(printer, printComments);
    getTraverser().setSIUnitLiteralsHandler(
        new SIUnitLiteralsFormattingPrettyPrinter(printer, printComments) {
      @Override
      public void handle(ASTSIUnitLiteral node) {
        super.handle(node);
        // The shared SI printer ends at the unit: keep the following repetition
        // count separate, e.g. "5 min 3 times" rather than "5 min3 times".
        printer.print(" ");
      }
    });
  }
}
