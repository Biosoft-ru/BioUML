package biouml.plugins.wdl.nextflow;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.developmentontheedge.beans.DynamicProperty;

import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;
import biouml.plugins.wdl.WorkflowVelocityHelper;
import biouml.plugins.wdl.diagram.WDLConstants;
import biouml.plugins.wdl.model.CommandInfo;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.parser2.VariableRenamer;
import one.util.streamex.StreamEx;

public class NextFlowVelocityHelper extends WorkflowVelocityHelper
{
    private boolean isEntryScript = true;
    private NextflowSettings settings;
    private String resultPath = "";
    private String wdlDirectoryFromProject;
    private Map<String, Diagram> allDiagrams = null;

    public NextFlowVelocityHelper(Diagram diagram)
    {
        super( diagram );
    }

    public NextFlowVelocityHelper(Diagram diagram, boolean isEntryScript)
    {
        super( diagram );
        this.isEntryScript = isEntryScript;
    }
    
    public void setAllDiagrams(Map<String, Diagram> diagrams)
    {
        this.allDiagrams = diagrams;
    }
    
    public void setSettings(NextflowSettings settings)
    {
        this.settings = settings;
    } 
    
    /**
     * Sets the source directory relative to the generated entry script.
     * Both paths refer to files, not directories.
     */
    public void setWdlSourcePaths(Path wdlFile, Path nextflowFile)
    {
        Path sourceDirectory = wdlFile.toAbsolutePath().normalize().getParent();
        Path projectDirectory = nextflowFile.toAbsolutePath().normalize().getParent();
        wdlDirectoryFromProject = projectDirectory.relativize( sourceDirectory ).toString().replace( '\\', '/' );
    }

    private String resolveExternalFileDefault(String type, String expression)
    {
        if( wdlDirectoryFromProject == null || expression == null )
            return expression;

        if( !Set.of( "File", "File?", "Directory", "Directory?" ).contains( type ) )
            return expression;

        // Only plain string literals are handled here. Computed paths and
        // arrays require type-aware evaluation, not textual substitution.
        String literal = expression.trim();
        if( literal.length() < 2 )
            return expression;
        char quote = literal.charAt( 0 );
        if( ( quote != '\'' && quote != '"' ) || literal.charAt( literal.length() - 1 ) != quote )
            return expression;

        String path = literal.substring( 1, literal.length() - 1 );
        if( path.isEmpty() || path.indexOf( quote ) >= 0 || path.contains( "\\" ) || path.contains( "$" )
                || path.contains( "~{" ) || path.contains( "\n" ) || path.contains( "\r" ) )
            return expression;

        // Includes URI schemes, Windows drive paths and UNC paths.
        if( path.startsWith( "/" ) || path.matches( "[A-Za-z][A-Za-z0-9+.-]*:.*" ) )
            return expression;

        String relativePath = wdlDirectoryFromProject.isEmpty() ? path : wdlDirectoryFromProject + "/" + path;
        return "projectDir.toString() + '/" + relativePath.replace( "'", "\\'" ) + "'";
    }

    public String printTaskInput(Node n)
    {
        if( n == null )
            return "??";

        String type = getType( n );
        String name = getName( n );
        String result = type + " " + name;
        if( !"path".equals( type ) )
            return result;

        if( WorkflowUtil.getType( n ).contains( "Array" ) )
            return result + ", stageAs: 'inputs/file??/*'";

        Compartment call = findCallByTask( n.getCompartment() );
        if( call != null )
        {
            Node callInput = call.stream( Node.class ).findAny( i -> name.equals( WorkflowUtil.getName( i ) ) ).orElse( null );
            Node source = callInput == null ? null : WorkflowUtil.getSource( callInput );
            if( source != null && WorkflowUtil.isCall( source.getCompartment() ) )
            {
                String sourceCall = WorkflowUtil.getCallName( source.getCompartment() );
                if( sourceCall != null && !sourceCall.isBlank() )
                    return result + ", stageAs: 'inputs/" + sourceCall + "/"
                    + getSourceDirectory( source ) + name + "_*'";
            }
        }
        return result + ", stageAs: 'inputs/*'";
    }

    private String getSourceDirectory(Node source)
    {
        String expression = WorkflowUtil.getExpression( source );
        if( expression == null )
            return "";

        expression = expression.trim();

        if( expression.length() < 2 )
            return "";

        char quote = expression.charAt( 0 );

        if( (quote != '"' && quote != '\'')
                || expression.charAt( expression.length() - 1 ) != quote )
            return "";

        String path = expression.substring( 1, expression.length() - 1 );
        int slash = path.lastIndexOf( '/' );

        if( slash <= 0 )
            return "";

        String directory = path.substring( 0, slash );

        for( String part : directory.split( "/", -1 ) )
        {
            if( !part.matches( "[A-Za-z0-9_.-]+" )
                    || part.equals( "." ) || part.equals( ".." ) )
                return "";
        }

        return directory + "/";
    }

    public Node getCallByOutput(Node node)
    {
        return node.edges().map( e -> e.getOtherEnd( node ) ).findAny( n -> WorkflowUtil.isCall( n ) ).orElse( null );
    }

    @Override
    public String getCommand(Compartment c)
    {
        String command = super.getCommand( c );
        if( command == null )
            return "";
        return command;
    }

    @Override
    public String getExpression(Node n)
    {
        String expression = super.getExpression( n );
        if( expression == null )
            return null;
        return expression;
    }

    @Override
    public String getType(Node n)
    {
        return getNextFlowType( super.getType( n ) );
    }

    /**
     * Transforms WDL type to Nextflow type
     */
    private static String getNextFlowType(String wdlType)
    {
        switch( wdlType )
        {
            case "File":
            case "File?":
            case "Array[File]":
            case "Array[File]?":
            case "Directory":
            case "Directory?":
                return "path";
            case "tuple":
                return "tuple";
            case "path":
                return "path";
            default:
                return "val";
        }
    }

    public String getCommandType(Compartment task)
    {
        String type = WorkflowUtil.getCommandType( task );
        // diagrams imported without a command type (e.g. by the CWL parser before it set one)
        // would otherwise render a literal '$scriptType:' directive in the generated script
        return type == null || type.isEmpty() ? CommandInfo.TYPE_SCRIPT : type;
    }

    public boolean commandNeedsQuotes(String type)
    {
        return type != null && !type.equals( CommandInfo.TYPE_EXEC );
    }

    public String getNextflowCallableName(Compartment definition)
    {
        return ReservedNameProcessor.getCallableName( definition );
    }

    public String getNextflowCallName(Compartment call)
    {
        return WorkflowUtil.getCallName( call );
    }

    /** Use the same preprocessed diagram as the named workflow declaration. */
    public String getEntryWorkflowName()
    {
        String name = getNextflowCallableName( diagram );
        if( name != null && !name.isEmpty() )
            return name;
        // anonymous main workflow (e.g. imported from a nextflow script with an anonymous entry
        // workflow): call the single named workflow instead of rendering an empty name
        List<Compartment> workflows = WorkflowUtil.getWorkflows( diagram );
        if( workflows.size() == 1 )
            return getNextflowCallableName( workflows.get( 0 ) );
        return name;
    }

    public List<Node> getEntryParameters()
    {
        return getExternalParameters( diagram );
    }

    private String getParameterReference(Node input)
    {
        return "params." + ReservedNameProcessor.getOriginalName( input );
    }

    private String getExternalInputDefault(Node input)
    {
        String expression = getExpression(input);
        String type = WorkflowUtil.getType(input);
        if( expression != null && !expression.isEmpty() )
        {
            expression = VariableRenamer.replaceReferences( expression, getExternalParameterReferences() );
            return resolveExternalFileDefault( type, expression );
        }
        if( type.startsWith( "Array" ) && type.contains( "File" ) )
            return "[]";

        return "wdlNull()";
    }
    
    public String getExternalInput(Node input)
    {
        if( input == null )
            return "??";

        return getParameterReference( input ) + " = " + getExternalInputDefault( input );
    }
    
    private Map<String, String> getExternalParameterReferences()
    {
        Map<String, String> references = new HashMap<>();

        for (Node input : getExternalParameters())
            references.put(input.getName(), getParameterReference(input));

        return references;
    }

    public String getVersion()
    {
        return WorkflowUtil.getVersion( diagram );
    }

    public String getCycleName(Compartment c)
    {
        Node cycleVarNode = WorkflowUtil.getCycleVariableNode( c );
        if( cycleVarNode == null )
            return null;
        Node source = WorkflowUtil.getSource( cycleVarNode );
        if( source == null )
            return null;
        return getName( source );
    }

    public String createChannelName(String input)
    {
        return input.replace( ".", "_" ) + "_ch";
    }

    public String getInputName(Node n)
    {
        Node source = WorkflowUtil.getSource( n );
        if( source != null )
            n = source;
        String name = WorkflowUtil.getName( n );
        String type = WorkflowUtil.getType( n );
        if( WorkflowUtil.isExternalParameter( n ) )
        {
            String result = name;
            if( "File".equals( type ) )
                result = "channel.fromPath(" + result + ")";
            return result;
        }
        if( WorkflowUtil.isCall( n.getCompartment() ) )
            return getResultName( n.getCompartment() ) + "." + name;
        return name;
    }


    /**
     * @return name of the result generated by call associated with compartment
     */
    public String getResultName(Compartment c)
    {
        return WorkflowUtil.getResultName( c );
    }

    public String getInputName(Compartment call)
    {
        List<Node> inputs = getOrderedInputs( call );
        if( inputs.isEmpty() )
            return "";

        if( WorkflowUtil.isCycle( call.getCompartment() ) )
            return "input_" + WorkflowUtil.getCallName( call );
        else
            return StreamEx.of( inputs ).map( n -> getFullName( WorkflowUtil.getSource( n ) ) ).joining( "," );
    }

    public String getFullName(Node node)
    {
        if( WorkflowUtil.isCall( node.getCompartment() ) )
        {
            return getResultName( node.getCompartment() ) + "." + getName( node );
        }
        return getName( node );
    }

    public static String removeArrayAccess(String input, String callName)
    {
        String regex = Pattern.quote( callName ) + "\\[\\p{Alnum}+\\]";
        Matcher matcher = Pattern.compile( regex ).matcher( input );
        StringBuilder result = new StringBuilder();

        int lastEnd = 0;

        while( matcher.find() )
        {
            // Append text before match
            result.append( input, lastEnd, matcher.start() );
            // Append only the prefix part (without group capture)
            result.append( callName );
            lastEnd = matcher.end();
        }
        // Append remaining text
        result.append( input, lastEnd, input.length() );

        return result.toString();
    }

    public String join(List<String> strings, String prefix, String suffix)
    {
        return strings.get( 0 ) + StreamEx.of( strings ).skip( 1 ).map( n -> prefix + n + suffix ).joining();
    }

    public String getCallInputName(Node input)
    {
        Compartment call = input.getCompartment();
        String type = WorkflowUtil.getType( input );
        boolean isArray = type.startsWith( "Array" );
        boolean isFile = type.contains( "File" ) || type.contains( "Directory" );
        if( !isInsideCycle( call ) || WorkflowUtil.isCallResult( input ) )
        {
            String expression = WorkflowUtil.getExpression( input );
            String result = getCallEmit( input );
            if( result == null )
                result = expression;

            List<Node> sources = getSources( input );
            for( Node source : sources )
            {
                if( isInsideCycle( source.getCompartment() ) )
                {
                    String callName = getCallName( source.getCompartment() );
                    result = result.replace( callName + "." + getName( source ), callName + "." + getName( source ) + ".collect()" );
                }
            }

            if( result == null || result.isEmpty() )
            {
                if( isArray || isFile )
                    result = "[]";
                else
                    result = "wdlNull()";
            }
            if( isInsideCycle( call ) )//TODO: probably move to preproccessing
            {
                Set<String> cycleVariables = StreamEx.of( WorkflowUtil.getParentCycles( call ) )
                        .map( cycle -> WorkflowUtil.getCycleVariable( cycle ) ).toSet();
                for( String cycleVariable : cycleVariables )
                    result = result.replace( "[" + cycleVariable + "]", "" );
            }
            
            String defaultValue = WorkflowUtil.getDefaultValue( input );
            if( defaultValue != null && !type.endsWith( "?" ) )
            {
                Compartment callee = WorkflowUtil.findCallee( call, allDiagrams );
                if( callee instanceof Diagram
                        || (callee != null && WorkflowUtil.isWorkflow( callee )) )
                {
                    return "getDefault(" + result + "," + defaultValue + ")";
                }
            }
            return result;
        }
        else
        {
            String result = getCallEmit( input );
            if( result == null )
                result = getExpression( input );
            if( result == null || result.isEmpty() )
                result = "wdlNull()";
            return result;
        }
    }
    
    public String getOutputExpression(Node node)
    {
        String expression = getCallEmit( node );
        if( expression != null && !expression.isEmpty() )
            return expression;
        // workflow output without an expression: derive the emit source from the connected call output.
        // Note: the call is assigned as 'name = name( )' in the workflow body, so the reference must be
        // 'name.port' — 'name.out.port' would access .out on the call result, which nextflow rejects.
        Node callOutput = WorkflowUtil.findCallOutputSource( node );
        if( callOutput != null )
            return getCallName( callOutput.getCompartment() ) + "." + getName( callOutput );
        return expression;
    }

    /**
     * @param node
     * @return
     */
    public String getCallEmit(Node node)
    {
        String expression = getExpression( node );
        if (expression == null)
            return "";
        return expression;
    }

    public static String replace(String expr, String toReplace, String replacement)
    {
        String regex = "(?<![A-Za-z0-9_.])" + Pattern.quote( toReplace ) + "(?![A-Za-z0-9_.])";
        return expr.replaceAll( regex, replacement );
    }


    /**
     * replace all variables with 
     * e.g. i * 2 -> array.map { i->i*2}
     */
    public String processExpression(Node node)
    {
        String expression = getCallEmit( node );
        Compartment cycle = getClosestCycle( node );
        if( cycle == null )
            return expression;
        String variable = getCycleVariable( cycle );
        String name = getCycleName( cycle );
        return name + ".map {" + variable + "->" + expression + " }";
    }


    public String getRuntimeProperty(Compartment process, String name)
    {
        DynamicProperty dp = process.getAttributes().getProperty( WDLConstants.RUNTIME_ATTR );
        if( dp == null || ! ( dp.getValue() instanceof String[] ) )
            return null;
        String[] options = (String[])dp.getValue();
        for( String option : options )
        {
            String[] parts = option.split( "#" );
            if( parts[0].equals( name ) )
            {
                if (name.equals( "publishDir" ))
                        return parts[1];
                
                String expression = substituteVariables(parts[1], process);
                
                if (name.equals("memory"))
                    expression = "memory_wdl(" + expression + ")";
                
                return "{"+ expression +"}";//substituteVariables( parts[1], process );
            }
        }
        return null;
    }

    private String substituteVariables(String expression, Compartment process)
    {
        Map<String, String> replacements = new HashMap<>();
        List<String> variables = WorkflowUtil.findVariables( expression );
        for( String variable : variables )
        {
            String variableExpression = WorkflowUtil.findExpression( variable, process );
            if( variableExpression != null )
            {
                replacements.put( "~{" + variable + "}", "${" + variableExpression + "}" );
            }
        }
        for( Entry<String, String> e : replacements.entrySet() )
        {
            expression = expression.replace( e.getKey(), e.getValue() );
        }
        return expression;
    }

    public String getPublishDir(Compartment process)
    {
        return getRuntimeProperty( process, "publishDir" );
    }

    public String getTag(Compartment process)
    {
        return getRuntimeProperty( process, "tag" );
    }

    public String getContainer(Compartment process)
    {
        return getRuntimeProperty( process, "docker" );
    }

    public String getCPUs(Compartment process)
    {
        return getRuntimeProperty( process, "cpu" );
    }

    public String getMemory(Compartment process)
    {
        return getRuntimeProperty( process, "memory" );
    }

    public String getMaxRetries(Compartment process)
    {
        return getRuntimeProperty( process, "maxRetries" );
    }

    public boolean shouldCollect(Compartment producer, Compartment consumer)
    {
        return true;
    }


    public String[] getMandatoryFunctions()
    {
        return new String[] {"memory_wdl", "coerceStringMap", "conditionalChannel", "conditionalInput", "wdlNull", "optFile", "toChannel", "getElement", "getDefault", "combineAll", "mergeAll","saveOutputs", "noNull", "fileOrNull", "orNull", "pair", "range",
                "stringify_wdl", "toArray", "sep_wdl", "collectScatterValues", "addValue", "addValues", "addScatter", "collectScatter", "createScatter", "calcInScatter", "condition", "addConditionalValue", "addConditionalValues", "contextValue"};
    }
    
    /**
     * Functions that should be imported from genespace_function.nf
     */
    public static String[] getWDLFunctions()
    {
        return new String[] {"defined", "basename", "sub", "length", "range", "read_int", "read_string", "read_float", "read_boolean",
                "read_lines", "read_map", "write_lines", "write_object", "write_objects","read_tsv", "write_tsv", "numerate", "select_first", "select_all", "quote",
                "squote", "sep", "ceil", "floor", "as_map", "keys", "zip", "round", "write_json", "prefix", "suffix", "collect_by_key",
                "size", "cross", "transpose", "unzip", "contains", "flatten", "write_map", "as_pairs", "read_json", "min", "max", "glob"};
    }

    public static String toNextflowFunction(String name, boolean inCommand)
    {
        if( inCommand && bashFunctions.contains( name ) )
            return name + "_bash";
        return name + "_wdl";
    }

    public static Set<String> bashFunctions = Set.of( "read_int", "read_string", "read_float", "read_boolean", /**"read_lines",**/ "read_tsv", "size" );//, "write_lines");

    public String getFunctions()
    {
        Set<String> result = StreamEx.of( getMandatoryFunctions() ).toSet();
        String[] funNames = getWDLFunctions();

        for( String funName : funNames )
        {
            if( isFunctionCalled( funName.trim() ) )
                result.add( funName + "_wdl" );
            if( isFunctionCalledInCommand( funName.trim() ) )
            {
                if( bashFunctions.contains( funName.trim() ) )
                    result.add( funName + "_bash" );
                else
                    result.add( funName + "_wdl" );
            }
        }
        return StreamEx.of( result ).joining( "; " );
    }

    public boolean isFunctionCalled(String funName)
    {
        for( Node node : diagram.recursiveStream().select( Node.class ) )
        {
            String expression = WorkflowUtil.getExpression( node );
            if( expression != null && expression.contains( funName ) )
                return true;

            String defaultValue = WorkflowUtil.getDefaultValue( node );
            if( defaultValue != null && defaultValue.contains( funName ) )
                return true;
        }

        for( Compartment compartment : diagram.recursiveStream().select( Compartment.class ).filter( c -> WorkflowUtil.isTask( c ) ) )
        {
            if( containsFunction( WorkflowUtil.getRuntime( compartment ), funName )
                    || containsFunction( WorkflowUtil.getRequirements( compartment ), funName )
                    || containsFunction( WorkflowUtil.getHints( compartment ), funName ) )
                return true;

            Object before = WorkflowUtil.getBeforeCommand( compartment );
            if( before instanceof ExpressionInfo[] )
            {
                for( ExpressionInfo declaration : (ExpressionInfo[])before )
                {
                    if( declaration.getExpression() != null && declaration.getExpression().contains( funName ) )
                        return true;
                }
            }
        }
        return false;
    }

    private static boolean containsFunction(Map<String, String> properties, String funName)
    {
        return properties != null && properties.values().stream()
                .anyMatch( value -> value != null && value.contains( funName ) );
    }

    public boolean isFunctionCalledInCommand(String funName)
    {
        for( Compartment compartment : diagram.recursiveStream().select( Compartment.class ).filter( c -> WorkflowUtil.isTask( c ) ) )
        {
            String command = WorkflowUtil.getCommand( compartment );
            if( command != null && command.contains( funName ) )
                return true;
        }
        return false;
    }

    public Compartment[] getImportedCalls()
    {
        return WorkflowUtil.getAllCalls( diagram ).stream().filter( c -> WorkflowUtil.getDiagramRef( c ) != null )
                .toArray( Compartment[]::new );
    }

    public String getImportedAlias(Compartment call)
    {
        return WorkflowUtil.getCallName( call );
    }

    public String writePrivateDeclaration(ExpressionInfo declaration)
    {
        String expression = declaration.getExpression();
        if( expression != null )
        {
            expression = expression.replace( "~{", "${" );
            return declaration.getName() + " = " + expression;
        }
        return declaration.getName();
    }

    public Object getPrivateDeclarations(Compartment task)
    {
        return super.getBeforeCommand( task );
    }

    /**
     * @return names of all inputs for call which depends on scatter array
     */
    public Set<Node> getArrayDepenedantInputs(String cycleVar, Compartment call)
    {
        Set<Node> result = new HashSet<>();
        List<Node> inputs = WorkflowUtil.getInputs( call );
        for( Node input : inputs )
        {
            if( isArray( cycleVar, input ) )
                result.add( input );
        }
        return result;
    }

    public boolean isArray(String cycleVar, Node input)
    {
        return input.edges().map( e -> e.getInput() ).anyMatch( n -> WorkflowUtil.isCycleVariable( n ) );
    }

    public boolean isNotEmpty()
    {
        return !WorkflowUtil.getAllCalls( diagram ).isEmpty();
    }

    public boolean isEntryScript()
    {
        return isEntryScript;
    }

    public static class CallInfo
    {
        public Compartment compartment;
        public Map<String, String> inputString = new HashMap<>();

        public CallInfo(Compartment compartment)
        {
            this.compartment = compartment;
        }
    }

    public List<Compartment> getNamedWorkflows()
    {
        return WorkflowUtil.getWorkflows( diagram );
    }

    public String printDirectives(Compartment task, String offset)
    {
        StringBuilder sb = new StringBuilder();
        
        sb.append( "\n" + offset + "fair true");
        String tag = getTag( task );
        if( tag != null )
            sb.append( "\n" + offset + "tag " + tag );

        String container = getContainer( task );
        if( container != null )
            sb.append( "\n" + offset + "container " + container );

        String cpus = getCPUs( task );
        if( cpus != null )
            sb.append( "\n" + offset + "cpus " + cpus );

        String memory = getMemory( task );
        if( memory != null )
            sb.append( "\n" + offset + "memory " + memory );

        String maxRetries = getMaxRetries( task );
        if( maxRetries != null )
            sb.append( "\n" + offset + "maxRetries " + maxRetries );
        return sb.toString();
    }

    @Override
    public String findCondition(Compartment conditional)
    {
        Node conditionPort = conditional.stream( Node.class ).findAny( n -> WorkflowUtil.isConditionalPort( n ) ).orElse( null );
        if( conditionPort == null )
            return "true";
        Node condition = conditionPort.edges().map( e -> e.getOtherEnd( conditionPort ) ).findAny( n -> WorkflowUtil.isCondition( n ) )
                .orElse( null );
        if( condition == null )
            return "true";
        return getCallEmit( condition );
    }

    public boolean isStdout(Node output)
    {
        return getExpression( output ).contains( "stdout" );
    }

    /**
     * Generates line for input for entry workflow
     */
    public String getEntryInput(Node input)
    {
        String parameter = getParameterReference( input );
        if( WorkflowUtil.getType( input ).equals( "File?" ) )
            return "fileOrNull( " + parameter + ")";
        else if( WorkflowUtil.getType( input ).equals( "File" ) )
            return "file( " + parameter + ")";
        if( WorkflowUtil.getType( input ).equals( "Array[File]" ) )
            return parameter + ".collect { file(it) }";
        if( WorkflowUtil.getType( input ).endsWith( "?" ) )
            return "orNull( " + parameter + ")";
        return "noNull(" + parameter + ")";
    }

    public String generateWorkflowPublish()
    {
        return generateWorkflowPublish( diagram );
    }

    public String generateWorkflowPublish(Diagram diagram)
    {
        String workflowName = getNextflowCallableName( diagram );
        String originalWorkflowName = WorkflowUtil.getWorkflowName( diagram );

        boolean isWindows = System.getProperty( "os.name" ).startsWith( "Windows" );
        String outputDirArg = "\"" + getResultPath() + "\"";
        String idt = "    ";

        StringBuilder sb = new StringBuilder();
        sb.append( "saveOutputs(\n" );
        sb.append( idt + "[\n" );

        List<Node> outputs = WorkflowUtil.getExternalOutputs( diagram );

        for( int i = 0; i < outputs.size(); i++ )
        {
            Node output = outputs.get( i );
            boolean isLast = i == outputs.size() - 1;

            String outputName = getName( output );
            String channel = workflowName + ".out." + outputName;
            String channelType = "\"" + WorkflowUtil.getType( output ) + "\"";
            String channelName = "\"" + originalWorkflowName + "."
                    + ReservedNameProcessor.getOriginalName( output ) + "\"";

            if( diagram.getAttributes().getProperty( "autoOutputs" ) != null )
            {
                String autoOutputName = output.getAttributes().getValueAsString(
                        NextFlowPreprocessor.AUTO_OUTPUT_NAME_ATTR );

                if( autoOutputName != null )
                {
                    channelName = "\"" + originalWorkflowName + "."
                            + autoOutputName + "\"";
                }
                else
                {
                    Node source = WorkflowUtil.getSource( output );

                    if( source != null )
                    {
                        String name = getName( source );

                        if( name != null && name.endsWith( "_collected" ) )
                        {
                            source = WorkflowUtil.getSource( source );
                        }

                        if( source != null )
                        {
                            Compartment call = source.getCompartment();

                            if( WorkflowUtil.isCall( call ) )
                            {
                                channelName = "\"" + originalWorkflowName + "."
                                        + ReservedNameProcessor.getOriginalCallName( call )
                                        + "." + ReservedNameProcessor.getOriginalName( source )
                                        + "\"";
                            }
                        }
                    }
                }
            }

            sb.append( idt + idt + "[\n" );
            sb.append( idt + idt + idt + "channel: " + channel + ",\n" );
            sb.append( idt + idt + idt + "name: " + channelName + ",\n" );
            sb.append( idt + idt + idt + "type: " + channelType + "\n" );
            sb.append( idt + idt + "]" );

            if( !isLast )
                sb.append( "," );

            sb.append( "\n" );
        }

        sb.append( idt + "],\n" );
        sb.append( idt + outputDirArg + ",\n" );
        sb.append( idt + isWindows + "\n" );
        sb.append( ")" );

        return sb.toString();
    }
    
    public boolean isOptional(Node node)
    {
        return super.getType( node ).endsWith( "?" );
    }

    public String getResultPath()
    {
        return resultPath;
    }

    public void setResultPath(String resultPath)
    {
        this.resultPath = resultPath;
    }

    public Compartment findCallByTask(Compartment task)
    {
        return Diagram.getDiagram( task ).recursiveStream().select( Compartment.class )
                .findAny( c -> task.getName().equals( WorkflowUtil.getTaskRef( c ) ) ).orElse( null );
    }  
    
    public String printCycle(Compartment cycle)
    {
        return new ScatterProcessor(diagram).printCycle(cycle);
    }
    
    public String printConditional(Compartment conditional)
    {
        return new ConditionalProcessor(diagram).printConditional(conditional);
    }
    
    public static boolean isChannelCondition(Compartment conditional)
    {
        Node condition = WorkflowUtil.findConditionNode( conditional );
        return condition != null && dependsOnChannel( condition, new HashSet<>() );
    }

    private static boolean dependsOnChannel(Node node, Set<Node> visited)
    {
        if( !visited.add( node ) )
            return false;

        if( WorkflowUtil.isCall( node.getCompartment() ) )
            return true;

        return WorkflowUtil.getSources( node ).anyMatch( source -> dependsOnChannel( source, visited ) );
    }
}