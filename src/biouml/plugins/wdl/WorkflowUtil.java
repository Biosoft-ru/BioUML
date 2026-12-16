package biouml.plugins.wdl;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.developmentontheedge.application.ApplicationUtils;
import com.developmentontheedge.beans.DynamicProperty;

import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.DiagramElement;
import biouml.model.Edge;
import biouml.model.Node;
import biouml.plugins.wdl.diagram.Util;
import biouml.plugins.wdl.diagram.WDLConstants;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.model.MetaInfo;
import biouml.plugins.wdl.nextflow.NextFlowGenerator;
import biouml.plugins.wdl.nextflow.ReservedNameProcessor;
import one.util.streamex.StreamEx;
import ru.biosoft.access.DataCollectionUtils;
import ru.biosoft.access.core.DataCollection;
import ru.biosoft.access.core.DataElement;
import ru.biosoft.access.core.TextDataElement;
import ru.biosoft.access.generic.GenericDataCollection;

public class WorkflowUtil
{

    public static boolean isOfType(String type, DiagramElement de)
    {
        return de != null && type.equals( de.getKernel().getType() );

    }
    public static boolean isTask(Node node)
    {
        return isOfType( WDLConstants.TASK_TYPE, node );
    }

    public static boolean isStruct(Node node)
    {
        return isOfType( WDLConstants.STRUCT_TYPE, node );
    }

    public static boolean isCall(Node node)
    {
        return isOfType( WDLConstants.CALL_TYPE, node );
    }

    public static boolean isConditional(Node node)
    {
        return isOfType( WDLConstants.CONDITIONAL_TYPE, node );
    }

    public static boolean isConditionalPort(DiagramElement de)
    {
        return isOfType( WDLConstants.CONDITIONAL_PORT_TYPE, de );
    }

    public static boolean isCondition(Node node)
    {
        return isOfType( WDLConstants.CONDITION_TYPE, node );
    }

    public static boolean isWorkflow(Node node)
    {
        return isOfType( WDLConstants.WORKFLOW__TYPE, node );
    }

    public static boolean isLink(DiagramElement de)
    {
        return isOfType( WDLConstants.LINK_TYPE, de );
    }

    public static boolean isInput(Node node)
    {
        return isOfType( WDLConstants.INPUT_TYPE, node );
    }

    public static boolean isExternalParameter(Node node)
    {
        return isOfType( WDLConstants.WORKFLOW_INPUT_TYPE, node );
    }

    public static boolean isExpression(Node node)
    {
        return isOfType( WDLConstants.EXPRESSION_TYPE, node );
    }

    public static boolean isCycleVariable(Node node)
    {
        return isOfType( WDLConstants.SCATTER_VARIABLE_TYPE, node );
    }

    public static boolean isCycle(Node node)
    {
        return isOfType( WDLConstants.SCATTER_TYPE, node );
    }

    public static boolean isOutput(Node node)
    {
        return isOfType( WDLConstants.OUTPUT_TYPE, node );
    }

    public static boolean isExternalOutput(Node node)
    {
        return isOfType( WDLConstants.WORKFLOW_OUTPUT_TYPE, node );
    }

    public static List<Compartment> getTasks(Compartment c)
    {
        return c.stream( Compartment.class ).filter( n -> isTask( n ) ).toList();
    }

    public static List<Compartment> getWorkflows(Compartment c)
    {
        return c.stream( Compartment.class ).filter( n -> isWorkflow( n ) ).toList();
    }

    public static List<Node> getStructs(Compartment c)
    {
        return c.stream( Node.class ).filter( n -> isStruct( n ) ).toList();
    }

    public static List<Compartment> getCycles(Compartment c)
    {
        return c.stream( Compartment.class ).filter( n -> isCycle( n ) ).toList();
    }

    public static Compartment getParentCycle(Node c)
    {
        Compartment parent = c.getCompartment();
        while( parent != null  && !(parent instanceof Diagram))
        {
            if( isCycle( parent ) )
                return parent;
            parent = parent.getCompartment();
        }
        return null;
    }
    
    /**
     * @return all conditional parents for given node before first enclosing cycle
     */
    public static List<Compartment> getParentIfs(Node c)
    {
        List<Compartment> result = new ArrayList<>();
        Compartment parent = c.getCompartment();
        while( !isCycle ( parent  ) && !(parent instanceof Diagram))
        {
            if( isConditional( parent ) )
                result.add( parent );
            parent = parent.getCompartment();
        }
        return result;
    }

    /**
     * @return all cycle parents for given node
     */
    public static List<Compartment> getParentCycles(Node c)
    {
        List<Compartment> result = new ArrayList<>();
        Compartment parent = c.getCompartment();
        while( ! ( parent instanceof Diagram ) )
        {
            if( isCycle( parent ) )
                result.add( parent );
            parent = parent.getCompartment();
        }
        return result;
    }

    public static List<Node> getExternalParameters(Compartment c)
    {
        return c.stream( Node.class ).filter( n -> isExternalParameter( n ) ).distinct( n -> WorkflowUtil.getName( n ) )
                .sorted( new PositionComparator() ).toList();
    }

    public static class PositionComparator implements Comparator<Node>
    {
        @Override
        public int compare(Node o1, Node o2)
        {
            int p1 = getPosition( o1 );
            int p2 = getPosition( o2 );
            return p1 > p2 ? 1 : p1 < p2 ? -1 : 0;
        }
    }

    public static Node getTarget(Node input)
    {
        return input.edges().map( e -> e.getOutput() ).findAny().orElse( null );
    }

    public static List<Compartment> getCalls(Compartment c)
    {
        return c.stream( Compartment.class ).filter( n -> isCall( n ) ).toList();
    }

    public static List<Node> getExpressions(Compartment c)
    {
        return c.stream( Node.class ).filter( n -> isExpression( n ) ).toList();
    }

    public static List<Compartment> getAllCalls(Compartment c)
    {
        return c.recursiveStream().select( Compartment.class ).filter( n -> isCall( n ) ).toList();
    }

    public static List<Node> getInputs(Compartment c)
    {
        if (c instanceof Diagram)
            return getExternalParameters(c);
        return c.stream( Node.class ).filter( n -> isInput( n ) ).toList();
    }

    /**
     * Returns all inputs of given task or call in order of their position excluding all inputs which do not have position
     */
    public static List<Node> getOrderedInputs(Compartment c)
    {
        List<Node> preliminary = getInputs( c );
        Node[] result = new Node[preliminary.size()];
        for( Node node : preliminary )
        {
            int position = WorkflowUtil.getPosition( node );
            if( position >= 0 )
                result[position] = node;
        }
        return StreamEx.of( result ).nonNull().toList();
    }

    public static List<Node> getOutputs(Compartment c)
    {
        if (c instanceof Diagram)
            return getExternalOutputs(c);
        return c.stream( Node.class ).filter( n -> isOutput( n ) ).sorted( new PositionComparator() ).toList();
    }

    public static List<Node> getExternalOutputs(Compartment c)
    {
        return c.stream( Node.class ).filter( n -> isExternalOutput( n ) ).toList();
    }

    public static Map<String, String> getRequirements(Compartment c)
    {
        Object val = c.getAttributes().getValue( WDLConstants.REQUIREMENTS_ATTR );
        if( val instanceof Map )
            return (Map<String, String>)val;
        return null;
    }
    public static void setRequirements(Compartment c, Map<String, String> requirements)
    {
        c.getAttributes().add( new DynamicProperty( WDLConstants.REQUIREMENTS_ATTR, Map.class, requirements ) );
    }

    public static Map<String, String> getHints(Compartment c)
    {
        Object val = c.getAttributes().getValue( WDLConstants.HINTS_ATTR );
        if( val instanceof Map )
            return (Map<String, String>)val;
        return null;
    }
    public static void setHints(Compartment c, Map<String, String> hints)
    {
        c.getAttributes().add( new DynamicProperty( WDLConstants.HINTS_ATTR, Map.class, hints ) );
    }

    public static Map<String, String> getRuntime(Compartment c)
    {
        Object val = c.getAttributes().getValue( WDLConstants.RUNTIME_ATTR );
        if( val instanceof String[] )
        {
            String[] array = (String[])val;
            Map<String, String> result = new HashMap<>();
            for( String s : array )
            {
                String[] split = s.split( "#" );
                result.put( split[0], split[1] );
            }
            return result;
        }
        return null;
    }
    public static void setRuntime(Compartment c, Map<String, String> runtime)
    {
        setMapAttribute( c, WDLConstants.RUNTIME_ATTR, runtime );
    }

    public static Map<String, String> getMeta(Compartment c)
    {
        Map<String, String> result = new HashMap<>();
        Object val = c.getAttributes().getValue( WDLConstants.META_ATTR );
        if( val instanceof String[] )
        {
            String[] array = (String[])val;
            for( String s : array )
            {
                String[] split = s.split( "#" );
                result.put( split[0], split[1] );
            }
        }
        return result;
    }

    public static void setMeta(Compartment c, MetaInfo meta)
    {
        setMapAttribute( c, meta.getName(), meta.getValues() );
    }

    public static void setMapAttribute(Compartment c, String attributeName, Map<String, String> values)
    {
        String[] vals = values.entrySet().stream().map( e -> (String) ( e.getKey() + "#" + toWDL( e.getValue() ) ) )
                .toArray( String[]::new );
        c.getAttributes().add( new DynamicProperty( attributeName, String[].class, vals ) );
    }

    public static Map<String, String> getParameterMeta(Compartment c)
    {
        Map<String, String> result = new HashMap<>();
        Object val = c.getAttributes().getValue( WDLConstants.PARAMETER_META_ATTR );
        if( val instanceof String[] )
        {
            String[] array = (String[])val;
            for( String s : array )
            {
                String[] split = s.split( "#" );
                result.put( split[0], split[1] );
            }
        }
        return result;
    }

    public static String getShortDeclaration(Node n)
    {
        return getType( n ) + " " + getName( n );
    }
    public static String getDeclaration(Node n)
    {
        return getType( n ) + " " + getName( n ) + " = " + getExpression( n );
    }
    public static String[] getArguments(Node n)
    {
        Object value = n.getAttributes().getValue( WDLConstants.ARGUMENTS_ATTR );
        if( value instanceof String[] )
            return (String[])value;
        return null;
    }
    public static void setArguments(Node n, Set<String> args)
    {
        if( args == null )
            return;
        n.getAttributes()
                .add( new DynamicProperty( WDLConstants.ARGUMENTS_ATTR, String[].class, StreamEx.of( args ).toArray( String[]::new ) ) );
    }

    public static void setExpressionInfo(Node n, ExpressionInfo info)
    {
        n.getAttributes().add( new DynamicProperty(WDLConstants.EXPRESSION_INFO_ATTR, ExpressionInfo.class, info.clone() ));
    }
    
    public static ExpressionInfo getExpressionInfo(Node n)
    {
        try
        {
            Object obj = n.getAttributes().getValue( WDLConstants.EXPRESSION_INFO_ATTR );
            if( obj instanceof ExpressionInfo )
                return (ExpressionInfo)obj;
            return null;
        }
        catch( Exception ex )
        {
            return null;
        }
    }

    public static String getExpression(Node n)
    {
        ExpressionInfo info = getExpressionInfo( n );
        if (info == null)
            return null;
        return info.getExpression();
    }
    
    public static void setExpression(Node n, String expression)
    {
        if (getExpressionInfo( n ) == null)
        {
            ExpressionInfo info = new ExpressionInfo();
            info.setType(getType(n));
            info.setName( getName(n) );
            setExpressionInfo( n, info );
        }
        getExpressionInfo( n ).setExpression( expression );
    }
    
    public static Integer getPosition(Node n)
    {
        Object val = n.getAttributes().getValue( WDLConstants.POSITION_ATTR );
        if( val instanceof Integer )
            return (Integer)val;
        return -1;
    }
    public static void setPosition(Node n, int expression)
    {
        n.getAttributes().add( new DynamicProperty( WDLConstants.POSITION_ATTR, Integer.class, expression ) );
    }

    public static void setType(Node n, String type)
    {
        n.getAttributes().add( new DynamicProperty( WDLConstants.TYPE_ATTR, String.class, type ) );
    }

    public static String getType(Node n)
    {
        return  n.getAttributes().getValueAsString( WDLConstants.TYPE_ATTR );
    }
    
    public static String getDefaultValue(Node n)
    {
        if( n.getAttributes().hasProperty( WDLConstants.DEFAULT_VALUE_ATTR ) )
            return n.getAttributes().getValueAsString( WDLConstants.DEFAULT_VALUE_ATTR );
        return null;
    }
    public static void setDefaultValue(Node n, String value)
    {
        n.getAttributes().add( new DynamicProperty( WDLConstants.DEFAULT_VALUE_ATTR, String.class, value ) );
    }

    public static String getCallName(Compartment n)
    {
        String nfName = n.getAttributes().getValueAsString( ReservedNameProcessor.CALL_NAME );
        if( nfName != null )
            return nfName;
        String alias = getAlias(n);
        if (alias != null && !alias.isEmpty())
            return alias;
        return getTaskRef(n);
    }

    public static Node findConditionNode(Compartment conditional)
    {
        Node conditionPort = conditional.stream( Node.class ).findAny( n -> isConditionalPort( n ) ).orElse( null );
        if( conditionPort == null )
            return null;
        Node condition = conditionPort.edges().map( e -> e.getOtherEnd( conditionPort ) ).findAny( n -> isCondition( n ) ).orElse( null );
        return condition;
    }

    public static String findCondition(Compartment conditional)
    {
        Node conditionPort = conditional.stream( Node.class ).findAny( n -> isConditionalPort( n ) ).orElse( null );
        if( conditionPort == null )
            return "true";
        Node condition = conditionPort.edges().map( e -> e.getOtherEnd( conditionPort ) ).findAny( n -> isCondition( n ) ).orElse( null );
        if( condition == null )
            return "true";
        return getExpression( condition );
    }

    public static void setCallName(Node n, String name)
    {
        n.getAttributes().add( new DynamicProperty( WDLConstants.CALL_NAME_ATTR, String.class, name ) );
    }

    public static List<ImportProperties> getImports(Diagram diagram)
    {
        return gatherImports( diagram );
    }

    public static List<ImportProperties> gatherImports(Diagram diagram)
    {
        List< ImportProperties> result = new ArrayList<>();

        for( Compartment call : diagram.recursiveStream().select( Compartment.class ).filter( n -> isCall( n ) ) )
        {
            String diagramAlias = getExternalDiagramAlias( call );
            String diagramName = getDiagramRef( call );
            String taskName = getTaskRef( call );
            String nfImportName = call.getAttributes().getValueAsString( ReservedNameProcessor.IMPORT_NAME );
            if( nfImportName != null )
                taskName = nfImportName;
            String alias = getAlias(call);
            if( diagramName != null )
            {
                ImportProperties ip = new ImportProperties( diagramName, alias );
                ip.setName( taskName );
                ip.setSourceAlias(diagramAlias);
                result.add( ip );
            }
        }
        return result;
    }

    public static String getQualifiedName(Node n)
    {
        if( isOutput( n ) && isCall( n.getCompartment() ) )
        {
            return getCallName( n.getCompartment() ) + "." + getName( n );
        }
        return getName(n);
    }

    public static String getName(Node n)
    {
        try
        {
            return n.getAttributes().getValueAsString( WDLConstants.NAME_ATTR );
        }
        catch( Exception ex )
        {
            return "ERROR " + ex.getMessage();
        }
    }

    public static void copyExpresion(Node n, Node from)
    {
        if( getName( n ) == null )
            setName( n, getName( from ) );
        if( getType( n ) == null )
            setType( n, getType( from ) );
        if( getExpressionInfo( n ) == null )
            setExpressionInfo( n, getExpressionInfo( from ) );
    }

    public static void setName(Node n, String name)
    {
        n.getAttributes().add( new DynamicProperty( WDLConstants.NAME_ATTR, String.class, name ) );
    }

    public static void setWDLVersion(Diagram diagram, String version)
    {
        diagram.getAttributes().add( new DynamicProperty( WDLConstants.WDL_VERSION_ATTR, String.class, version ) );
    }
    
    public static void setVersion(Diagram diagram, String version)
    {
        diagram.getAttributes().add( new DynamicProperty( WDLConstants.VERSION_ATTR, String.class, version ) );
    }
    public static String getVersion(Diagram d)
    {
        return d.getAttributes().getValueAsString( WDLConstants.VERSION_ATTR );
    }

    public static void setCommandType(Compartment compartment, String type)
    {
        compartment.getAttributes().add( new DynamicProperty( WDLConstants.COMMAND_TYPE_ATTR, String.class, type ) );
    }
    public static String getCommandType(Compartment c)
    {
        return c.getAttributes().getValueAsString( WDLConstants.COMMAND_TYPE_ATTR );
    }

    public static void setCommand(Compartment compartment, String command)
    {
        compartment.getAttributes().add( new DynamicProperty( WDLConstants.COMMAND_ATTR, String.class, command ) );
    }
    public static String getCommand(Compartment c)
    {
        return c.getAttributes().getValueAsString( WDLConstants.COMMAND_ATTR );
    }

    public static void addBeforeCommand(Compartment compartment, ExpressionInfo dec)
    {
        ExpressionInfo[] newValue = null;
        Object before = getBeforeCommand( compartment );
        if( before instanceof ExpressionInfo[] )
        {
            ExpressionInfo[] oldValue = (ExpressionInfo[])before;
            newValue = new ExpressionInfo[oldValue.length + 1];
            System.arraycopy( oldValue, 0, newValue, 0, oldValue.length );
            newValue[oldValue.length] = dec;
        }
        else
        {
            newValue = new ExpressionInfo[] {dec};
        }
        setBeforeCommand( compartment, newValue );
    }

    public static void setBeforeCommand(Compartment compartment, ExpressionInfo[] beforeCommand)
    {
        compartment.getAttributes().add( new DynamicProperty( WDLConstants.BEFORE_COMMAND_ATTR, ExpressionInfo[].class, beforeCommand ) );
    }
    public static Object getBeforeCommand(Compartment c)
    {
        return c.getAttributes().getValue( WDLConstants.BEFORE_COMMAND_ATTR );
    }

    public static ExpressionInfo[] getBeforeCommandExpressions(Compartment c)
    {
        Object obj = getBeforeCommand( c );
        if( obj instanceof ExpressionInfo[] )
            return (ExpressionInfo[])obj;
        return new ExpressionInfo[0];
    }

    public static void setTaskRef(Compartment c, String ref)
    {
        c.getAttributes().add( new DynamicProperty( WDLConstants.TASK_REF_ATTR, String.class, ref ) );
    }
    public static String getTaskRef(Compartment c)
    {
        return c.getAttributes().getValueAsString( WDLConstants.TASK_REF_ATTR );
    }

    public static void setDiagramRef(Compartment c, String ref)
    {
        c.getAttributes().add( new DynamicProperty( WDLConstants.EXTERNAL_DIAGRAM, String.class, ref ) );
    }
    public static String getDiagramRef(Compartment c)
    {
        return c.getAttributes().getValueAsString( WDLConstants.EXTERNAL_DIAGRAM );
    }

    public static void setExternalDiagramAlias(Compartment c, String ref)
    {
        c.getAttributes().add( new DynamicProperty( WDLConstants.EXTERNAL_DIAGRAM_ALIAS_ATTR, String.class, ref ) );
    }
    public static String getExternalDiagramAlias(Compartment c)
    {
        return c.getAttributes().getValueAsString( WDLConstants.EXTERNAL_DIAGRAM_ALIAS_ATTR );
    }

    public static Compartment findCall(String taskName, Diagram diagram)
    {
        return diagram.recursiveStream().select( Compartment.class ).filter( c -> isCall( c ) && getCallName( c ).equals( taskName ) )
                .findAny().orElse( null );
    }

    public static Compartment findTask(String taskName, Diagram diagram)
    {
        return diagram.recursiveStream().select( Compartment.class ).filter( c -> isTask( c ) && c.getName().equals( taskName ) ).findAny()
                .orElse( null );
    }
    
    public static Compartment findCallee(Compartment call)
    {
        return findCallee(call, null);
    }
    /**
     * Returns task corresponding to this call in diagram and other diagrams in BioUML repository (for now only in the same data collection)
     * Or if this call is a call of workflow - return this workflow
     * TODO: maybe generalize if needed
     * @param call
     * @param diagram
     * @return
     */
    public static Compartment findCallee(Compartment call, Map<String, Diagram> diagrams)
    {
        Diagram diagram = Diagram.getDiagram( call );;
        String taskRef = getTaskRef( call );
        String ref = getDiagramRef( call );
        if (ref != null && !(ref.isEmpty()))
        {
            if( diagrams != null )
                diagram = diagrams.get( ref );
            else
            {
                DataCollection origin = diagram.getOrigin();
                if (origin == null)
                    return null;
                try
                {
                    diagram = (Diagram)origin.get( ref );
                }
                catch( Exception ex )
                {
                    return null;
                }
            }
        }
        Compartment c = findTask(taskRef, diagram);
        
        if (c == null)
        {
            String mainWorkflow = getWorkflowName( diagram );
            if (mainWorkflow.equals( taskRef ))
            {
                return diagram;
            }
            for( Compartment innerWorkflow : getWorkflows( diagram ) )
            {
                if( innerWorkflow.getName().equals( taskRef ) )
                {
                    return innerWorkflow;
                }
            }
        }
        return c;
    }

    public static List<Compartment> findCalls(String taskName, Compartment compartment)
    {
        return compartment.recursiveStream().select( Compartment.class )
                .filter( c -> isCall( c ) && getCallName( c ).equals( taskName ) || taskName.equals( getResultName( c ) ) ).toList();
    }

    /**
     * @return name of the result generated by call associated with compartment
     */
    public static String getResultName(Compartment c)
    {
        Object resultName = c.getAttributes().getValue( Util.RESULT_NAME_ATTR );
        return resultName == null || "".equals( resultName ) ? null : resultName.toString();
    }
    
    public static void setResultName(Compartment c, String resultName)
    {
        c.getAttributes().add( new DynamicProperty( Util.RESULT_NAME_ATTR, String.class, resultName ) );
    }

    public static List<Node> findSources(String arg, Compartment compartment)
    {
        List<Node> sources = new ArrayList<>();
        if( arg.contains( "." ) )
        {
            String first = arg.split( "\\." )[0];
            String second = arg.split( "\\." )[1];

            if( first.equals( "params" ) )
            {
                for( Node source : WorkflowUtil.findExpressionNodes( compartment, arg ) )
                    sources.add( source );
                return sources;
            }

            List<Compartment> calls = WorkflowUtil.findCalls( first, compartment );
            for( Compartment call : calls )
            {
                if( second.equals( "out" ) )
                {
                    Node source = call.stream( Node.class ).filter( n -> WorkflowUtil.isOutput( n ) ).findAny().orElse( null );
                    if( source != null )
                        sources.add( source );
                }
                else
                {
                    Node source = call.stream( Node.class )
                            .filter( n -> WorkflowUtil.isOutput( n ) && second.equals( WorkflowUtil.getName( n ) ) ).findAny()
                            .orElse( null );
                    if( source != null )
                        sources.add( source );
                }
            }
            sources.addAll( WorkflowUtil.findExpressionNodes( compartment, first ) );
        }
        else
        {
            List<Compartment> calls = WorkflowUtil.findCalls( arg, compartment );
            for( Compartment call : calls )
            {
                Node source = call.stream( Node.class ).filter( n -> WorkflowUtil.isOutput( n ) ).findAny().orElse( null );
                if( source != null )
                    sources.add( source );
            }

            sources.addAll( WorkflowUtil.findExpressionNodes( compartment, arg ) );
        }
        return sources;
    }

    /** 
     * Finds input node inside this task or call by its variable name
     */
    public static Node findInput(String name, Compartment parent)
    {
        return parent.stream( Node.class ).filter( n -> isInput( n ) && getName( n ).equals( name ) ).findAny().orElse( null );
    }
    
    public static Node findExternalParameter(String name, Compartment parent)
    {
        return parent.stream( Node.class ).filter( n -> isExternalParameter( n ) && getName( n ).equals( name ) ).findAny().orElse( null );
    }

    public static Node findExternalOutput(String name, Compartment parent)
    {
        return parent.stream( Node.class ).filter( n -> isExternalOutput( n ) && getName( n ).equals( name ) ).findAny().orElse( null );
    }
    
    public static Node findOutput(String name, Compartment parent)
    {
        return parent.stream( Node.class ).filter( n -> isOutput( n ) && getName( n ).equals( name ) ).findAny().orElse( null );
    }

    public static List<String> findPossibleArguments(String input)
    {
        List<String> matches = new ArrayList<>();
        Pattern pattern = Pattern.compile( "[A-Za-z][A-Za-z0-9_.]*" );
        Matcher matcher = pattern.matcher( input );
        while( matcher.find() )
        {
            matches.add( matcher.group() );
        }
        List<String> paramsModified = new ArrayList<>();
        for( String match : matches )
        {
            if( match.startsWith( "params." ) )//TODO: fix this hack
                paramsModified.add( match.substring( 7 ) );

            if( match.endsWith( ".out" ) )
            {
                paramsModified.add( match.substring( 0, match.lastIndexOf( "." ) ) );
            }
            else if( match.contains( ".out." ) )
            {
                paramsModified.add( match.substring( 0, match.indexOf( "." ) ) );
            }
        }

        matches.addAll( paramsModified );
        return matches;
    }

    public static Compartment getEnclosingdWorkflow(Node node)
    {
        if( node instanceof Diagram )
            return (Diagram)node;
        Compartment c = node.getCompartment();
        while( ! ( c instanceof Diagram || isWorkflow( c ) ) )
            c = c.getCompartment();
        return c;
    }

    public static Node findNode(Compartment c, String name)
    {
       return c.recursiveStream().select( Node.class ).filter( n->name.equals(getName(n) )).findAny().orElse( null );
    }
    
    public static Set<Node> findExpressionNodes(Compartment c, String name)
    {
        return c.recursiveStream().select( Node.class )
                .filter( n -> ( isExternalParameter( n ) || isExpression( n ) || isCycleVariable( n ) ) )
                .filter( n -> name.equals( getName( n ) ) ).toSet();
    }

    public static Node findExpressionNode(Compartment c, String expression)
    {
        return c.recursiveStream().select( Node.class )
                .filter( n -> isExpression( n ) && getExpression( n ) != null && getExpression( n ).equals( expression ) ).findAny()
                .orElse( null );
    }

    public static <T> List<T> findChild(biouml.plugins.wdl.parser.Node node, Class<T> c)
    {
        List<T> result = new ArrayList<>();
        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            biouml.plugins.wdl.parser.Node child = node.jjtGetChild( i );
            if( c.isInstance( child ) )
            {
                result.add( c.cast( child ) );
            }
        }
        return result;
    }

    public static String getCycleVariable(Compartment c)
    {
        for( Node node : c.getNodes() )
        {
            if( isCycleVariable( node ) )
                return getName( node );
        }
        return null;
    }

    public static Node getCycleVariableNode(Compartment cycle)
    {
        for( Node node : cycle.getNodes() )
        {
            if( isCycleVariable( node ) )
                return node;
        }
        return null;
    }

    public static Node getCycleNode(Compartment c)
    {
        for( Node node : c.getNodes() )
        {
            if( isCycleVariable( node ) )
            {
                Node arrayNode = getSource( node );
                if( arrayNode != null )
                    return arrayNode;
            }
        }
        return null;
    }

    /**
     * Returns node which is a source for current node expression
     * TODO: maybe in some cases there will be several sources i.e. x = y + z
     * @param node
     * @return
     */
    public static Node getSource(Node node)
    {
        return node.edges().filter( e -> e.getOutput().equals( node ) ).map( e -> e.getInput() ).findAny().orElse( null );
    }
    
    public static Node findCallOutputSource(Node node)
    {
        return getSources( node ).filter( n->isOutput( n ) && isCall( n.getCompartment() )).findAny().orElse( null );
    }
    
    public static String getCycleName(Compartment c)
    {
        Node cycleNode = getCycleNode( c );
        return cycleNode == null ? null : getName( cycleNode );
    }

    public static List<Node> orderCallsScatters_OLD(Compartment compartment)
    {
        List<Node> result = new ArrayList<>();
        Map<Node, Set<Node>> previousSteps = new HashMap<>();
        for( Node c : compartment.stream( Node.class ).filter( c -> isCall( c ) || isCycle( c ) || isExpression( c ) || isConditional( c )
                || isExternalParameter( c ) || isCycleVariable( c ) || isCondition( c ) ) )
            previousSteps.put( c, getPreviousSteps( c, compartment ) );

        Set<Node> added = new HashSet<>();
        while( previousSteps.size() > 0 )
        {
            for( Node key : previousSteps.keySet() )
            {
                Set<Node> steps = previousSteps.get( key );
                steps.removeAll( added );
                if( steps.isEmpty() )
                {
                    result.add( key );
                    added.add( key );
                }
            }
            for( Node c : added )
                previousSteps.remove( c );
//            print(previousSteps);
        }
        return result;
    }
    
    public static List<Node> orderCallsScatters(Compartment compartment)
    {
        Map<Node, Set<Node>> previousSteps = new LinkedHashMap<>();
        Map<Node, List<Node>> nextSteps = new HashMap<>();
        Map<Node, Integer> dependencyCount = new HashMap<>();

        for( Node c : compartment.stream( Node.class ).filter( c -> isCall( c ) || isCycle( c ) || isExpression( c ) || isConditional( c )
                || isExternalParameter( c ) || isCycleVariable( c ) || isCondition( c ) ) )
        {
            previousSteps.put( c, getPreviousSteps( c, compartment ) );
        }

        // Build reverse dependencies
        for( Map.Entry<Node, Set<Node>> entry : previousSteps.entrySet() )
        {
            Node node = entry.getKey();

            Set<Node> dependencies = new HashSet<>( entry.getValue() );
            dependencies.retainAll( previousSteps.keySet() );

            dependencyCount.put( node, dependencies.size() );

            for( Node dependency : dependencies )
            {
                nextSteps.computeIfAbsent( dependency, k -> new ArrayList<>() ).add( node );
            }
        }

        Queue<Node> ready = new ArrayDeque<>();

        for( Node node : previousSteps.keySet() )
        {
            if( dependencyCount.get( node ) == 0 )
                ready.add( node );
        }

        List<Node> result = new ArrayList<>( previousSteps.size() );

        while( !ready.isEmpty() )
        {
            Node node = ready.poll();
            result.add( node );

            for( Node next : nextSteps.getOrDefault( node, Collections.emptyList() ) )
            {
                int remaining = dependencyCount.get( next ) - 1;
                dependencyCount.put( next, remaining );

                if( remaining == 0 )
                    ready.add( next );
            }
        }

        if( result.size() != previousSteps.size() )
            throw new IllegalStateException( "Cyclic dependencies detected" );

        return result;
    }
    public static void print(Map<Node, Set<Node>> prevs)
    {
        for (Entry<Node, Set<Node>> prev: prevs.entrySet())
        {
            System.out.println(  prev.getKey().getName() +"  "+ StreamEx.of(prev.getValue()).map( n->n.getName() ).joining(", "));
        }
    }

    public static Set<Node> getPreviousSteps(Node n, Compartment threshold)
    {
        return getEdges( n ).filter( e -> isInside( e.getInput(), threshold ) ).map( e -> getCallOrCycle( e.getInput(), threshold ) )
                .without( n ).nonNull().toSet();
    }

    private static StreamEx<Edge> getEdges(Node node)
    {
        Set<Edge> result = node.edges().toSet();
        if( node instanceof Compartment )
        {
            Compartment c = (Compartment)node;
            result.addAll( c.recursiveStream().select( Node.class ).flatMap( n -> n.edges() )
                    .filter( e -> !isInside( e.getInput(), c ) && isInside( e.getOutput(), c ) ).toSet() );

        }
        return StreamEx.of( result );
    }

    private static Node getCallOrCycle(Node node, Compartment threshold)
    {
        if( !isInside( node, threshold ) )
            return null;

        //        if( isExpression( node ) )
        //            return node;//todo: expression inside workflows!

        Compartment c = node.getCompartment();
        LinkedList<Compartment> parents = new LinkedList<>();
        while( !threshold.equals( c ) )
        {
            parents.add( c );
            c = c.getCompartment();
        }

        while( !parents.isEmpty() )
        {
            Compartment lastParent = parents.pollLast();
            if( isCycle( lastParent ) || isCall( lastParent ) || isConditional( lastParent ) )
                return lastParent;
        }
        return node;
    }

    public static boolean isInside(Node node, Compartment c)
    {
        Compartment parent = node.getCompartment();
        while( true )
        {
            if( parent.equals( c ) )
                return true;
            else if( parent instanceof Diagram )
                return false;
            parent = parent.getCompartment();
        }
    }

    //    public static void addImport(Diagram diagram, Diagram source, String alias)
    //    {
    //        DynamicProperty dp = diagram.getAttributes().getProperty( WDLConstants.IMPORTS_ATTR );
    //        if( dp == null )
    //        {
    //            dp = new DynamicProperty( WDLConstants.IMPORTS_ATTR, ImportProperties[].class, new ImportProperties[0] );
    //            diagram.getAttributes().add( dp );
    //        }
    //        ImportProperties[] value = (ImportProperties[])dp.getValue();
    //
    //        for( ImportProperties ip : value )
    //        {
    //            if( ip.getAlias().equals( alias ) && ip.getSource().toString().equals( source.getCompletePath().toString()) )
    //                return;
    //        }
    //        ImportProperties[] newValue = new ImportProperties[value.length + 1];
    //        System.arraycopy( value, 0, newValue, 0, value.length );
    //        newValue[value.length] = new ImportProperties( source.getCompletePath(), alias );
    //        dp.setValue( newValue );
    //    }

    public static void setAlias(Compartment call, String alias)
    {
        call.getAttributes().add( new DynamicProperty( WDLConstants.CALL_NAME_ATTR, String.class, alias ) );
    }
    public static String getAlias(Node call)
    {
        DynamicProperty dp = call.getAttributes().getProperty( WDLConstants.CALL_NAME_ATTR );
        if( dp == null || dp.getValue() == null)
            return null;
        return dp.getValue().toString();
    }

    public static String findExpression(String variable, Compartment process)
    {
        Object beforeCommand = getBeforeCommand( process );
        if( beforeCommand instanceof ExpressionInfo[] )
        {
            for( ExpressionInfo declaration : (ExpressionInfo[])beforeCommand )
            {
                if( declaration.getName().equals( variable ) )
                    return declaration.getExpression();
            }
        }
        return null;
    }

    public static List<String> findVariables(String input)
    {
        List<String> matches = new ArrayList<>();
        // Regex to match ~{...} including braces, non-greedy inside
        Pattern pattern = Pattern.compile( "~\\{([^}]+)\\}" );
        Matcher matcher = pattern.matcher( input );
        while( matcher.find() )
            matches.add( matcher.group( 1 ) );
        return matches;
    }

    public static void export(DataElement de, File dir) throws Exception
    {
        if( !dir.exists() && !dir.mkdirs() )
            throw new Exception( "Failed to create directory '" + dir.getName() + "'." );
        if( de instanceof TextDataElement )
        {
            String str = ( (TextDataElement)de ).getContent();
            File exported = new File( dir, de.getName() );
            ApplicationUtils.writeString( exported, str );
        }
        else if( de instanceof Diagram )
        {
            NextFlowGenerator generator = new NextFlowGenerator( false );
            String nextFlow = generator.generate( (Diagram)de );
            String name = de.getName();
            if (!name.endsWith( ".nf "))
                name = name +".nf";
            File exported = new File( dir, name );
            ApplicationUtils.writeString( exported, nextFlow );
        }
        else if( de instanceof GenericDataCollection )
        {
            File exportedDir = new File( dir, de.getName() );
            exportedDir.mkdirs();
            for( Object innerDe : ( (DataCollection<?>)de ) )
                export( (DataElement)innerDe, new File( dir, de.getName() ) );
        }
        else
        {
            File exported = new File( dir, de.getName() );
            File sourceFile = DataCollectionUtils.getElementFile( de );
            ApplicationUtils.linkOrCopyFile( exported, sourceFile, null );
            //            FileExporter exporter = new FileExporter();
            //            exporter.doExport( de, exported );
        }
    }

    public static String toWDL(Object obj)
    {
        if( obj instanceof Map )
        {
            Map<String, Object> map = (Map<String, Object>)obj;
            StringBuilder builder = new StringBuilder();
            builder.append( " { " );
            boolean isCommaNeeded = false;
            for( Entry<String, Object> e : map.entrySet() )
            {
                String key = e.getKey();
                if( isCommaNeeded )
                    builder.append( ", " );
                isCommaNeeded = true;
                builder.append( key );
                builder.append( ": " );
                Object value = e.getValue();
                if( value instanceof String )
                {
                    builder.append( value );
                }
                else if( value instanceof Map )
                {
                    builder.append( toWDL( (Map<String, Object>)value ) );
                }
            }
            builder.append( " } " );
            return builder.toString();
        }
        return obj.toString();
    }

    /**
     * Removes input from task or call reordering remaining inputs
     */
    public static void removeInput(String name, Compartment c) throws Exception
    {
        Node node = findInput( name, c );
        if( node == null )
            throw new Exception( "Can not fint input " + name + " in " + c.getName() );

        c.remove( node.getName() );
        int position = getPosition( node );
        List<Node> inputs = c.stream( Node.class ).filter( n -> isInput( n ) ).toList();
        for( Node otherInput : inputs )
        {
            int otherPos = getPosition( otherInput );
            if( otherPos > position )
                setPosition( otherInput, otherPos - 1 );
        }
    }

    public static void setStructMembers(Node node, ExpressionInfo[] declarations)
    {
        node.getAttributes().add( new DynamicProperty( WDLConstants.STRUCT_MEMBERS_ATTR, ExpressionInfo[].class, declarations ) );
    }

    public static ExpressionInfo[] getStructMembers(Node node)
    {
        Object declarations = node.getAttributes().getValue( WDLConstants.STRUCT_MEMBERS_ATTR );
        if( declarations instanceof ExpressionInfo[] )
            return (ExpressionInfo[])declarations;
        return new ExpressionInfo[0];
    }

    public static boolean isDependent(Node node, Node from)
    {
        for( Node source : getSources( node ) )
        {
            if( isDependent( source, from ) )
                return true;
        }
        return false;
    }

    /**
     * Returns stream of all immediate sources of current node
     */
    public static StreamEx<Node> getSources(Node node)
    {
        return node.edges().map( e -> e.getInput() ).without( node );
    }

    public static boolean isCallResult(Node node)
    {
        return getSources( node ).anyMatch( n -> isCall( n.getCompartment() ) );
    }

    /**
     * @return true if node is inside given compartment (maybe sveral levels deep)
     */
    public static boolean isInside(Compartment c, Node node)
    {
        Compartment parent = node.getCompartment();
        while( parent != null && ! ( parent instanceof Diagram ) )
        {
            if( parent.equals( c ) )
                return true;
            parent = parent.getCompartment();
        }
        return false;
    }
    
    public static void setRuntimeProperty(Compartment process, String name, String property)
    {
        Map<String, String> runTime = WorkflowUtil.getRuntime( process );
        runTime.put( name, property );
        WorkflowUtil.setRuntime( process, runTime );
    }
    
    /**
     * Returns true if workflow diagram have only task definitions
     */
    public static boolean hasOnlyTasks(Diagram diagram)
    {
       return !diagram.stream(Node.class).anyMatch(n -> !isTask(n));
    }
    
    public static String getWorkflowName(Compartment c)
    {
        if( c instanceof Diagram )
        {
            String name = c.getAttributes().getValueAsString( WDLConstants.WORKFLOW_NAME );
            if( name != null )
                return name;
        }
        return c.getName();
    }
    
    /**
     * Infer type of call result executed in cycles and conditional blocks
     * i.e. if result type of call is TYPE 
     * call(x) => TYPE
     * then:
     * - for (i in array) call(i) => Array[TYPE]
     * - if ( condition ) call(x) => TYPE?
     * - for ( i in array ) if (condition ) call(i) => Array[TYPE?]
     * - if ( condition ) for ( i in array ) call(i) => Array[TYPE]?
     * @param output
     * @return
     */
    public static String inferType(Node output)
    {
        Compartment call = output.getCompartment();
        String baseType = getType(output);
        
        Compartment parent = call.getCompartment();
        while( ! ( parent instanceof Diagram ) )
        {
            if( isConditional( parent ) && !baseType.endsWith( "?" ))
                baseType = baseType + "?";
            else if( isCycle( parent ) )            
                baseType = "Array[" + baseType + "]";
            parent = parent.getCompartment();
        }
        return baseType;
    }
    
    public static boolean isInCycle(Node node)
    {
        Compartment parent = node.getCompartment();
        while( parent != null && ! ( parent instanceof Diagram ) )
        {
            if( WorkflowUtil.isCycle( parent ) )
                return true;
            parent = parent.getCompartment();
        }
        return false;
    }
    
    public static String getWDLCommandType(Compartment task)
    {
        Object val = task.getAttributes().getValue( WDLConstants.WDL_COMMAND_TYPE_ATTR );
        if (val instanceof String)
            return (String)val;
        else if (val == null)
            return WDLConstants.ARROW_COMMAND_TYPE; 
        else
            return "ERROR";
    }
    
    public static void setWDLCommandType(Compartment task, String type)
    {
        task.getAttributes().add( new DynamicProperty(  WDLConstants.WDL_COMMAND_TYPE_ATTR, String.class, type ) );
    }
}
