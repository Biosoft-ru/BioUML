package biouml.plugins.wdl.nextflow;

import java.util.ArrayList;
import java.util.List;

import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;

public class ConditionalProcessor extends NextFlowVelocityHelper
{
    private int conditionalIndex = 0;
    private final ScatterProcessor scatterProcessor;

    public ConditionalProcessor(Diagram diagram)
    {
        super( diagram );
        scatterProcessor = new ScatterProcessor( diagram );
    }

    public String printConditional(Compartment conditional)
    {
        StringBuilder sb = new StringBuilder();
        printConditional( conditional, sb, null );
        return sb.toString();
    }

    private void printConditional(Compartment conditional, StringBuilder sb, String parentCondition)
    {
        String conditionName = "if_" + ( ++conditionalIndex );
        String condition = findCondition( conditional );

        if( parentCondition != null )
            condition = "conditionalInput(" + parentCondition + ", " + condition + ")";

        sb.append( "\n " );
        sb.append( conditionName );
        sb.append( " = conditionalChannel(" );
        sb.append( condition );
        sb.append( ")" );

        List<Node> nodes = WorkflowUtil.orderCallsScatters( conditional );

        for( Node node : nodes )
        {
            if( isExpression( node ) )
            {
                printExpression( node, sb, conditionName );
            }
            else if( isCall( node ) )
            {
                printCall( (Compartment)node, sb, conditionName );
            }
            else if( isConditional( node ) )
            {
                printConditional( (Compartment)node, sb, conditionName );
            }
            else if( WorkflowUtil.isCycle( node ) )
            {
                sb.append( scatterProcessor.printCycle( (Compartment)node, conditionName ) );
            }
        }
    }

    private void printExpression(Node node, StringBuilder sb, String conditionName)
    {
        String name = getName( node );
        String expression = name.endsWith( "_wrapped" ) ? getExpression( node ) : getCallEmit( node );

        sb.append( "\n " );
        sb.append( name );
        sb.append( " = conditionalInput(" );
        sb.append( conditionName );
        sb.append( ", " );
        sb.append( expression );
        sb.append( ").ifEmpty { wdlNull() }" );
    }

    private void printCall(Compartment call, StringBuilder sb, String conditionName)
    {
        List<Node> inputs = WorkflowUtil.getOrderedInputs( call );
        List<String> arguments = new ArrayList<>();

        for( Node input : inputs )
            arguments.add( getCallInputName( input ) );

        if( arguments.isEmpty() )
            throw new UnsupportedOperationException( "Conditional call without inputs: " + getCallName( call ) );

        arguments.set( 0, "conditionalInput(" + conditionName + ", " + arguments.get( 0 ) + ")" );

        String resultName = WorkflowUtil.getResultName( call );

        sb.append( "\n " );

        if( resultName != null )
            sb.append( resultName + " = " );

        sb.append( getCallName( call ) );
        sb.append( "( " );
        sb.append( String.join( ", ", arguments ) );
        sb.append( " )" );
    }
}
