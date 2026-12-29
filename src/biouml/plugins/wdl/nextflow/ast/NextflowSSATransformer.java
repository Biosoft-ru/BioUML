package biouml.plugins.wdl.nextflow.ast;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.ClassCodeExpressionTransformer;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.IfStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.syntax.Token;
import org.codehaus.groovy.syntax.Types;

import biouml.plugins.wdl.nextflow.NextFlowImporter;

public class NextflowSSATransformer
{
    public void transform(List<ASTNode> nodes)
    {
        NextFlowImporter helper = new NextFlowImporter();
        for( MethodCallExpression workflow : helper.getWorkflows( nodes ) )
        {
            transformWorkflow( helper, workflow );
        }
    }

    private void transformWorkflow(NextFlowImporter helper, MethodCallExpression workflow)
    {
        String name = helper.getWorkflowName( workflow );
        List<Statement> statements = helper.getStatements( workflow );
        if( statements == null )
            return;

        Map<String, String> varNames = new HashMap<>();
        Set<String> usedNames = new HashSet<>();

        if( name.isEmpty() )
        {
            for( Statement stmt : statements )
                transformStatement( stmt, varNames, usedNames );
        }
        else
        {
            for( Statement take : helper.findLabeled( statements, "take" ) )
            {
                if( take instanceof ExpressionStatement
                        && ( (ExpressionStatement)take ).getExpression() instanceof VariableExpression )
                {
                    String var = ( (VariableExpression)( (ExpressionStatement)take ).getExpression() ).getName();
                    allocate( var, varNames, usedNames );
                }
            }

            for( Statement step : helper.findLabeled( statements, "main" ) )
                transformStatement( step, varNames, usedNames );

            for( Statement emit : helper.findLabeled( statements, "emit" ) )
                transformEmit( emit, varNames );
        }
    }

    private void transformStatement(Statement stmt, Map<String, String> varNames, Set<String> usedNames)
    {
        if( stmt instanceof ExpressionStatement )
        {
            ExpressionStatement exprStmt = (ExpressionStatement)stmt;
            Expression expr = exprStmt.getExpression();
            if( expr instanceof BinaryExpression
                    && "=".equals( ( (BinaryExpression)expr ).getOperation().getText() )
                    && ( (BinaryExpression)expr ).getLeftExpression() instanceof VariableExpression )
            {
                BinaryExpression bin = (BinaryExpression)expr;
                bin.setRightExpression( renameVars( bin.getRightExpression(), varNames ) );

                String origName = ( (VariableExpression)bin.getLeftExpression() ).getName();
                String ssaName = allocate( origName, varNames, usedNames );
                if( !ssaName.equals( origName ) )
                    bin.setLeftExpression( new VariableExpression( ssaName ) );
            }
            else
            {
                exprStmt.setExpression( renameVars( expr, varNames ) );
            }
        }
        else if( stmt instanceof IfStatement )
        {
            IfStatement ifStmt = (IfStatement)stmt;
            ifStmt.setBooleanExpression(
                    new org.codehaus.groovy.ast.expr.BooleanExpression(
                            renameVars( ifStmt.getBooleanExpression().getExpression(), varNames ) ) );

            Map<String, String> beforeIf = new HashMap<>( varNames );
            transformBlock( ifStmt.getIfBlock(), varNames, usedNames );
            Map<String, String> elseVars = new HashMap<>( beforeIf );
            transformBlock( ifStmt.getElseBlock(), elseVars, usedNames );
        }
        else if( stmt instanceof BlockStatement )
        {
            transformBlock( stmt, varNames, usedNames );
        }
    }

    private void transformBlock(Statement block, Map<String, String> varNames, Set<String> usedNames)
    {
        if( block instanceof BlockStatement )
        {
            for( Statement inner : ( (BlockStatement)block ).getStatements() )
                transformStatement( inner, varNames, usedNames );
        }
        else if( block instanceof IfStatement )
        {
            transformStatement( block, varNames, usedNames );
        }
    }

    private void transformEmit(Statement emit, Map<String, String> varNames)
    {
        if( ! ( emit instanceof ExpressionStatement ) )
            return;
        ExpressionStatement exprStmt = (ExpressionStatement)emit;
        Expression expr = exprStmt.getExpression();
        if( expr instanceof BinaryExpression )
        {
            BinaryExpression bin = (BinaryExpression)expr;
            bin.setRightExpression( renameVars( bin.getRightExpression(), varNames ) );
        }
        else if( expr instanceof VariableExpression )
        {
            String name = ( (VariableExpression)expr ).getName();
            String resolved = varNames.getOrDefault( name, name );
            if( !name.equals( resolved ) )
            {
                exprStmt.setExpression( new BinaryExpression(
                        new VariableExpression( name ),
                        Token.newSymbol( Types.ASSIGN, -1, -1 ),
                        new VariableExpression( resolved ) ) );
            }
        }
    }

    private String allocate(String name, Map<String, String> varNames, Set<String> usedNames)
    {
        String result = name;
        int index = 1;
        while( !usedNames.add( result ) )
            result = name + "_" + index++;
        varNames.put( name, result );
        return result;
    }

    private Expression renameVars(Expression expr, Map<String, String> varNames)
    {
        if( expr == null || varNames.isEmpty() )
            return expr;

        Set<String> shadowed = new HashSet<>();
        ClassCodeExpressionTransformer transformer = new ClassCodeExpressionTransformer()
        {
            @Override
            protected SourceUnit getSourceUnit()
            {
                return null;
            }

            @Override
            public Expression transform(Expression exp)
            {
                if( exp instanceof VariableExpression )
                {
                    String name = ( (VariableExpression)exp ).getName();
                    if( !shadowed.contains( name ) && varNames.containsKey( name ) )
                    {
                        String renamed = varNames.get( name );
                        if( !renamed.equals( name ) )
                            return new VariableExpression( renamed );
                    }
                    return exp;
                }
                if( exp instanceof ClosureExpression )
                {
                    ClosureExpression closure = (ClosureExpression)exp;
                    Set<String> added = new HashSet<>();
                    if( closure.getParameters() != null )
                    {
                        for( Parameter p : closure.getParameters() )
                        {
                            if( shadowed.add( p.getName() ) )
                                added.add( p.getName() );
                        }
                    }
                    try
                    {
                        return super.transform( exp );
                    }
                    finally
                    {
                        shadowed.removeAll( added );
                    }
                }
                return super.transform( exp );
            }
        };
        return transformer.transform( expr );
    }
}