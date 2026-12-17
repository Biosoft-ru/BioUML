package biouml.plugins.wdl.nextflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;
import biouml.plugins.wdl.parser2.VariableRenamer;
import one.util.streamex.StreamEx;

public class ScatterProcessor extends NextFlowVelocityHelper
{
    private int conditionalContextIndex = 0;
    private int scatterContextIndex = 0;
    public ScatterProcessor(Diagram diagram)
    {
        super( diagram );
    }
    
    public String printCycle(Compartment cycle)
    {
        return printCycle( cycle, null );
    }

    public String printCycle(Compartment cycle, String conditionName)
    {
        StringBuilder sb = new StringBuilder();

        List<Node> contextNodes = new ArrayList<>();

        Node cycleVariable = WorkflowUtil.getCycleVariableNode( cycle );
        contextNodes.add( cycleVariable );

        conditionalContextIndex = 0;
        scatterContextIndex = 0;

        String array = getCycleName( cycle );

        if( conditionName != null )
            array = "conditionalInput(" + conditionName + ", " + array + ")";

        sb.append( "\n context = createScatter(" );
        sb.append( array );
        sb.append( ")" );
        
        addExternalCollectedValues( cycle, contextNodes, sb, "context" );
        printCycleContent( cycle, contextNodes, sb, "context" );

        return sb.toString();
    }
    
    private void printCycleContent(Compartment cycle, List<Node> contextNodes, StringBuilder sb, String contextName)
    {
        List<Node> nodes = WorkflowUtil.orderCallsScatters( cycle );
        for( Node node : nodes )
        {
            if( isExpression( node ) )
            {
                printExpressionInCycle( node, contextNodes, sb, contextName );
            }
            else if( isCall( node ) )
            {
                printCallInCycle( (Compartment)node, contextNodes, sb, new ArrayList<>(), contextName );
            }
            else if( isConditional( node ) )
            {
                printConditionalInCycle( (Compartment)node, contextNodes, sb, new ArrayList<>(), contextName );
            }
            else if( WorkflowUtil.isCycle( node ) )
            {
                printNestedCycle( (Compartment)node, contextNodes, sb, contextName );
            }
        }
    }
    
    private void printNestedCycle(Compartment cycle, List<Node> contextNodes, StringBuilder sb, String contextName)
    {
        String nestedContextName = "scatter_" + ( ++scatterContextIndex ) + "_context";
        List<Node> nestedContextNodes = new ArrayList<>( contextNodes );
        sb.append( "\n " );
        sb.append( nestedContextName );
        sb.append( " = addScatter(" );
        sb.append( contextName );
        sb.append( ", " );
        sb.append( getCycleName( cycle ) );
        sb.append( ")" );
        nestedContextNodes.add( WorkflowUtil.getCycleVariableNode( cycle ) );
        printCycleContent( cycle, nestedContextNodes, sb, nestedContextName );
    }
    
    private void printConditionalNestedCycle(Compartment cycle, List<Node> contextNodes, StringBuilder sb, String conditionalContextName)
    {
        Node cycleVariable = WorkflowUtil.getCycleVariableNode( cycle );
        scatterContextIndex++;
        String scatterContextName;
        if( scatterContextIndex == 1 )
        {
            scatterContextName = "scatter_context";
        }
        else
        {
            scatterContextName = "scatter_" + scatterContextIndex + "_context";
        }
        sb.append( "\n " );
        sb.append( scatterContextName );
        sb.append( " = addScatter(" );
        sb.append( conditionalContextName );
        sb.append( ", " );
        sb.append( getCycleName( cycle ) );
        sb.append( ")" );
        contextNodes.add( cycleVariable );
        printCycleContent( cycle, contextNodes, sb, scatterContextName );
    }
    public void printExpressionInCycle(Node node, List<Node> contextNodes, StringBuilder sb)
    {
        printExpressionInCycle( node, contextNodes, sb, "context" );
    }
    private void printExpressionInCycle(Node node, List<Node> contextNodes, StringBuilder sb, String contextName)
    {
        String name = getName( node );

        if( ( name.endsWith( "_wrapped" ) || name.endsWith( "_collected" ) ) && contextNodes.contains( node ) )
            return;

        sb.append( "\n " );

        if( name.endsWith( "_collected" ) )
        {
            sb.append( name );
            sb.append( " = " );
            sb.append( getCollectedExpression( node ) );

            sb.append( "\n " );
            sb.append( contextName );
            sb.append( " = addValue(" );
            sb.append( contextName );
            sb.append( ", " );
            sb.append( name );
            sb.append( ")" );

            contextNodes.add( node );

            return;
        }

        if( name.endsWith( "_wrapped" ) )
        {
            printWrapperInCycle( node, contextNodes, sb, null, contextName );
            return;
        }

        String expression = prepareExpression( getCallEmit( node ), contextNodes );

        sb.append( name );
        sb.append( " = " );
        sb.append( printContextMap( expression, contextNodes, contextName ) );

        sb.append( "\n " );
        sb.append( contextName );
        sb.append( " = addValue(" );
        sb.append( contextName );
        sb.append( ", " );
        sb.append( name );
        sb.append( ")" );

        contextNodes.add( node );
    }
    
    private String getCollectedExpression(Node node)
    {
        String expression = getExpression( node );
        if( isScatterCollection( node ) )
        {
            int depth = WorkflowUtil.getParentCycles( node ).size();
            expression += ".flatMap { groups -> groups }".repeat( depth );
        }
        return expression;
    }
    
    private void printConditionalCollectedExpression(Node node, List<Node> parentContextNodes, List<Node> conditionalContextNodes,
            StringBuilder sb, String parentContextName, String conditionalContextName)
    {
        String name = getName( node );
        /*
         * Temporary channel name.
         *
         * Important:
         * this is NOT the same as the closure argument.
         */
        String collectedValueName = name + "_value";
        sb.append( "\n " );
        sb.append( collectedValueName );
        sb.append( " = " );
        sb.append(getCollectedExpression(node));
        /*
         * Restore missing rows into parent context.
         */
        sb.append( "\n " );
        sb.append( parentContextName );
        sb.append( " = addConditionalValue(" );
        sb.append( parentContextName );
        sb.append( ", " );
        sb.append( collectedValueName );
        sb.append( ", " );
        sb.append( conditionalContextName );
        sb.append( ")" );
        /*
         * Keep the collected value in the conditional context as well:
         * subsequent calls inside the if must receive the value for the
         * current outer scatter iteration, not a channel of all results.
         */
        sb.append( "\n " );
        sb.append( conditionalContextName );
        sb.append( " = addValue(" );
        sb.append( conditionalContextName );
        sb.append( ", " );
        sb.append( collectedValueName );
        sb.append( ")" );
        conditionalContextNodes.add( node );
        /*
         * The parent context also carries the collected value, including
         * the missing rows restored by addConditionalValue().
         */
        parentContextNodes.add( node );
        /*
         * Closure argument is:
         *
         * result_collected_v
         *
         * not:
         *
         * result_collected_value
         */
        sb.append( "\n " );
        sb.append( name );
        sb.append( " = " );
        sb.append( printContextMap( getContextArgumentName( node ), parentContextNodes, parentContextName ) );
        sb.append( ".toList()" );
    }

    private void printWrapperInCycle(Node node, List<Node> contextNodes, StringBuilder sb, String condition, String contextName)
    {
        // A simple wrapper may already have been emitted with its call.
        if( contextNodes.contains( node ) )
            return;

        String name = getName( node );
        String expression = WorkflowUtil.getExpression( node );
        List<Node> sources = WorkflowUtil.getSources( node ).toList();
        List<Node> orderedSources = new ArrayList<>();
        String wrappedSources = node.getAttributes().getValueAsString( "wrappedSources" );

        if( wrappedSources != null && !wrappedSources.isEmpty() )
        {
            for( String sourceName : wrappedSources.split( "," ) )
            {
                String finalName = sourceName.trim();
                Node source = sources.stream().filter( n -> getName( n ).equals( finalName ) ).findFirst()
                        .orElseThrow( () -> new IllegalStateException( "Wrapper source not found: " + finalName ) );
                orderedSources.add( source );
            }
        }
        else
        {
            if( sources.size() != 1 )
                throw new IllegalStateException( "Missing wrappedSources for wrapper: " + name );
            orderedSources.add( sources.get( 0 ) );
        }

        List<String> guards = new ArrayList<>();
        for( int i = 0; i < orderedSources.size(); i++ )
        {
            String sourceValueName = getContextArgumentName( orderedSources.get( i ) );
            String replaced = renameVariable( expression, "x" + ( i + 1 ), sourceValueName );
            if( replaced == null || replaced.isEmpty() )
                throw new IllegalStateException( "Cannot rename wrapper argument x" + ( i + 1 ) + " in " + name );
            expression = replaced;
            guards.add( sourceValueName + " != wdlNull()" );
        }

        if( condition != null )
        {
            String allGuards = String.join( " && ", guards );
            String guard = allGuards.isEmpty() ? condition : "(" + condition + ") && (" + allGuards + ")";
            expression = "(" + guard + ") ? (" + expression + ") : wdlNull()";
        }

        sb.append( name );
        sb.append( " = " );
        sb.append( printContextMap( expression, contextNodes, contextName ) );
        sb.append( "\n " );
        sb.append( contextName );
        sb.append( " = addValue(" );
        sb.append( contextName );
        sb.append( ", " );
        sb.append( name );
        sb.append( ")" );
        contextNodes.add( node );
    }

    public void printCallInCycle(Compartment call, List<Node> contextNodes, StringBuilder sb)
    {
        printCallInCycle( call, contextNodes, sb, new ArrayList<>(), "context" );
    }
    private void printCallInCycle(Compartment call, List<Node> contextNodes, StringBuilder sb, List<Compartment> conditionals,
            String parentContextName)
    {
        List<Node> inputs = WorkflowUtil.getOrderedInputs( call );
        List<String> inputNames = new ArrayList<>();
        List<String> inputDeclarations = new ArrayList<>();
        sb.append( "\n" );
        String contextName = parentContextName;
        String condition = null;
        if( !conditionals.isEmpty() )
        {
            String originalCondition = StreamEx.of( conditionals ).map( c -> findCondition( c ) ).joining( "&&" );
            condition = prepareExpression( originalCondition, contextNodes );
            contextName = getCallName( call ) + "_context";
            sb.append( " " );
            sb.append( contextName );
            sb.append( " = condition(" );
            sb.append( parentContextName );
            sb.append( ") { " );
            sb.append( getContextArguments( contextNodes ) );
            sb.append( " -> " );
            sb.append( condition );
            sb.append( " }\n" );
        }
        for( Node input : inputs )
        {
            List<Node> cycledSources = getCycledSources( input );
            if( cycledSources.isEmpty() && conditionals.isEmpty() )
            {
                inputNames.add( getCallInputName( input ) );
            }
            else
            {
                String inputName = createInputName( input );
                String expression = WorkflowUtil.getExpression( input );
                String value = expression == null || expression.isBlank()
                        ? printContextMap( getCallInputName( input ), contextNodes, contextName )
                        : printInputInCycle( input, contextNodes, contextName );
                inputDeclarations.add( inputName + " = " + value );
                inputNames.add( inputName );
            }
        }
        if( !inputDeclarations.isEmpty() )
        {
            sb.append( StreamEx.of( inputDeclarations ).joining( "\n ", " ", "" ) );
            sb.append( "\n" );
        }
        String resultName = WorkflowUtil.getResultName( call );
        sb.append( " " );
        if( resultName != null )
        {
            sb.append( resultName );
            sb.append( " = " );
        }
        sb.append( getCallName( call ) );
        sb.append( "( " );
        sb.append( StreamEx.of( inputNames ).joining( ", " ) );
        sb.append( " )" );
        addCallOutputsToContext( call, contextNodes, sb, condition == null ? null : contextName, parentContextName );
    }
    
    private String printInputInCycle(Node input, List<Node> contextNodes, String contextName)
    {
        String expression = prepareExpression( getCallEmit( input ), contextNodes );

        for( Node source : WorkflowUtil.getSources( input ) )
        {
            if( contextNodes.contains( source ) )
                continue;

            if( !isExpression( source ) )
                continue;

            String sourceExpression = WorkflowUtil.getExpression( source );

            if( sourceExpression != null && sourceExpression.trim().endsWith( ".toList()" ) )
            {
                String name = getName( source );
                expression = renameVariable( expression, name, name + ".getVal()" );
            }
        }

        return printContextMap( expression, contextNodes, contextName );
    }
    
    private String printContextMap(String expression, List<Node> contextNodes, String contextName)
    {
        return "calcInScatter(" + contextName + ") { " + getContextArguments( contextNodes ) + " -> " + expression + " }";
    }
    private String createInputName(Node input)
    {
        return getCallName( input.getCompartment() ) + "_input_" + getName( input );
    }
    private void addCallOutputsToContext(Compartment call, List<Node> contextNodes, StringBuilder sb, String conditionalContext,
            String parentContextName)
    {
        List<Node> outputs = WorkflowUtil.getOutputs( call );
        if( outputs.isEmpty() )
            return;

        List<Node> contextOutputs = new ArrayList<>();
        List<String> channels = new ArrayList<>();
        for( Node output : outputs )
        {
            String channel = getCallOutputChannel( call, output );
            Node wrapper = getDirectWrapper( call, output );
            if( wrapper == null )
            {
                contextOutputs.add( output );
                channels.add( channel );
                continue;
            }

            // Apply the wrapper before inserting the result into the context.
            // For a conditional call, keep the mapped channel separate from
            // the channel reconstructed with missing rows below.
            String name = getName( wrapper );
            String mappedName = conditionalContext == null ? name : name + "_mapped";
            String expression = WorkflowUtil.getExpression( wrapper );
            if( conditionalContext != null )
                expression = "(x1 != wdlNull()) ? (" + expression + ") : wdlNull()";

            sb.append( "\n " );
            sb.append( mappedName );
            sb.append( " = " );
            sb.append( channel );
            sb.append( ".map { x1 -> " );
            sb.append( expression );
            sb.append( " }" );
            contextOutputs.add( wrapper );
            channels.add( mappedName );
        }

        boolean single = contextOutputs.size() == 1;
        sb.append( "\n " );
        sb.append( parentContextName );
        sb.append( " = " );
        if( conditionalContext == null )
            sb.append( single ? "addValue(" : "addValues(" );
        else
            sb.append( single ? "addConditionalValue(" : "addConditionalValues(" );
        sb.append( parentContextName );
        sb.append( ", " );
        if( !single )
            sb.append( "[" );
        sb.append( String.join( ", ", channels ) );
        if( !single )
            sb.append( "]" );
        if( conditionalContext != null )
        {
            sb.append( ", " );
            sb.append( conditionalContext );
        }
        sb.append( ")" );

        contextNodes.addAll( contextOutputs );

        // Restore standalone output channels. An unconditional direct wrapper
        // already provides the correctly ordered standalone channel.
        for( Node output : contextOutputs )
        {
            boolean directWrapper = !outputs.contains( output );
            if( directWrapper && conditionalContext == null )
                continue;

            String outputName = directWrapper ? getName( output ) : getCallName( call ) + "_" + getName( output );
            sb.append( "\n " );
            sb.append( outputName );
            sb.append( " = " );
            sb.append( printContextMap( getContextArgumentName( output ), contextNodes, parentContextName ) );
        }
    }

    private Node getDirectWrapper(Compartment call, Node output)
    {
        List<Node> targets = output.edges().filter( edge -> edge.getInput().equals( output ) )
                .map( edge -> edge.getOtherEnd( output ) ).distinct().toList();
        if( targets.size() != 1 )
            return null;

        Node wrapper = targets.get( 0 );
        if( !isExpression( wrapper ) || wrapper.getCompartment() != call.getCompartment()
                || !getName( wrapper ).equals( getCallName( call ) + "_" + getName( output ) + "_wrapped" ) )
            return null;

        // Do not optimize wrappers depending on multiple outputs or other
        // values, or outputs that are also consumed directly elsewhere.
        List<Node> sources = WorkflowUtil.getSources( wrapper ).toList();
        if( sources.size() != 1 || !sources.get( 0 ).equals( output ) )
            return null;

        String wrappedSources = wrapper.getAttributes().getValueAsString( "wrappedSources" );
        if( wrappedSources != null && !wrappedSources.isEmpty() && !wrappedSources.trim().equals( getName( output ) ) )
            return null;

        String expression = WorkflowUtil.getExpression( wrapper );
        return expression != null && !expression.trim().isEmpty() ? wrapper : null;
    }

    private String getCallOutputChannel(Compartment call, Node output)
    {
        String resultName = WorkflowUtil.getResultName( call );
        if( resultName != null )
        {
            return resultName + "." + getName( output );
        }
        return getCallName( call ) + ".out." + getName( output );
    }
    public void printConditionalInCycle(Compartment conditional, List<Node> contextNodes, StringBuilder sb)
    {
        printConditionalInCycle( conditional, contextNodes, sb, new ArrayList<>(), "context" );
    }
    private void printConditionalInCycle(Compartment conditional, List<Node> contextNodes, StringBuilder sb,
            List<Compartment> parentConditionals, String parentContextName)
    {
        List<Compartment> conditionals = new ArrayList<>( parentConditionals );
        conditionals.add( conditional );
        List<Node> nodes = WorkflowUtil.orderCallsScatters( conditional );
        boolean hasNestedCycle = false;
        for( Node node : nodes )
        {
            if( WorkflowUtil.isCycle( node ) )
            {
                hasNestedCycle = true;
                break;
            }
        }
        if( hasNestedCycle )
        {
            printConditionalWithNestedCycle( conditional, contextNodes, sb, conditionals, parentContextName, nodes );
            return;
        }
        /*
         * Old behavior for normal conditional.
         */
        for( Node node : nodes )
        {
            if( isExpression( node ) )
            {
                String condition = StreamEx.of( conditionals ).map( c -> findCondition( c ) ).joining( "&&" );
                condition = prepareExpression( condition, contextNodes );
                String name = getName( node );
                if( name.endsWith( "_wrapped" ) )
                {
                    if( contextNodes.contains( node ) )
                        continue;
                    sb.append( "\n " );
                    printWrapperInCycle( node, contextNodes, sb, condition, parentContextName );
                    continue;
                }
                String expression = prepareExpression( getExpression( node ), contextNodes );
                String conditionalExpression = "(" + condition + ") ? " + expression + " : wdlNull()";
                sb.append( "\n " );
                sb.append( name );
                sb.append( " = " );
                sb.append( printContextMap( conditionalExpression, contextNodes, parentContextName ) );
                sb.append( "\n " );
                sb.append( parentContextName );
                sb.append( " = addValue(" );
                sb.append( parentContextName );
                sb.append( ", " );
                sb.append( name );
                sb.append( ")" );
                contextNodes.add( node );
            }
            else if( isCall( node ) )
            {
                printCallInCycle( (Compartment)node, contextNodes, sb, conditionals, parentContextName );
            }
            else if( isConditional( node ) )
            {
                printConditionalInCycle( (Compartment)node, contextNodes, sb, conditionals, parentContextName );
            }
        }
    }
    private void printConditionalWithNestedCycle(Compartment conditional, List<Node> parentContextNodes, StringBuilder sb,
            List<Compartment> conditionals, String parentContextName, List<Node> nodes)
    {
        String originalCondition = StreamEx.of( conditionals ).map( c -> findCondition( c ) ).joining( "&&" );
        String condition = prepareExpression( originalCondition, parentContextNodes );
        String conditionalContextName = "if_" + ( ++conditionalContextIndex ) + "_context";
        sb.append( "\n " );
        sb.append( conditionalContextName );
        sb.append( " = condition(" );
        sb.append( parentContextName );
        sb.append( ") { " );
        sb.append( getContextArguments( parentContextNodes ) );
        sb.append( " -> " );
        sb.append( condition );
        sb.append( " }" );
        List<Node> conditionalContextNodes = new ArrayList<>( parentContextNodes );
        List<String> cycleNames = new ArrayList<>();
        for( Node node : nodes )
        {
            if( WorkflowUtil.isCycle( node ) )
            {
                cycleNames.add( getCycleName( (Compartment)node ) );
            }
        }
        /*
         * The diagram can contain two nodes with the same collected name:
         * collectScatter(...) for the nested scatter and a later, flat
         * channel.toList() node. Only the first is meaningful here.
         * Prefer collectScatter even if orderCallsScatters() returns the
         * duplicate toList() node first.
         */
        Map<String, Node> collectedNodes = new LinkedHashMap<>();
        for( Node node : nodes )
        {
            if( isExpression( node ) && getName( node ).endsWith( "_collected" ) )
            {
                String name = getName( node );
                Node previous = collectedNodes.get( name );
                if( previous == null || ( !isScatterCollection( previous ) && isScatterCollection( node ) ) )
                    collectedNodes.put( name, node );
            }
        }
        for( Node node : nodes )
        {
            if( isExpression( node ) )
            {
                String name = getName( node );
                if( name.endsWith( "_collected" ) )
                {
                    if( collectedNodes.get( name ) != node )
                        continue;
                    printConditionalCollectedExpression( node, parentContextNodes, conditionalContextNodes, sb,
                            parentContextName, conditionalContextName );
                    continue;
                }
                if( name.endsWith( "_wrapped" ) )
                {
                    if( conditionalContextNodes.contains( node ) )
                        continue;
                    sb.append( "\n " );
                    printWrapperInCycle( node, conditionalContextNodes, sb, null, conditionalContextName );
                    continue;
                }
                String expression = prepareExpression( getExpression( node ), conditionalContextNodes );
                /*
                 * Array used as nested scatter collection.
                 *
                 * Example:
                 *
                 * j_array =
                 *     calcInScatter(if_1_context) {
                 *         i_v -> inner_values
                 *     }
                 *
                 * It is NOT appended to if_1_context.
                 */
                if( cycleNames.contains( name ) )
                {
                    sb.append( "\n " );
                    sb.append( name );
                    sb.append( " = " );
                    sb.append( printContextMap( expression, conditionalContextNodes, conditionalContextName ) );
                    continue;
                }
                sb.append( "\n " );
                sb.append( name );
                sb.append( " = " );
                sb.append( printContextMap( expression, conditionalContextNodes, conditionalContextName ) );
                sb.append( "\n " );
                sb.append( conditionalContextName );
                sb.append( " = addValue(" );
                sb.append( conditionalContextName );
                sb.append( ", " );
                sb.append( name );
                sb.append( ")" );
                conditionalContextNodes.add( node );
            }
            else if( WorkflowUtil.isCycle( node ) )
            {
                printNestedCycle( (Compartment)node, conditionalContextNodes, sb, conditionalContextName );
            }
            else if( isCall( node ) )
            {
                printCallInCycle( (Compartment)node, conditionalContextNodes, sb, new ArrayList<>(), conditionalContextName );
            }
            else if( isConditional( node ) )
            {
                printConditionalInCycle( (Compartment)node, conditionalContextNodes, sb, conditionals, conditionalContextName );
            }
        }

        // Restore values that were produced only in the conditional context.
        List<Node> localNodes = new ArrayList<>( conditionalContextNodes );
        localNodes.removeAll( parentContextNodes );
        if( !localNodes.isEmpty() )
        {
            // Match the parent context's columns without re-evaluating the condition.
            String selectedContextName = conditionalContextName + "_selected";
            sb.append( "\n " );
            sb.append( selectedContextName );
            sb.append( " = " );
            sb.append( printContextMap( "[" + getContextArguments( parentContextNodes ) + "]",
                    conditionalContextNodes, conditionalContextName ) );

            String valueChannels = StreamEx.of( localNodes ).map( node ->
                    isCall( node.getCompartment() ) ? getCallName( node.getCompartment() ) + "_" + getName( node ) : getName( node ) )
                    .joining( ", " );
            sb.append( "\n " );
            sb.append( parentContextName );
            sb.append( " = addConditionalValues(" );
            sb.append( parentContextName );
            sb.append( ", [" );
            sb.append( valueChannels );
            sb.append( "], " );
            sb.append( selectedContextName );
            sb.append( ")" );
            parentContextNodes.addAll( localNodes );

            for( Node node : localNodes )
            {
                String name = isCall( node.getCompartment() ) ? getCallName( node.getCompartment() ) + "_" + getName( node ) : getName( node );
                sb.append( "\n " );
                sb.append( name );
                sb.append( " = " );
                sb.append( printContextMap( getContextArgumentName( node ), parentContextNodes, parentContextName ) );
            }
        }
    }
    private boolean isScatterCollection(Node node)
    {
        String expression = getExpression( node );
        return expression != null && expression.trim().startsWith( "collectScatter(" );
    }
    private String prepareExpression(String expression, List<Node> contextNodes)
    {
        Map<String, String> replacements = new LinkedHashMap<>();
        for( Node contextNode : contextNodes )
        {
            String oldName = getName( contextNode );
            String newName = getContextArgumentName( contextNode );
            Compartment parent = contextNode.getCompartment();
            if( isCall( parent ) )
            {
                String callName = getCallName( parent );
                replacements.put( callName + ".out." + oldName, newName );
                replacements.put( callName + "." + oldName, newName );
                String resultName = WorkflowUtil.getResultName( parent );
                if( resultName != null )
                {
                    replacements.put( resultName + "." + oldName, newName );
                    replacements.put( resultName + ".out." + oldName, newName );
                }
            }
            else
            {
                replacements.put( oldName, newName );
            }
        }
        return VariableRenamer.replaceReferences( expression, replacements );
    }
    private String getContextArgumentName(Node node)
    {
        String name = getName( node );
        Compartment parent = node.getCompartment();
        if( WorkflowUtil.isCall( parent ) )
        {
            return getCallName( parent ) + "_" + name + "_v";
        }
        return name + "_v";
    }
    private String getContextArguments(List<Node> contextNodes)
    {
        return StreamEx.of( contextNodes ).map( this::getContextArgumentName ).joining( "," );
    }
    private String renameVariable(String expression, String oldName, String newName)
    {
        return VariableRenamer.replaceReference( expression, oldName, newName );
    }
    private static List<Node> getCycledSources(Node expression)
    {
        List<Node> result = new ArrayList<>();
        for( Node source : WorkflowUtil.getSources( expression ) )
        {
            if( isArrayVariable( source ) )
            {
                result.add( source );
            }
        }
        return result;
    }
    private static boolean isArrayVariable(Node node)
    {
        if( WorkflowUtil.isCycleVariable( node ) )
        {
            return true;
        }
        Compartment parent = node.getCompartment();
        if( WorkflowUtil.isCall( parent ) && isInsideCycle( parent ) )
        {
            return true;
        }
        for( Node source : WorkflowUtil.getSources( node ) )
        {
            if( isArrayVariable( source ) )
            {
                return true;
            }
        }
        return false;
    }
    
    private void addExternalCollectedValues(Compartment cycle, List<Node> contextNodes, StringBuilder sb, String contextName)
    {
        Set<Node> externalSources = new LinkedHashSet<>();

        for( Node node : cycle.recursiveStream().select( Node.class ).toList() )
        {
            for( Node source : WorkflowUtil.getSources( node ) )
            {
                if( WorkflowUtil.isInside( source, cycle ) )
                    continue;

                if( contextNodes.contains( source ) )
                    continue;

                if( !isExpression( source ) )
                    continue;

                String expression = getExpression( source );

                if( expression != null && expression.trim().endsWith( ".toList()" ) )
                    externalSources.add( source );
            }
        }

        for( Node source : externalSources )
        {
            sb.append( "\n " );
            sb.append( contextName );
            sb.append( " = addValue(" );
            sb.append( contextName );
            sb.append( ", " );
            sb.append( getName( source ) );
            sb.append( ")" );
            contextNodes.add( source );
        }
    }
}