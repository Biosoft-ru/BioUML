package biouml.plugins.wdl.nextflow;

import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

import com.developmentontheedge.beans.DynamicProperty;

import biouml.model.Compartment;
import biouml.model.DefaultSemanticController;
import biouml.model.Diagram;
import biouml.model.DiagramElementGroup;
import biouml.model.Edge;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;
import biouml.plugins.wdl.diagram.DiagramGenerator;
import biouml.plugins.wdl.diagram.ExpressionProperties;
import biouml.plugins.wdl.diagram.WDLConstants;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.parser2.AstArray;
import biouml.plugins.wdl.parser2.AstExpression;
import biouml.plugins.wdl.parser2.AstFunction;
import biouml.plugins.wdl.parser2.AstText;
import biouml.plugins.wdl.parser2.ExpressionParser;
import biouml.plugins.wdl.parser2.GlobProcessor;
import biouml.plugins.wdl.parser2.ParseException;
import biouml.plugins.wdl.parser2.SimpleNode;
import biouml.plugins.wdl.parser2.VariableRenamer;
import biouml.plugins.wdl.parser2.ExpressionParserTreeConstants;
import biouml.standard.type.Stub;
import one.util.streamex.StreamEx;

public class NextFlowPreprocessor
{
    private static Set<String> fileGenerators = Set.of( "write_lines", "write_tsv", "write_map", "write_object", "write_objects",
            "write_json" );

    private static final String VALUE_CHANNEL_ATTR = "nextflowValueChannel";
    public static final String AUTO_OUTPUT_NAME_ATTR = "wdlAutoOutputName";

    private String versionWDL = "1.2";
    private String publishDir = "";
    private Map<String, Diagram> allDiagrams = null;
    private Set<String> newVariables = new HashSet<>();

    public void setAllDiagrams(Map<String, Diagram> diagrams)
    {
        this.allDiagrams = diagrams;
    }

    public void setPublishDir(String publishDir)
    {
        this.publishDir = publishDir;
    }

    public static boolean isFunction(biouml.plugins.wdl.parser2.Node node, String name)
    {
        return node instanceof AstFunction && ( (AstFunction)node ).toString().equals( name );
    }

    public Diagram preprocess(Diagram diagram) throws Exception
    {
        Diagram result = diagram.clone( diagram.getOrigin(), diagram.getName() );
        // diagram.clone() shares attribute values that are not DynamicPropertySetSupport (e.g. ExpressionInfo)
        // with the original diagram, so in-place mutations below would leak into it.
        // Re-clone every EXPRESSION_INFO to restore the isolation (setExpressionInfo stores info.clone()).
        for( Node n : result.recursiveStream().select( Node.class ) )
        {
            ExpressionInfo info = WorkflowUtil.getExpressionInfo( n );
            if( info != null )
                WorkflowUtil.setExpressionInfo( n, info );
        }
        versionWDL = diagram.getAttributes().getValueAsString( WDLConstants.WDL_VERSION_ATTR );
        result.getAttributes().add( new DynamicProperty( WDLConstants.WDL_VERSION_ATTR, String.class, versionWDL ) );

        new ReservedNameProcessor( allDiagrams ).process( result );
        processArrays(result);
        processEmptyOutput( result );
        wrapProcesses( result );
        processGlob( result );
        processSameTaskCall( result );
        processWorkflowOutputs( result );

        // Keep only original workflow expressions, including expressions
        // extracted from the workflow output block. Technical expressions
        // created by later preprocessing steps must not be lifted again.
        Set<Node> workflowExpressions = result.recursiveStream().select( Node.class )
                .filter( NextFlowPreprocessor::isOrdinaryWorkflowExpression ).toSet();

        processConditionals( result );
        processFileGenerators( result );

        processCollect( result );
        processOut(result);
        
        for( Compartment task : WorkflowUtil.getTasks( result ) )
        {
            if( publishDir.isEmpty() )
                WorkflowUtil.setRuntimeProperty( task, "publishDir", "\"" + task.getName() + "\"" );
            else
                WorkflowUtil.setRuntimeProperty( task, "publishDir", "\"" + publishDir + "/" + task.getName() + "\"" );

//            for( Node input : WorkflowUtil.getInputs( task ) )
//            {
//                String expression = WorkflowUtil.getExpression( input );
//                if( expression != null && !expression.isEmpty() )
//                {
//                    String name = WorkflowUtil.getName( input );
//                    if (name.contains( "," ))
//                    {
//                        System.out.println( "" );
//                    }
//                    WorkflowUtil.addBeforeCommand( task,
//                            new ExpressionInfo( WorkflowUtil.getType( input ), name, "getDefault(" + name + ", " + expression + ")" ) );
//                }
//            }
            processDefaultInputs( task );

            boolean hasStdout = false;
            boolean hasStdErr = false;
            for( Node output : WorkflowUtil.getOutputs( task ) )
            {
                hasStdout = hasStdout || processStdout( output );
                hasStdErr = hasStdErr || processStderr( output );
            }
            processRuntime(task);
            processHints( task );
            processRequirementss( task );
            processCommand( task, hasStdout, hasStdErr );
            processBeforeCommand( diagram, task );
        }

        for( Node node : result.recursiveStream().select( Node.class ) )
        {
            String expression = WorkflowUtil.getExpression( node );
            if( expression == null || expression.isEmpty() )
                continue;

            if (WorkflowUtil.isOutput(node) && expression.contains( "if " ))
            {
                System.out.println( "" );
            }
            AstExpression astExpression = new ExpressionParser().parseExpression( expression );
            expression = new WDLNextflowFormatter().format( astExpression );

            Map<String, String> variables = new HashMap<>();
            if( WorkflowUtil.isCall( node.getCompartment() ) || WorkflowUtil.isTask( node.getCompartment() ) )
                variables = getVariables( node.getCompartment() );
            else
                variables = getVariables( WorkflowUtil.getEnclosingdWorkflow( node ) );
            
            for( Node source : WorkflowUtil.getSources( node ) )
            {
                String reference = getWorkflowSourceReference( source );

                if( reference != null )
                    variables.put( reference, WorkflowUtil.getType( source ) );
            }
            
            expression = processSep( expression, node );
            expression = processExpression( expression, variables );
            WorkflowUtil.setExpression( node, expression );


            String defaultValue = WorkflowUtil.getDefaultValue( node );
            if( defaultValue != null )
            {
                AstExpression ast = new ExpressionParser().parseExpression( defaultValue );
                defaultValue = new WDLNextflowFormatter().format( ast );
                defaultValue = processSep( defaultValue, node );
                defaultValue = processExpression( defaultValue, variables );
                WorkflowUtil.setDefaultValue( node, defaultValue );
            }
        }
        processWorkflowExpressions( workflowExpressions );
        return result;
    }

    private enum WorkflowValueKind
    {
        VALUE, CHANNEL, UNKNOWN
    }

    private static boolean isWorkflowScope(Compartment parent)
    {
        return parent instanceof Diagram || WorkflowUtil.isWorkflow( parent );
    }

    private static boolean isOrdinaryWorkflowExpression(Node node)
    {
        if (node instanceof Diagram)
            return false;
        Compartment parent = node.getCompartment();
        boolean workflowExpression = WorkflowUtil.isExpression( node ) && isWorkflowScope( parent );
        boolean callInput = WorkflowUtil.isInput( node ) && WorkflowUtil.isCall( parent ) && isWorkflowScope( parent.getCompartment() );
        return ( workflowExpression || callInput ) && node.getAttributes().getValue( "wrappedSources" ) == null;
    }

    /**
     * Lift expressions over the channels containing their WDL values.
     * The graph determines dependencies; VariableRenamer handles references.
     * Scatter expressions and synthetic channel operators are handled elsewhere.
     */
    private static void processWorkflowExpressions(Set<Node> workflowExpressions)
    {
        Map<Node, WorkflowValueKind> kinds = new HashMap<>();

        for( Node node : workflowExpressions )
            processWorkflowExpression( node, workflowExpressions, kinds );

        // Keep the inferred channel kind available to ScatterProcessor.
        for( Entry<Node, WorkflowValueKind> entry : kinds.entrySet() )
        {
            if( entry.getValue() == WorkflowValueKind.CHANNEL )
                entry.getKey().getAttributes().add( new DynamicProperty( VALUE_CHANNEL_ATTR, Boolean.class, true ) );
        }
    }

    private static WorkflowValueKind processWorkflowExpression(Node node, Set<Node> workflowExpressions,
            Map<Node, WorkflowValueKind> kinds)
    {
        WorkflowValueKind known = kinds.get( node );
        if( known != null )
            return known;

        // Also guards against unexpectedly cyclic dependencies.
        kinds.put( node, WorkflowValueKind.UNKNOWN );

        String expression = WorkflowUtil.getExpression( node );
        if( expression == null || expression.isBlank() )
            return WorkflowValueKind.UNKNOWN;

        Map<String, String> replacements = new LinkedHashMap<>();
        int nextArgument = 1;

        for( Node source : WorkflowUtil.getSources( node ).distinct().toList() )
        {
            String reference = getWorkflowSourceReference( source );
            if( reference == null || reference.isEmpty() || replacements.containsKey( reference ) )
                continue;

            Compartment scope = node.getCompartment();
            if( WorkflowUtil.isCall( scope ) )
                scope = scope.getCompartment();
            WorkflowValueKind kind = getWorkflowSourceKind( source, scope, workflowExpressions, kinds );
            if( kind == WorkflowValueKind.VALUE )
                continue;

            // Avoid capturing ordinary variables already used in the expression.
            String parameter = "x" + nextArgument;
            while( expression.contains( parameter ) )
                parameter = "x" + ( ++nextArgument );

            // Some graph edges exist only to enforce execution order.
            // Do not introduce closure arguments for unreferenced dependencies.
            if( expression.equals( VariableRenamer.replaceReference( expression, reference, parameter ) ) )
                continue;

            // Conditional / other unsupported scopes have their own semantics.
            // Leave such expressions to the existing processing rather than
            // partially lifting an expression over a mixture of channels.
            if( kind == WorkflowValueKind.UNKNOWN )
                return WorkflowValueKind.UNKNOWN;

            replacements.put( reference, parameter );
            nextArgument++;
        }

        if( replacements.isEmpty() )
        {
            kinds.put( node, WorkflowValueKind.VALUE );
            return WorkflowValueKind.VALUE;
        }

        // A direct alias already refers to the correct channel.
        if( replacements.size() != 1 || !expression.trim().equals( replacements.keySet().iterator().next() ) )
        {
            String body = VariableRenamer.replaceReferences( expression, replacements );
            String channel = replacements.size() == 1
                    ? replacements.keySet().iterator().next()
                    : "mergeAll([" + String.join( ", ", replacements.keySet() ) + "])";

            String lifted = channel + ".map { " + String.join( ", ", replacements.values() ) + " -> " + body + " }";
            WorkflowUtil.setExpression( node, lifted );
        }

        kinds.put( node, WorkflowValueKind.CHANNEL );
        return WorkflowValueKind.CHANNEL;
    }

    /**
     * A channel representing one WDL value at workflow level.
     * Partial scatter collections and conditional scopes are handled separately.
     */
    public static boolean isWorkflowValueChannel(Node source)
    {
        Compartment parent = source.getCompartment();

        if( WorkflowUtil.isOutput( source ) && WorkflowUtil.isCall( parent ) )
            return isWorkflowScope( parent.getCompartment() );

        return isWorkflowScope( parent )
                && ( Boolean.TRUE.equals( source.getAttributes().getValue( VALUE_CHANNEL_ATTR ) )
                        || source.getAttributes().getValue( "wrappedSources" ) != null );
    }

    private static WorkflowValueKind getWorkflowSourceKind(Node source, Compartment workflow,
            Set<Node> workflowExpressions, Map<Node, WorkflowValueKind> kinds)
    {
        Compartment parent = source.getCompartment();
        Compartment scope = WorkflowUtil.isCall( parent ) ? parent.getCompartment() : parent;

        if( !workflow.equals( scope ) )
            return WorkflowValueKind.UNKNOWN;

        if( isWorkflowValueChannel( source ) )
            return WorkflowValueKind.CHANNEL;

        if( WorkflowUtil.isExternalParameter( source ) )
            return WorkflowValueKind.VALUE;

        if( workflowExpressions.contains( source ) )
            return processWorkflowExpression( source, workflowExpressions, kinds );

        return WorkflowValueKind.UNKNOWN;
    }

    public static String getWorkflowSourceReference(Node source)
    {
        Compartment parent = source.getCompartment();
        String name = WorkflowUtil.getName( source );

        if( WorkflowUtil.isOutput( source ) && WorkflowUtil.isCall( parent ) )
        {
            String resultName = WorkflowUtil.getResultName( parent );
            String prefix = resultName == null ? WorkflowUtil.getCallName( parent ) + ".out" : resultName;
            return prefix + "." + name;
        }

        return name;
    }

    private void processRuntime(Compartment task) throws ParseException
    {
        Map<String, String> runtime = WorkflowUtil.getRuntime( task );
        if( runtime == null )
            return;
        for( Entry<String, String> e: runtime.entrySet())
        {
           String value = e.getValue();
           String newValue = convertExpression( value, null, task );
           runtime.put( e.getKey(), newValue );
        }
        WorkflowUtil.setRuntime( task, runtime );
    }
    
    private void processHints(Compartment task) throws ParseException
    {
        Map<String, String> hints = WorkflowUtil.getHints( task );
        if (hints == null)
            return;
        for (Entry<String, String> e: hints.entrySet())
        {
           String value = e.getValue();
           String newValue = convertExpression( value, null, task );
           hints.put( e.getKey(), newValue );
        }
        WorkflowUtil.setHints( task, hints );
    }
    
    private void processRequirementss(Compartment task) throws ParseException
    {
        Map<String, String> requirements = WorkflowUtil.getRequirements( task );
        if (requirements == null)
            return;
        for (Entry<String, String> e: requirements.entrySet())
        {
           String value = e.getValue();
           String newValue = convertExpression( value, null, task );
           requirements.put( e.getKey(), newValue );
        }
        WorkflowUtil.setRequirements( task, requirements );
    }

    private void processCommand(Compartment task, boolean hasStdout, boolean hasStdErr)
    {
        String command = WorkflowUtil.getCommand( task );
        if( command == null )
            return;

        // Normalize source WDL placeholders before any command transformations.
        if( command.contains( "${" ) )
            command = normalizeCommand( command, usesDollarPlaceholders( task ) );

        ConversionResult converted = processComplexPlaceholders( command, getVariables( task ).keySet(), false );

        for( ExpressionInfo dec : converted.declarations )
            WorkflowUtil.addBeforeCommand( task, dec );

        command = converted.convertedCommand;
        command = dedent( command );

        if( hasStdout )
            command = processEcho( command );
        if( hasStdErr )
            command = processStdErr( command );

        command = processSepCommand( command, task );
        command = processBooleanCommand( command, task );
        command = processDefaultCommand( command, task );
        command = processCommandFunctions( command );
        command = formatCommand( command, getVariables( task ) );
        command = removeEscape( command );
        WorkflowUtil.setCommand( task, command );
    }

    // Adapt only this method if WorkflowUtil uses other command-type values.
    private static boolean usesDollarPlaceholders(Compartment task)
    {
        String type = String.valueOf( WorkflowUtil.getWDLCommandType( task ) ).trim();
        if( WDLConstants.BRACKET_COMMAND_TYPE.equals( type ) )
            return true;
        if( WDLConstants.ARROW_COMMAND_TYPE.equals( type )  )
            return false;

        throw new IllegalArgumentException( "Unknown WDL command type: " + type + " (task: " + task.getName() + ")" );
    }

    // Options precede the WDL expression in a command placeholder.
    private static final Pattern PLACEHOLDER_OPTION = Pattern.compile(
            "\\G\\s*(?:sep|default|true|false)\\s*=\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')\\s+" );

    static String renameCommandReferences(Compartment task, String command, Map<String, String> replacements)
    {
        if( command == null || replacements.isEmpty() )
            return command;

        if( command.contains( "${" ) )
            command = normalizeCommand( command, usesDollarPlaceholders( task ) );

        StringBuilder result = new StringBuilder();
        int index = 0;
        while( index < command.length() )
        {
            if( !isWdlPlaceholderStart( command, index ) )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            int end = findPlaceholderEnd( command, index );
            if( end < 0 )
                throw new IllegalArgumentException( "Unclosed WDL placeholder: " + task.getName() );

            String content = command.substring( index + 2, end );
            Matcher matcher = PLACEHOLDER_OPTION.matcher( content );
            int start = 0;
            while( matcher.find() )
                start = matcher.end();

            result.append( "~{" ).append( content, 0, start );
            String expression = content.substring( start );
            if( replacements.keySet().stream().anyMatch( expression::contains ) )
                expression = VariableRenamer.replaceReferences( expression, replacements );
            result.append( expression );
            result.append( "}" );
            index = end + 1;
        }
        return result.toString();
    }

    // Internal representation: only ~{...} denotes a WDL placeholder.
    private static String normalizeCommand(String command, boolean dollarPlaceholders)
    {
        if( !dollarPlaceholders || command == null )
            return command;

        StringBuilder result = new StringBuilder();
        int index = 0;
        while( index < command.length() )
        {
            if( isWdlPlaceholderStart( command, index ) || isUnescapedPlaceholderStart( command, index, '$' ) )
            {
                int end = findPlaceholderEnd( command, index );
                if( end < 0 )
                    throw new IllegalArgumentException( "Unclosed WDL placeholder at position " + index );

                result.append( "~{" ).append( command, index + 2, end + 1 );
                index = end + 1;
                continue;
            }
            result.append( command.charAt( index++ ) );
        }
        return result.toString();
    }

    private static boolean isWdlPlaceholderStart(String text, int index)
    {
        return isUnescapedPlaceholderStart( text, index, '~' );
    }

    private static boolean isUnescapedPlaceholderStart(String text, int index, char prefix)
    {
        if( index < 0 || index + 1 >= text.length() || text.charAt( index ) != prefix || text.charAt( index + 1 ) != '{' )
            return false;

        int backslashes = 0;
        for( int i = index - 1; i >= 0 && text.charAt( i ) == '\\'; i-- )
            backslashes++;
        return backslashes % 2 == 0;
    }

    // Escape literal command text for a Groovy triple-double-quoted string.
    // WDL placeholders become Groovy interpolations only at this final step.
    private static String formatCommand(String command, Map<String, String> variables)
    {
        StringBuilder result = new StringBuilder();
        int index = 0;
        while( index < command.length() )
        {
            if( isWdlPlaceholderStart( command, index ) )
            {
                int end = findPlaceholderEnd( command, index );
                if( end < 0 )
                    throw new IllegalArgumentException( "Unclosed WDL placeholder at position " + index );

                String expression = command.substring( index + 2, end ).trim();
                result.append( "${" ).append( expression ).append( "}" );
                if( "Directory".equals( variables.get( expression ) ) )
                    result.append( "/" );

                index = end + 1;
                continue;
            }

            char c = command.charAt( index++ );
            if( c == '$' || c == '\\' || c == '"' )
                result.append( '\\' );
            result.append( c );
        }
        return result.toString();
    }

    private void processBeforeCommand(Diagram diagram, Compartment task) throws Exception
    {
        Object beforeCommand = WorkflowUtil.getBeforeCommand( task );
        if( beforeCommand instanceof ExpressionInfo[] )
        {
            for( ExpressionInfo info : (ExpressionInfo[])beforeCommand )
            {
                String expression = info.getExpression();
                if (expression == null)
                    expression = "null";
                AstExpression ast = new ExpressionParser().parseExpression( expression );
                expression = new WDLNextflowFormatter().format( ast );
                expression = processExpression( expression, getVariables( task ) );
                String type = info.getType();
                if( type != null && type.replaceAll( "\\s+", "" ).equals( "Map[String,String]" ) )
                    expression = "coerceStringMap(" + expression + ")";
                info.setExpression( expression );
            }
        }
    }
    
    
    private String convertExpression(String expression, Diagram diagram, Compartment task) throws ParseException
    {
        if( expression == null || expression.isEmpty() )
            return expression;

        AstExpression ast = new ExpressionParser().parseExpression( expression );
        expression = new WDLNextflowFormatter().format( ast );

        return processExpression( expression, getVariables( task ) );
    }

    private boolean processStdout(Node output) throws ParseException
    {
        return processStream( output, "stdout", "stdout.txt" );
    }

    private boolean processStderr(Node output) throws ParseException
    {
        return processStream( output, "stderr", "stderr.txt" );
    }

    private boolean processStream(Node output, String functionName, String fileName) throws ParseException
    {
        String expression = WorkflowUtil.getExpression( output );

        if( expression == null || expression.isEmpty() )
            return false;

        AstExpression ast = new ExpressionParser().parseExpression( expression );

        if( !replaceStreamFunction( ast, functionName, fileName ) )
            return false;

        String newExpression = new WDLNextflowFormatter().format( ast );

        WorkflowUtil.setExpression( output, newExpression );

        ExpressionInfo info = WorkflowUtil.getExpressionInfo( output );
        if( info != null )
            info.setExpression( newExpression );

        return true;
    }

    private boolean replaceStreamFunction(biouml.plugins.wdl.parser2.Node node, String functionName, String fileName)
    {
        boolean found = false;

        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            biouml.plugins.wdl.parser2.Node child = node.jjtGetChild( i );

            if( isFunction( child, functionName ) )
            {
                AstText replacement = new AstText( ExpressionParserTreeConstants.JJTTEXT );
                replacement.setText( fileName );
                replacement.setQuote( '"' );
                replacement.jjtSetParent( node );

                node.jjtAddChild( replacement, i );
                found = true;
            }
            else
            {
                found |= replaceStreamFunction( child, functionName, fileName );
            }
        }

        return found;
    }

    private String generateNewVarName(String base)
    {
        String result = base;
        int i = 1;
        while( newVariables.contains( result ) )
        {
            result = base + i;
            i++;
        }
        newVariables.add( result );
        return result;
    }

    private String processSep(String expression, Node node) throws Exception
    {
        Set<String> seps = findSeps( expression );
        for( String sep : seps )
        {
            if( versionWDL.equals( "1.0" ) )
            {
                String name = getSepName( sep );
                expression = expression.replace( "\"" + sep + "\"", "stringify_wdl(" + name + ")" );
                expression = expression.replace( "\'" + sep + "\'", "stringify_wdl(" + name + ")" );
            }
            else
            {
                String name = getSepName( sep );
                String newName = generateNewVarName( name + "_joined" );
                String del = getSepDelimiter( sep );
                ExpressionInfo dec = new ExpressionInfo( "String", newName, name + ".join('" + del + "')" );
                ExpressionProperties properties = new ExpressionProperties();
                properties.setVariable( dec.getName() );
                properties.setType( dec.getType() );
                properties.setRhs( dec.getExpression() );

                Diagram diagram = Diagram.getDiagram( node );
                DiagramElementGroup deg = properties.createElements( diagram, new Point( 0, 0 ), null );
                Node newNode = (Node)deg.getElement();
                Set<String> arguments = new HashSet<>();
                arguments.add( name );
                WorkflowUtil.setArguments( newNode, arguments );
                diagram.put( newNode );
                Set<Node> argNodes = WorkflowUtil.findExpressionNodes( diagram, name );
                for( Node argNode : StreamEx.of( argNodes ) )
                {
                    Edge edge1 = new Edge( new Stub( null, argNode.getName() + " interact " + newNode.getName(), WDLConstants.LINK_TYPE ),
                            argNode, newNode );
                    diagram.put( edge1 );
                }
                Edge edge2 = new Edge( new Stub( null, newNode.getName() + " interact " + node.getName(), WDLConstants.LINK_TYPE ), newNode,
                        node );
                diagram.put( edge2 );
                expression = expression.replace( sep, "~{" + newName + "}" );
            }
        }
        return expression;
    }

//    private String processSepCommand2(String command, Compartment task)
//    {
//        Set<String> seps = findSeps( command );
//        Set<String> newNames = new HashSet<>();
//        for( String sep : seps )
//        {
//            String name = getSepName( sep );
//            String del = getSepDelimiter( sep );
//            String newName = name + "_joined";
//            int i = 1;
//            while( newNames.contains( newName ) )
//            {
//                newName = name + "_joined_" + i;
//                i++;
//            }
//            ExpressionInfo dec = new ExpressionInfo( "String", newName, "sep_wdl ( '" + del.replace( "'", "\\'" ) + "', " + name + ")" );
//            WorkflowUtil.addBeforeCommand( task, dec );
//            command = command.replace( sep, "~{" + newName + "}" );
//            newNames.add( newName );
//        }
//        return command;
//    }
    
    private String processSepCommand(String command, Compartment task)
    {
        Pattern pattern = Pattern.compile( "^\\s*sep\\s*=\\s*(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')\\s+(.+)$", Pattern.DOTALL );

        Set<String> newNames = new HashSet<>( getVariables( task ).keySet() );

        StringBuilder result = new StringBuilder();
        int index = 0;

        while( index < command.length() )
        {
            if( !isWdlPlaceholderStart( command, index ) )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            int end = findPlaceholderEnd( command, index );

            if( end < 0 )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            String content = command.substring( index + 2, end );
            Matcher matcher = pattern.matcher( content );

            if( !matcher.matches() )
            {
                result.append( command, index, end + 1 );
                index = end + 1;
                continue;
            }

            String delimiter = matcher.group( 1 );
            String expression = matcher.group( 2 ).trim();

            if( expression.matches( "(?s)^(default|true|false|sep)\\s*=.*" ) )
            {
                result.append( command, index, end + 1 );
                index = end + 1;
                continue;
            }

            String baseName = expression.matches( "[a-zA-Z_][a-zA-Z0-9_]*" ) ? expression + "_joined" : "sep_joined";

            String newName = baseName;
            int i = 1;

            while( !newNames.add( newName ) )
                newName = baseName + "_" + i++;

            ExpressionInfo dec = new ExpressionInfo( "String", newName, "sep_wdl(" + delimiter + ", " + expression + ")" );

            WorkflowUtil.addBeforeCommand( task, dec );

            result.append( "~{" ).append( newName ).append( "}" );

            index = end + 1;
        }

        return result.toString();
    }

    private String processBooleanCommand(String command, Compartment task)
    {
        String quoted = "(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')";
        Pattern pattern = Pattern.compile( "^\\s*(true|false)\\s*=\\s*(" + quoted + ")"
                + "\\s+(true|false)\\s*=\\s*(" + quoted + ")\\s+(.+)$", Pattern.DOTALL );

        StringBuilder result = new StringBuilder();
        int index = 0;
        int counter = 1;
        while( index < command.length() )
        {
            if( !isWdlPlaceholderStart( command, index ) )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            int end = findPlaceholderEnd( command, index );
            if( end < 0 )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            Matcher matcher = pattern.matcher( command.substring( index + 2, end ) );
            if( !matcher.matches() || matcher.group( 1 ).equals( matcher.group( 3 ) ) )
            {
                result.append( command, index, end + 1 );
                index = end + 1;
                continue;
            }

            String condition = matcher.group( 5 ).trim();
            if( condition.isEmpty() || condition.matches( "(?s)^(default|sep|true|false)\\s*=.*" ) )
            {
                // Leave placeholders with additional options to the existing handlers.
                result.append( command, index, end + 1 );
                index = end + 1;
                continue;
            }

            boolean trueFirst = "true".equals( matcher.group( 1 ) );
            String trueValue = matcher.group( trueFirst ? 2 : 4 );
            String falseValue = matcher.group( trueFirst ? 4 : 2 );
            String newName = "bool_" + counter++;
            String expression = "(" + condition + ") ? " + trueValue + " : " + falseValue;
            ExpressionInfo dec = new ExpressionInfo( "String", newName, expression );
            WorkflowUtil.addBeforeCommand( task, dec );
            result.append( "~{" ).append( newName ).append( "}" );
            index = end + 1;
        }
        return result.toString();
    }

    private String processDefaultCommand(String command, Compartment task)
    {
        String quoted = "(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')";
        String number = "[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?";
        String value = "(?:" + quoted + "|" + number + "|true|false)";
        String optionNames = "default|sep|true|false";
        Pattern pattern = Pattern.compile( "~\\{\\s*((?:(?:" + optionNames + ")\\s*=\\s*" + value + "\\s+)+)([^}]+)\\}" );
        Pattern optionPattern = Pattern.compile( "(" + optionNames + ")\\s*=\\s*(" + value + ")" );

        Matcher matcher = pattern.matcher( command );

        StringBuffer result = new StringBuffer();

        int index = 1;

        while( matcher.find() )
        {
            if( !isWdlPlaceholderStart( command, matcher.start() ) )
                continue;

            String defaultValue = null;
            String delimiter = null;
            String trueValue = null;
            String falseValue = null;

            String expression = matcher.group( 2 ).trim();

            Matcher options = optionPattern.matcher( matcher.group( 1 ) );

            while( options.find() )
            {
                switch( options.group( 1 ) )
                {
                    case "default":
                        defaultValue = options.group( 2 );
                        break;
                    case "sep":
                        delimiter = options.group( 2 );
                        break;
                    case "true":
                        trueValue = options.group( 2 );
                        break;
                    case "false":
                        falseValue = options.group( 2 );
                        break;
                }
            }

            if( defaultValue == null )
                continue;

            String newName = "default_command_" + index++;

            String newExpression;

            if( delimiter != null )
            {
                newExpression = "defined_wdl(" + expression + ") ? sep_wdl(" + delimiter + ", " + expression + ") : " + defaultValue;
            }
            else if( trueValue != null && falseValue != null )
            {
                newExpression = "defined_wdl(" + expression + ") ? ((" + expression + ") ? " + trueValue + " : " + falseValue + ") : "
                        + defaultValue;
            }
            else
            {
                newExpression = "select_first_wdl([" + expression + ", " + defaultValue + "])";
            }

            ExpressionInfo dec = new ExpressionInfo( "String", newName, newExpression );

            WorkflowUtil.addBeforeCommand( task, dec );

            matcher.appendReplacement( result, Matcher.quoteReplacement( "~{" + newName + "}" ) );
        }

        matcher.appendTail( result );

        return result.toString();
    }

    private Map<String, String> getVariables(Compartment task)
    {
        Map<String, String> variables = StreamEx.of( WorkflowUtil.getInputs( task ) ).toMap( input -> WorkflowUtil.getName( input ),
                input -> WorkflowUtil.getType( input ) );
        variables.putAll( StreamEx.of( WorkflowUtil.getBeforeCommandExpressions( task ) ).toMap( expression -> expression.getName(),
                expression -> expression.getType() ) );

        List<Node> expressions = task.recursiveStream().select( Node.class )
                .filter( n -> WorkflowUtil.isExpression( n ) || WorkflowUtil.isCycleVariable( n ) ).toList();
        for( Node expression : expressions )
        {
            String name = WorkflowUtil.getName( expression );
            if( name != null )
                variables.put( name, WorkflowUtil.getType( expression ) );
        }
        return variables;
    }

    private String processExpression(String expression, Map<String, String> variables) throws ParseException
    {
        expression = removeGlobs( expression );
        expression = processWDLFunctions( expression, false );
        expression = processVariables( expression, variables, false );
        return escapeNextflowStringLiterals( expression );
    }

    public String preprocess(String s) throws Exception
    {
        return s;
    }

    public static String getSepName(String sep)
    {
        int end = getSepDelimiterEnd( sep );
        return end < 0 ? null : sep.substring( end + 1, sep.length() - 1 ).trim();
    }

    public static String getSepDelimiter(String sep)
    {
        int start = getSepDelimiterStart( sep );
        int end = getSepDelimiterEnd( sep );
        return end < 0 ? null : sep.substring( start + 1, end );
    }

    private static int getSepDelimiterStart(String sep)
    {
        int single = sep.indexOf( '\'' );
        int dbl = sep.indexOf( '"' );

        if( single < 0 )
            return dbl;

        if( dbl < 0 )
            return single;

        return Math.min( single, dbl );
    }

    private static int getSepDelimiterEnd(String sep)
    {
        int start = getSepDelimiterStart( sep );

        if( start < 0 )
            return -1;

        char quote = sep.charAt( start );

        for( int i = start + 1; i < sep.length(); i++ )
        {
            if( sep.charAt( i ) == '\\' )
                i++;
            else if( sep.charAt( i ) == quote )
                return i;
        }

        return -1;
    }

    public static Set<String> findSeps(String input)
    {
        Set<String> result = new HashSet<>();
        String regex = "[~$]\\{sep=([\"'])(.*?)\\1\\s+([a-zA-Z_][a-zA-Z0-9_]*)}";
        //        String regex = "~\\{sep=([\"'])(.*?)\\1\\s+([a-zA-Z_][a-zA-Z0-9_]*)}";
        Pattern pattern = Pattern.compile( regex );
        Matcher matcher = pattern.matcher( input );
        while( matcher.find() )
        {
            result.add( matcher.group() );
        }
        return result;
    }

    /**
     * Escapes only string literals in an expression that is being emitted as
     * Nextflow code. Keep the original quotation marks and interpolations.
     */
    private static String escapeNextflowStringLiterals(String expression)
    {
        if( expression == null || expression.isEmpty() )
            return expression;

        StringBuilder result = new StringBuilder();
        int index = 0;
        while( index < expression.length() )
        {
            char c = expression.charAt( index );
            if( c == '"' || c == '\'' )
                index = appendEscapedStringLiteral( expression, index, result );
            else
            {
                result.append( c );
                index++;
            }
        }
        return result.toString();
    }

    private static int appendEscapedStringLiteral(String text, int start, StringBuilder result)
    {
        char quote = text.charAt( start );
        result.append( quote );
        int index = start + 1;

        while( index < text.length() )
        {
            char c = text.charAt( index );

            if( c == '\\' )
            {
                int end = index;
                while( end < text.length() && text.charAt( end ) == '\\' )
                    end++;

                int count = end - index;
                if( end < text.length() && count % 2 != 0 )
                {
                    char next = text.charAt( end );

                    if( "btnfru\\\"'$".indexOf( next ) >= 0 || next == '\n' || next == '\r' )
                    {
                        result.append( "\\".repeat( count ) ).append( next );
                        index = end + 1;
                        continue;
                    }

                    // The old WDL regex normalization treated three backslashes
                    // before a dot as two. Retain this compatibility rule.
                    if( next == '.' && count > 1 )
                        count--;
                    else
                        count++;

                    // A loose WDL escape such as \. or \[ must be represented
                    // as an escaped backslash in a Groovy string.
                }

                result.append( "\\".repeat( count ) );
                index = end;
                continue;
            }

            if( c == quote )
            {
                result.append( c );
                return index + 1;
            }

            if( quote == '"' && ( c == '$' || c == '~' )
                    && index + 1 < text.length() && text.charAt( index + 1 ) == '{' )
            {
                int end = findPlaceholderEnd( text, index );
                if( end < 0 )
                    throw new IllegalArgumentException( "Unclosed string interpolation: " + text );

                result.append( text, index, index + 2 );
                result.append( escapeNextflowStringLiterals( text.substring( index + 2, end ) ) );
                result.append( '}' );
                index = end + 1;
                continue;
            }

            // A dollar sign reached here is literal and has not already
            // been escaped by an odd number of backslashes.
            if( c == '$' && quote == '"' )
                result.append( '\\' );

            result.append( c );
            index++;
        }
        return index;
    }

    public static String procesRegexes(String content)
    {
        Pattern pattern = Pattern.compile( "\"([^\"]*\\$)\"" );
        Matcher matcher = pattern.matcher( content );
        return matcher.replaceAll( "'$1'" );
    }

    public static String processArrayElements(Diagram diagram, String input)
    {
        String regex = "^([a-zA-Z_][a-zA-Z0-9_\\.]*)\\[\\s*([a-zA-Z0-9_\\.]+)\\s*\\]$";
        Pattern pattern = Pattern.compile( regex );
        Matcher matcher = pattern.matcher( input );
        if( matcher.matches() )
        {
            String arrayName = matcher.group( 1 );
            String index = matcher.group( 2 );

            Node arrayIndex = diagram.recursiveStream().select( Node.class )
                    .filter( n -> WorkflowUtil.isCycleVariable( n ) && WorkflowUtil.getName( n ).equals( index ) ).findAny().orElse( null );
            if( arrayIndex != null )
                return input;
            String nextFlowStyle = "getElement(" + arrayName + ", " + index + ")";
            input = input.replace( matcher.group(), nextFlowStyle );
        }
        return input;
    }

    private static final Pattern SIMPLE_LITERAL_GLOB = Pattern
            .compile( "^\\s*glob\\s*\\(\\s*(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')\\s*\\)\\s*$", Pattern.DOTALL );

    private static boolean isSimpleLiteralGlob(String expression)
    {
        return expression != null && SIMPLE_LITERAL_GLOB.matcher( expression ).matches();
    }

    public static String removeGlobs(String input)
    {
        if( input == null )
            return null;
        Matcher matcher = SIMPLE_LITERAL_GLOB.matcher( input );
        // Only a whole, literal glob can be lowered into a Nextflow path pattern.
        // Replacing inner glob() calls breaks e.g. glob(read_lines(glob(...)[0])).
        return matcher.matches() ? matcher.group( 1 ) : input;
    }

    public static class ConversionResult
    {
        public List<ExpressionInfo> declarations;
        public String convertedCommand;

        public ConversionResult(List<ExpressionInfo> declarations, String command)
        {
            this.declarations = declarations;
            this.convertedCommand = command;
        }
    }

    public static void processConditionals(Diagram diagram)
    {
        for( Compartment conditional : diagram.recursiveStream().select( Compartment.class )
                .filter( c -> WorkflowUtil.isConditional( c ) ) )
        {
            if( WorkflowUtil.isInCycle( conditional ) || ConditionalProcessor.isChannelCondition( conditional ))
                continue;
            for( Node node : conditional.getNodes() )
            {
                if( WorkflowUtil.isExpression( node ) )
                {
                    String name = WorkflowUtil.getName( node );
                    if( name != null )
                    {
                        String nodeName = DefaultSemanticController.generateUniqueName( diagram, node.getName() );
                        Node clone = node.clone( conditional.getCompartment(), nodeName );
                        WorkflowUtil.setExpressionInfo( clone, WorkflowUtil.getExpressionInfo( node ) );
                        // Wrapped call outputs and direct conditional output aliases
                        // are channels. A skipped call contributes one absent WDL value.
                        boolean channel = node.getAttributes().getValue( "wrappedSources" ) != null
                                || Boolean.TRUE.equals( node.getAttributes().getValue( VALUE_CHANNEL_ATTR ) );
                        WorkflowUtil.setExpression( clone, channel ? "Channel.value(wdlNull())" : "null" );
                        conditional.getCompartment().put( clone );

                        Edge edge1 = new Edge( new Stub( null, clone.getName() + " interact " + node.getName(), WDLConstants.LINK_TYPE ),
                                clone, node );

                        conditional.getCompartment().put( edge1 );
                    }
                }
            }
        }
    }

    public static ConversionResult processIf(String wdlCommand)
    {
        List<ExpressionInfo> declarations = new ArrayList<>();
        StringBuilder result = new StringBuilder();
        int counter = 0;
        int index = 0;

        while( index < wdlCommand.length() )
        {
            if( !wdlCommand.startsWith( "~{", index ) )
            {
                result.append( wdlCommand.charAt( index ) );
                index++;
                continue;
            }

            int end = findPlaceholderEnd( wdlCommand, index );

            if( end < 0 )
            {
                result.append( wdlCommand.charAt( index ) );
                index++;
                continue;
            }

            String content = wdlCommand.substring( index + 2, end ).trim();

            if( content.matches( "(?s)^if\\s+.*" ) )
            {
                String varName = "var_" + counter++;
                declarations.add( new ExpressionInfo( "String", varName, content ) );
                result.append( "${" ).append( varName ).append( "}" );
            }
            else
            {
                result.append( wdlCommand, index, end + 1 );
            }

            index = end + 1;
        }

        return new ConversionResult( declarations, result.toString() );
    }

    public static String processJson(String json)
    {
        JSONObject input = new JSONObject( json );
        JSONObject result = new JSONObject();

        for( String key : input.keySet() )
        {
            int dotIndex = key.indexOf( '.' );
            String newKey = dotIndex >= 0 ? key.substring( dotIndex + 1 ) : key;
            result.put( newKey, input.get( key ) );
        }
        return result.toString( 2 );
    }
//
//    private String escapeSingleBuck(String str)
//    {
//        return str.replaceAll( "\\$(?!\\{)", "\\\\\\$" );
//    }

    private String removeEscape(String str)
    {
        return str.replace( "^\\#", "^#" );
    }

    private String processVariables(String command, Map<String, String> candidateVariables, boolean inCommand) throws ParseException
    {
        Set<String> replaced = new HashSet<>();
        while( true )
        {
            List<String> buckVariables = extractVariables( command, "$" );
            buckVariables.removeAll( replaced );
            if( buckVariables.isEmpty() )
                break;

            String variable = buckVariables.get( 0 );
            String original = variable;
            if( variable.contains( "(" ) )//this is function
            {
                if( original.contains( "_wdl(" ) )
                    original = original.substring( 0, original.indexOf( "_wdl(" ) );
                else if( original.contains( "_bash(" ) )
                    original = original.substring( 0, original.indexOf( "_bash(" ) );
                if( !StreamEx.of( NextFlowVelocityHelper.getWDLFunctions() ).toSet().contains( original ) )
                {
                    command = command.replace( "${" + variable + "}", "\\${" + variable + "}" );
                }
            }
            else if( !candidateVariables.containsKey( variable ) && !variable.contains( "?" ) )
            {
                if( inCommand )
                    command = command.replace( "${" + variable + "}", "\\${" + variable + "}" );
                else
                {
                    command = command.replace( "\"${" + variable + "}\"", variable );
                    command = command.replace( "'${" + variable + "}'", variable );
                    command = command.replace( "${" + variable + "}", variable );
                }
            }
            replaced.add( variable );
        }

        replaced.clear();
        while( true )
        {
            List<String> tildaVariables = extractVariables( command, "~" );
            tildaVariables.removeAll( replaced );
            if( tildaVariables.isEmpty() )
                break;

            String variable = tildaVariables.get( 0 );
            String content = variable.trim();

            boolean simpleReference = content.matches( "[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)*" );
            boolean simpleFunction = content.matches( "[a-zA-Z_][a-zA-Z0-9_]*\\([^()]*\\)" );
            boolean hasOptions = content.matches( "(?s)^(sep|default|true|false)\\s*=.*" );

            if( !inCommand && !content.isEmpty() && !simpleReference && !simpleFunction && !hasOptions )
            {
                AstExpression ast = new ExpressionParser().parseExpression( content );
                String formatted = new WDLNextflowFormatter().format( ast );
                formatted = processWDLFunctions( formatted, false );
                String placeholder = "~{" + variable + "}";
                String interpolation = "${" + formatted + "}";

                // Groovy interpolation requires double quotes.
                command = command.replace( "'" + placeholder + "'", "\"" + interpolation + "\"" );
                command = command.replace( placeholder, interpolation );
                replaced.add( variable );
                continue;
            }
            String original = variable;
            if( variable.contains( "(" ) )//this is function
            {
                if( original.contains( "_wdl(" ) )
                    original = original.substring( 0, original.indexOf( "_wdl(" ) );
                else if( original.contains( "_bash(" ) )
                    original = original.substring( 0, original.indexOf( "_bash(" ) );
                if( StreamEx.of( NextFlowVelocityHelper.getWDLFunctions() ).toSet().contains( original ) )
                {
                    command = command.replace( "~{" + variable + "}", "${" + variable + "}" );
                }
            }
            else if( candidateVariables.containsKey( variable ) )
            {
                String type = candidateVariables.get( variable );
                if( "Directory".equals( type ) )
                {
                    command = command.replace( "~{" + variable + "}", "${" + variable + "}/" );
                }
                else
                {
                    command = command.replace( "~{" + variable + "}", "${" + variable + "}" );
                }
            }
            else
            {
                if( inCommand )
                {
                    command = command.replace( "'~{" + variable + "}'", "~{" + variable + "}" );
                    command = command.replace( "~{" + variable + "}", "${" + variable + "}" );
                }
                else
                {

                    command = command.replace( "\"~{" + variable + "}\"", variable );
                    command = command.replace( "'~{" + variable + "}'", variable );
                    command = command.replace( "~{" + variable + "}", variable );
                }
            }
            replaced.add( variable );
        }

        return command;
    }

    public static List<String> extractVariables(String text, String prefix)
    {
        List<String> result = new ArrayList<>();

        Pattern pattern = Pattern.compile( "\\" + prefix + "\\{([^}]*)\\}" );
        Matcher matcher = pattern.matcher( text );

        while( matcher.find() )
        {
            result.add( matcher.group( 1 ) );
        }

        return result;
    }

    private String processStdErr(String text)
    {
        return "{" + System.lineSeparator() + text + System.lineSeparator() + "}  2> stderr.txt";
    }

    private String processEcho(String text)
    {
        return "{" + System.lineSeparator() + text + System.lineSeparator() + "} > stdout.txt";
    }

    private String processCommandFunctions(String command)
    {
        if( command == null )
            return null;

        StringBuilder result = new StringBuilder();
        int index = 0;

        while( index < command.length() )
        {
            if( !isWdlPlaceholderStart( command, index ) )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            int end = findPlaceholderEnd( command, index );

            if( end < 0 )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            String expression = command.substring( index + 2, end );

            result.append( command, index, index + 2 );
            result.append( escapeNextflowStringLiterals( processWDLFunctions( expression, true ) ) );
            result.append( "}" );

            index = end + 1;
        }

        return result.toString();
    }
    
    private String processWDLFunctions(String s, boolean inCommand)
    {
        if( s == null )
            return null;
        for( String function : NextFlowVelocityHelper.getWDLFunctions() )
        {
            String replacement = NextFlowVelocityHelper.toNextflowFunction( function, inCommand );
            if( s.contains( function + "(" ) )
                s = s.replace( function + "(", replacement + "(" );
        }
        return s;
    }

    public String dedent(String text)
    {
        if( text == null || text.isEmpty() )
            return text;

        String[] lines = text.split( "\\R", -1 );

        int minIndent = Integer.MAX_VALUE;

        // Find minimal indentation among non-empty lines
        for( String line : lines )
        {
            if( line.trim().isEmpty() )
                continue;

            int indent = 0;
            while( indent < line.length() && ( line.charAt( indent ) == ' ' || line.charAt( indent ) == '\t' ) )
            {
                indent++;
            }

            minIndent = Math.min( minIndent, indent );
        }

        if( minIndent == Integer.MAX_VALUE || minIndent == 0 )
            return text;

        // Remove common indentation
        StringBuilder result = new StringBuilder();

        for( int i = 0; i < lines.length; i++ )
        {
            String line = lines[i];

            if( line.trim().isEmpty() )
            {
                result.append( line );
            }
            else
            {
                result.append( line.substring( Math.min( minIndent, line.length() ) ) );
            }

            if( i < lines.length - 1 )
                result.append( '\n' );
        }

        return result.toString();
    }

    private void processSameTaskCall(Diagram diagram)
    {
        List<Compartment> calls = StreamEx.of( WorkflowUtil.getWorkflows( diagram ) ).prepend( diagram )
                .toFlatList( w -> WorkflowUtil.getAllCalls( w ) );


        //process aliases for NOT imported calls
        for( Compartment call : calls )
        {
            String diagramRef = WorkflowUtil.getDiagramRef( call );
            if( diagramRef != null && !diagramRef.isEmpty() )
                continue;

            String alias = WorkflowUtil.getAlias( call );
            String taskName = WorkflowUtil.getTaskRef( call );

            if( WorkflowUtil.findTask( taskName, diagram ) != null && alias != null && !alias.isEmpty() )
            {
                WorkflowUtil.setResultName( call, alias );
            }
        }

        for( Compartment call : calls )
        {
            String diagramRef = WorkflowUtil.getDiagramRef( call );
            if( diagramRef != null && !diagramRef.isEmpty() )
                continue;

            String alias = WorkflowUtil.getAlias( call );
            String taskRef = WorkflowUtil.getTaskRef( call );
            if( alias != null && !alias.isEmpty() && !taskRef.equals( alias ) )
            {
                Compartment task = WorkflowUtil.findTask( taskRef, diagram );
                if( task != null )
                {
                    Compartment copy = copyTask( task, alias );
                    if( copy != null )
                    {
                        String newTaskName = WorkflowUtil.getName( copy );
                        WorkflowUtil.setTaskRef( call, newTaskName );
                    }
                }
            }
        }
    }

    private Compartment copyTask(Compartment c, String name)
    {
        try
        {
            Compartment c2 = c.clone( c.getCompartment(), name );

            for( Node n : c.getNodes() )
            {
                ExpressionInfo info = WorkflowUtil.getExpressionInfo( n );
                if( info == null )
                    continue;

                String nodeName = WorkflowUtil.getName( n );
                Node copyNode = WorkflowUtil.findNode( c2, nodeName );
                WorkflowUtil.setExpressionInfo( copyNode, info );
            }

            WorkflowUtil.setName( c2, name );
            c.getCompartment().put( c2 );
            return c2;
        }
        catch( Exception ex )
        {
            ex.printStackTrace();
            return null;
        }
    }

    private static void processWorkflowOutputs(Diagram diagram)
    {
        List<Compartment> workflows = WorkflowUtil.getWorkflows( diagram );
        workflows.add( diagram );
        for( Compartment workflow : workflows )
        {
            for( Node output : WorkflowUtil.getExternalOutputs( workflow ) )
            {
                ExpressionInfo expressionInfo = WorkflowUtil.getExpressionInfo( output );
                if( expressionInfo.getExpression() != null )
                {
                    Compartment expressionParent = getWorkflowOutputExpressionParent( diagram, output );
                    Node expressionNode = DiagramGenerator.createExpressionNode( expressionParent, expressionInfo.clone() );
                    if( WorkflowUtil.isConditional( expressionParent ) )
                        expressionNode.getAttributes().add( new DynamicProperty( VALUE_CHANNEL_ATTR, Boolean.class, true ) );
                    for( Edge edge : output.getEdges() )
                    {
                        if( edge.getOutput().equals( output ) )
                            edge.setOutput( expressionNode );
                        else
                            edge.setInput( expressionNode );
                        output.removeEdge( edge );
                        expressionNode.addEdge( edge );
                    }

                    DiagramGenerator.createLink( expressionNode, output );
                    WorkflowUtil.setExpression( output, null );
                }
            }
        }
    }

    /**
     * A direct reference to the output of a call in a native workflow-level if
     * must be evaluated only when that call has actually been invoked. Do not
     * move compound expressions, scatter outputs, or channel-based conditions.
     */
    private static Compartment getWorkflowOutputExpressionParent(Diagram diagram, Node output)
    {
        List<Node> sources = WorkflowUtil.getSources( output ).distinct().toList();
        if( sources.size() != 1 )
            return diagram;

        Node source = sources.get( 0 );
        Compartment call = source.getCompartment();
        if( !WorkflowUtil.isOutput( source ) || !WorkflowUtil.isCall( call ) )
            return diagram;

        Compartment conditional = call.getCompartment();
        if( !WorkflowUtil.isConditional( conditional ) || !isWorkflowScope( conditional.getCompartment() )
                || ConditionalProcessor.isChannelCondition( conditional ) )
            return diagram;

        String expression = WorkflowUtil.getExpression( output );
        if( expression == null )
            return diagram;

        expression = expression.trim();
        if( expression.equals( WorkflowUtil.getQualifiedName( source ) )
                || expression.equals( getWorkflowSourceReference( source ) ) )
            return conditional;

        return diagram;
    }

    /**
     * In output block
     * @param diagram
     * @throws Exception
     */
    private static void processFileGenerators(Diagram diagram) throws Exception
    {
        for( Compartment c : WorkflowUtil.getTasks( diagram ) )
        {
            List<Node> funNeedsWrapper = findFileGenerators( c );
            for( Node output : funNeedsWrapper )
            {
                String outName = "\'" + WorkflowUtil.getName( output ) + "\'";
                String expression = WorkflowUtil.getExpression( output );
                AstExpression astExpression = new ExpressionParser().parseExpression( expression );
                expression = new WDLNextflowFormatter().format( astExpression );
                expression = "cp ~{" + expression + "} " + WorkflowUtil.getName( output );
                String command = WorkflowUtil.getCommand( c );
                if( command.isEmpty() )
                    command = expression;
                else
                    command = command + "\n" + expression;
                WorkflowUtil.setCommand( c, command );
                WorkflowUtil.setExpression( output, outName );
            }
        }
    }

    private void wrapProcesses(Diagram diagram) throws Exception
    {
        new OutputWrapperProcessor( allDiagrams ).process( diagram );
    }

    private static void processEmptyOutput(Diagram diagram)
    {
        String version = diagram.getAttributes().getValueAsString( WDLConstants.WDL_VERSION_ATTR );
        boolean isWDL10 = version.equals( "1.0" ) || version.equals( "development" );
        List<Node> globalOutputs = WorkflowUtil.getExternalOutputs( diagram );
        if( globalOutputs.isEmpty() && isWDL10 )
        {
            diagram.getAttributes().add( new DynamicProperty( "autoOutputs", Boolean.class, true ) );
            DiagramGenerator.addOutputs( diagram );

            // Preserve the WDL call.output name before wrapping/collecting outputs.
            for( Node output : WorkflowUtil.getExternalOutputs( diagram ) )
            {
                Node source = WorkflowUtil.getSource( output );
                if( source != null && WorkflowUtil.isCall( source.getCompartment() ) )
                {
                    String name = ReservedNameProcessor.getOriginalCallName( source.getCompartment() )
                            + "." + ReservedNameProcessor.getOriginalName( source );
                    output.getAttributes().add( new DynamicProperty( AUTO_OUTPUT_NAME_ATTR, String.class, name ) );
                }
            }
        }
    }

    private static AstFunction findFileGeneratorFunctions(Node output) throws ParseException
    {
        String expression = WorkflowUtil.getExpression( output );
        AstExpression astExpression = new ExpressionParser().parseExpression( expression );
        for( biouml.plugins.wdl.parser2.Node node : astExpression.getChildren() )
        {
            if( node instanceof AstFunction )
            {
                String name = ( (AstFunction)node ).toString();
                if( fileGenerators.contains( name ) )
                {
                    return (AstFunction)node;
                }
            }
        }
        return null;
    }

    private static void processGlob(Diagram result)
    {
        for( Node output : result.recursiveStream().select( Node.class ).filter( n -> WorkflowUtil.isExpression( n ) ) )
        {
            try
            {
                String expression = WorkflowUtil.getExpression( output );
                if( expression == null )
                    continue;
                // GlobProcessor rewrites simple glob patterns into file patterns.
                // Never run it on a compound expression: nested glob() calls
                // must survive until the post-task OutputWrapperProcessor wrapper.
                if( expression.contains( "glob_wdl(" ) || ( expression.contains( "glob(" ) && !isSimpleLiteralGlob( expression ) ) )
                    continue;
                expression = new GlobProcessor().process( expression );
                WorkflowUtil.setExpression( output, expression );
                ExpressionInfo info = WorkflowUtil.getExpressionInfo( output );
                if( info != null )
                    info.setExpression( expression );
            }
            catch( Exception ex )
            {
                ex.printStackTrace();
            }

        }
    }

    private static List<Node> findFileGenerators(Compartment compartment) throws ParseException
    {
        List<Node> result = new ArrayList<>();
        for( Node output : WorkflowUtil.getOutputs( compartment ) )
        {
            if( !WorkflowUtil.getType( output ).equals( "File" ) )
                continue;

            String expression = WorkflowUtil.getExpression( output );
            if( expression == null || expression.trim().isEmpty() )
                continue;

            if( findFileGeneratorFunctions( output ) != null )
                result.add( output );

        }
        return result;
    }

    private static Edge createLink(Node from, Node to)
    {
        Edge edge = new Edge( new Stub( null, from.getName() + " interact " + to.getName(), WDLConstants.LINK_TYPE ), from, to );
        Node.findCommonOrigin( from, to ).put( edge );
        return edge;
    }

    public static String doubleBackslashesOutsidePlaceholders(String input)
    {
        if( input == null || input.isEmpty() )
            return input;

        StringBuilder result = new StringBuilder( input.length() * 2 );

        int index = 0;

        while( index < input.length() )
        {
            if( isPlaceholderStart( input, index ) )
            {
                int end = findPlaceholderEnd( input, index );

                if( end < 0 )
                {
                    result.append( input, index, input.length() );
                    break;
                }

                result.append( input, index, end + 1 );
                index = end + 1;
                continue;
            }

            char current = input.charAt( index );

            if( current == '\\' )
            {
                result.append( "\\\\" );
            }
            else
            {
                result.append( current );
            }

            index++;
        }

        return result.toString();
    }

    private static boolean isPlaceholderStart(String text, int index)
    {
        if( index + 1 >= text.length() )
        {
            return false;
        }

        char first = text.charAt( index );
        char second = text.charAt( index + 1 );

        return ( first == '$' || first == '~' ) && second == '{';
    }

    private static int findPlaceholderEnd(String text, int start)
    {
        int depth = 1;

        boolean insideSingleQuotedString = false;
        boolean insideDoubleQuotedString = false;
        boolean escaped = false;

        for( int index = start + 2; index < text.length(); index++ )
        {
            char current = text.charAt( index );

            if( insideSingleQuotedString || insideDoubleQuotedString )
            {
                if( escaped )
                {
                    escaped = false;
                    continue;
                }

                if( current == '\\' )
                {
                    escaped = true;
                    continue;
                }

                if( insideSingleQuotedString && current == '\'' )
                {
                    insideSingleQuotedString = false;
                }
                else if( insideDoubleQuotedString && current == '"' )
                {
                    insideDoubleQuotedString = false;
                }

                continue;
            }

            if( current == '\'' )
            {
                insideSingleQuotedString = true;
                continue;
            }

            if( current == '"' )
            {
                insideDoubleQuotedString = true;
                continue;
            }

            if( current == '{' )
            {
                depth++;
            }
            else if( current == '}' )
            {
                depth--;

                if( depth == 0 )
                {
                    return index;
                }
            }
        }

        return -1;
    }

    private record CollectKey(Node source, Compartment parent, List<Compartment> crossedScopes)
    {
    }

    public void processCollect(Diagram diagram) throws Exception
    {
        Map<CollectKey, Node> collectedNodes = new HashMap<>();
        List<Edge> edges = diagram.recursiveStream().select( Edge.class ).toList();
        for( Edge e : edges )
        {
            createCollect( e, collectedNodes );
        }
    }

    public static List<Compartment> shouldBeCollected(Node source, Node target)
    {
        List<Compartment> result = new ArrayList<>();
        boolean hasCycle = false;
        Compartment parent = source.getCompartment();
        while( !WorkflowUtil.isInside( target, parent ) )
        {
            if( WorkflowUtil.isCycle( parent ) )
                hasCycle = true;
            result.add( parent );
            parent = parent.getCompartment();
        }
        if( !hasCycle )
            return List.of();
        return result;
    }

    public void createCollect(Edge link) throws Exception
    {
        createCollect( link, new HashMap<>() );
    }

    private void createCollect(Edge link, Map<CollectKey, Node> collectedNodes) throws Exception
    {
        Node source = link.getInput();
        Node target = link.getOutput();

        List<Compartment> compartments = shouldBeCollected( source, target );

        if( compartments.isEmpty() )
            return;

        // Number of scatter boundaries crossed by the reference.
//        long crossedCycleCount = compartments.stream().filter( WorkflowUtil::isCycle ).count();

        // All scatter scopes containing the source.
        List<Compartment> sourceCycles = WorkflowUtil.getParentCycles( source );

        ExpressionInfo expressionInfo = new ExpressionInfo();

        String expression;
        String fullName = WorkflowUtil.getQualifiedName( source );
        String collectedName = fullName.replace( ".", "_" ) + "_collected";
        String collectSource = fullName;

        /*
         * Conditional call output already has a channel
         * reconstructed from context.
         */
        if( isConditionalCallOutputInsideScatter( source ) )
        {
            collectSource = fullName.replace( ".", "_" );
        }

        /*
         * A source inside a single scatter produces a flat array.
         * For nested scatters, preserve all source scatter dimensions.
         * Partial collection is handled by ScatterProcessor.
         */
        if( sourceCycles.size() == 1 )
        {
            expression = collectSource + ".toList()";
        }
        else
        {
            List<Compartment> nestedCycles = StreamEx.ofReversed( sourceCycles ).toList();

            StringBuilder sb = new StringBuilder();

            sb.append( "collectScatter(\n" );
            sb.append( "    " );
            sb.append( collectSource );
            sb.append( ",\n" );
            sb.append( "    [\n" );

            sb.append( StreamEx.of( nestedCycles ).map( cycle -> "        " + WorkflowUtil.getCycleName( cycle ) ).joining( ",\n" ) );

            sb.append( "\n" );
            sb.append( "    ]\n" );
            sb.append( ")" );

            expression = sb.toString();
        }

        expressionInfo.setExpression( expression );
        expressionInfo.setName( collectedName );

        /*
         * Compartments are ordered from source to target (inside out).
         * Only an if enclosing a crossed scatter can own the collect node.
         * An if inside the innermost scatter has already been handled by
         * addConditionalValue() and must not wrap the collect expression.
         */
        Compartment parent;
        Compartment nativeConditional = null;
        Compartment outerNativeConditional = null;
        Compartment scatterConditional = null;

        boolean passedCycle = false;

        for( Compartment compartment : compartments )
        {
            if( WorkflowUtil.isCycle( compartment ) )
            {
                passedCycle = true;
            }
            else if( passedCycle && WorkflowUtil.isConditional( compartment ) )
            {
                if( !WorkflowUtil.isInCycle( compartment ) )
                {
                    if( nativeConditional == null )
                        nativeConditional = compartment;

                    outerNativeConditional = compartment;
                }
                else
                {
                    scatterConditional = compartment;
                }
            }
        }

        if( nativeConditional != null )
        {
            parent = nativeConditional;
        }
        else if( scatterConditional != null )
        {
            // Preserve the existing handling of scatter -> if -> scatter.
            parent = scatterConditional;
        }
        else
        {
            parent = compartments.get( compartments.size() - 1 ).getCompartment();
        }

        CollectKey key = new CollectKey( source, parent, List.copyOf( compartments ) );

        Node collectNode = collectedNodes.get( key );

        if( collectNode == null )
        {
            collectNode = DiagramGenerator.createExpressionNode( parent, expressionInfo );

            // A fully collected scatter result at workflow level is a channel
            // holding a single WDL array, not an ordinary Groovy list.
            if( isWorkflowScope( parent ) )
                collectNode.getAttributes().add( new DynamicProperty( VALUE_CHANNEL_ATTR, Boolean.class, true ) );

            if( outerNativeConditional != null )
            {
                // processConditionals() has already run, so declare the
                // collected channel explicitly outside the crossed
                // native conditionals.

                Compartment initializerParent = outerNativeConditional.getCompartment();

                String nodeName = DefaultSemanticController.generateUniqueName( Diagram.getDiagram( collectNode ), collectNode.getName() );

                Node initializer = collectNode.clone( initializerParent, nodeName );

                ExpressionInfo initializerInfo = expressionInfo.clone();
                initializerInfo.setExpression( "Channel.empty()" );

                WorkflowUtil.setExpressionInfo( initializer, initializerInfo );
                WorkflowUtil.setExpression( initializer, "Channel.empty()" );

                initializerParent.put( initializer );

                createLink( initializer, collectNode );
            }

            createLink( source, collectNode );
            collectedNodes.put( key, collectNode );
        }

        /*
         * Replace:
         *
         * source -----------------> target
         *
         * with:
         *
         * source -> collectNode -> target
         */
        source.removeEdge( link );
        target.removeEdge( link );
        link.getCompartment().remove( link.getName() );

        Node collected = collectNode;

        if( !collected.edges().anyMatch( edge -> edge.getInput().equals( collected ) && edge.getOutput().equals( target ) ) )
        {
            createLink( collectNode, target );
        }

        /*
         * Replace original source reference in target expression.
         */
        ExpressionInfo targetExpression = WorkflowUtil.getExpressionInfo( target );

        if( targetExpression != null )
        {
            String newExpression = VariableRenamer.replaceReference( targetExpression.getExpression(), fullName, collectedName );

            targetExpression.setExpression( newExpression );
            WorkflowUtil.setExpression( target, newExpression );
        }
    }

    private static boolean isConditionalCallOutputInsideScatter(Node source)
    {
        Compartment parent = source.getCompartment();

        if( !WorkflowUtil.isCall( parent ) )
            return false;

        boolean conditionalFound = false;
        boolean cycleFound = false;
        parent = parent.getCompartment();

        while( parent != null && ! ( parent instanceof Diagram ) )
        {
            if( WorkflowUtil.isConditional( parent ) )
                conditionalFound = true;

            if( WorkflowUtil.isCycle( parent ) )
                cycleFound = true;

            if( conditionalFound && cycleFound )
                return true;

            parent = parent.getCompartment();
        }
        return false;
    }

    private void processArrays(Diagram result) throws ParseException
    {
        for( Node output : result.recursiveStream().select( Node.class ).filter( n -> WorkflowUtil.isExpression( n ) || WorkflowUtil.isInput( n ) || WorkflowUtil.isExternalOutput( n ) ) )
        {
            String expression = WorkflowUtil.getExpression( output );
            if( expression == null || expression.isEmpty())
                continue;
            AstExpression astExpression = new ExpressionParser().parseExpression( expression );
            biouml.plugins.wdl.parser2.Node transformed = transformArrays( astExpression );
            String formatted = new WDLNextflowFormatter().format( (SimpleNode)transformed );
            WorkflowUtil.setExpression( output, formatted );
        }
    }
    

    private biouml.plugins.wdl.parser2.Node transformArrays(biouml.plugins.wdl.parser2.Node node) throws ParseException
    {
        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            biouml.plugins.wdl.parser2.Node child = transformArrays( node.jjtGetChild( i ) );

            node.jjtAddChild( child, i );
            child.jjtSetParent( node );
        }

        if( node instanceof AstArray )
            return wrapArray( (AstArray)node );

        return node;
    }

    private biouml.plugins.wdl.parser2.Node wrapArray(AstArray array) throws ParseException
    {
        AstExpression wrapper = new ExpressionParser().parseExpression( "toArray([])" );

        AstArray placeholder = findNode( wrapper, AstArray.class );

        if( placeholder == null )
            throw new IllegalStateException( "Cannot find array argument in toArray()" );

        biouml.plugins.wdl.parser2.Node parent = placeholder.jjtGetParent();

        for( int i = 0; i < parent.jjtGetNumChildren(); i++ )
        {
            if( parent.jjtGetChild( i ) == placeholder )
            {
                parent.jjtAddChild( array, i );
                array.jjtSetParent( parent );
                break;
            }
        }

        return wrapper;
    }

    private <T extends biouml.plugins.wdl.parser2.Node> T findNode(biouml.plugins.wdl.parser2.Node node, Class<T> type)
    {
        if( type.isInstance( node ) )
            return type.cast( node );

        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            T found = findNode( node.jjtGetChild( i ), type );

            if( found != null )
                return found;
        }

        return null;
    }
    
    
    public void processOut( Diagram diagram )
    {
        for (Node node: diagram.recursiveStream().select( Node.class ))
        {
            processOut(node);
        }
    }
    
    public void processOut(Node node)
    {
        String expression = WorkflowUtil.getExpression( node );
        if( expression == null )
            return;

        Map<String, String> replacements = new HashMap<>();
        Set<Compartment> processed = new HashSet<>();
        for( Node source : WorkflowUtil.getSources( node ) )
        {
            if( source == null )
                continue;
            Compartment call = source.getCompartment();
            if( !WorkflowUtil.isCall( call ) || !processed.add( call ) )
                continue;

            String name = WorkflowUtil.getCallName( call );
            String result = WorkflowUtil.getResultName( call );
            String prefix = result == null ? name + ".out" : result;
            for( Node output : WorkflowUtil.getOutputs( call ) )
            {
                String outputName = WorkflowUtil.getName( output );
                String reference = prefix + "." + outputName;
                replacements.put( name + "." + outputName, reference );
                replacements.put( name + ".out." + outputName, reference );
                // Already normalized references must not acquire a second .out.
                replacements.put( reference, reference );
            }
        }
        WorkflowUtil.setExpression( node, VariableRenamer.replaceReferences( expression, replacements ) );
    }

    public static void main(String[] args) throws ParseException
    {
        String command = "prokka --outdir \"prokka_annotation\" " + "--prefix \"$(basename \"${contigs}\" | sed 's/\\..*//')\" "
                + "${contigs}\n" + "find $(pwd)/prokka_annotation -type f > outputs.txt";

        String converted = doubleBackslashesOutsidePlaceholders( command );

        System.out.println( "Before:" );
        System.out.println( command );

        System.out.println( "After:" );
        System.out.println( converted );

        System.out.println( "Same object value: " + command.equals( converted ) );
    }

    public static ConversionResult processComplexPlaceholders(String command, Set<String> usedNames, boolean dollarPlaceholders)
    {
        command = normalizeCommand( command, dollarPlaceholders );
        List<ExpressionInfo> declarations = new ArrayList<>();
        Set<String> names = new HashSet<>( usedNames );
        StringBuilder result = new StringBuilder();
        int counter = 0;
        int index = 0;

        while( index < command.length() )
        {
            if( !isWdlPlaceholderStart( command, index ) )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            int end = findPlaceholderEnd( command, index );

            if( end < 0 )
            {
                result.append( command.charAt( index++ ) );
                continue;
            }

            String content = command.substring( index + 2, end ).trim();
            boolean simpleVariable = content.matches( "[a-zA-Z_][a-zA-Z0-9_]*" );
            boolean hasOptions = content.matches( "(?s)^(sep|default|true|false)\\s*=.*" );
            boolean simpleFunction = isSimpleFunctionPlaceholder( content );

            if( simpleVariable || hasOptions || simpleFunction )
            {
                result.append( command, index, end + 1 );
            }
            else
            {
                String varName;

                do
                {
                    varName = "var_" + counter++;
                }
                while( names.contains( varName ) );
                
                names.add( varName );
                declarations.add( new ExpressionInfo( "String", varName, content ) );
                result.append( "~{" ).append( varName ).append( "}" );
            }
            index = end + 1;
        }

        return new ConversionResult( declarations, result.toString() );
    }
    
    private static boolean isSimpleFunctionPlaceholder(String expression)
    {
        Matcher matcher = Pattern.compile( "^([a-zA-Z_][a-zA-Z0-9_]*)\\([^()]*\\)$", Pattern.DOTALL ).matcher( expression );
        return matcher.matches() && StreamEx.of( NextFlowVelocityHelper.getWDLFunctions() ).toSet().contains( matcher.group( 1 ) );
    }
    
    public static String normalizeWdlRegexBackslashes(String text)
    {
        StringBuilder result = new StringBuilder();

        int i = 0;

        while( i < text.length() )
        {
            if( text.charAt(i) != '\\' )
            {
                result.append(text.charAt(i++));
                continue;
            }

            int start = i;

            while( i < text.length() && text.charAt(i) == '\\' )
                i++;

            int count = i - start;

            if( i < text.length() && text.charAt(i) == '.'
                    && count > 1 && count % 2 != 0 )
                count--;

            result.append("\\".repeat(count));
        }

        return result.toString();
    }
    
    private void processDefaultInputs(Compartment task)
    {
        List<ExpressionInfo> declarations = new ArrayList<>();

        for( Node input : WorkflowUtil.getInputs( task ) )
        {
            String expression = WorkflowUtil.getExpression( input );

            if( expression != null && !expression.isEmpty() )
            {
                String name = WorkflowUtil.getName( input );

                declarations.add( new ExpressionInfo(
                        WorkflowUtil.getType( input ),
                        name,
                        "getDefault(" + name + ", " + expression + ")" ) );
            }
        }

        for( ExpressionInfo declaration : WorkflowUtil.getBeforeCommandExpressions( task ) )
        {
            declarations.add( declaration );
        }

        WorkflowUtil.setBeforeCommand(
                task, declarations.toArray( ExpressionInfo[]::new ) );
    }
}
