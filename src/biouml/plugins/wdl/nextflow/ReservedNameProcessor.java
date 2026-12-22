package biouml.plugins.wdl.nextflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.developmentontheedge.beans.DynamicProperty;

import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.parser2.VariableRenamer;

/**
 * Normalizes WDL identifiers that cannot be used as Nextflow identifiers.
 * Run on the cloned diagram, before any Nextflow-specific graph transformations.
 */
public class ReservedNameProcessor
{
    // Groovy keywords, plus a few Nextflow-specific script names.
    // Context-sensitive Groovy identifiers are deliberately not included.
    private static final Set<String> RESERVED_NAMES = Set.of( "abstract", "as", "assert", "break", "case", "catch", "class", "Class", "const",
            "continue", "def", "default", "do", "else", "enum", "extends", "false", "final", "finally", "for", "goto", "if", "implements",
            "import", "in", "instanceof", "interface", "native", "new", "null", "package", "private", "protected", "public", "return",
            "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "trait", "transient", "true", "try", "void",
            "volatile", "while", "process", "workflow", "include", "params", "channel" );

    private static final String ORIGINAL_NAME = "wdlOriginalName";
    private static final String ORIGINAL_CALL = "wdlOriginalCallName";
    private static final String CALLABLE_NAME = "nfCallableName";
    private static final String CALLABLE_SOURCE = "nfCallableSourceName";
    public static final String CALL_NAME = "nfCallName";
    public static final String IMPORT_NAME = "nfImportName";

    private final Map<String, Diagram> allDiagrams;
    private final Map<Diagram, NamePlan> plans = new IdentityHashMap<>();

    public ReservedNameProcessor(Map<String, Diagram> allDiagrams)
    {
        this.allDiagrams = allDiagrams;
    }

    public static boolean isReserved(String name)
    {
        return name != null && RESERVED_NAMES.contains( name );
    }

    private static String allocateName(String name, String suffix, Set<String> usedNames)
    {
        String base = name + suffix;
        String result = base;
        int index = 1;
        while( !usedNames.add( result ) )
            result = base + "_" + index++;
        return result;
    }

    private static String attribute(Node node, String name)
    {
        return node.getAttributes().getValueAsString( name );
    }

    private static void setAttribute(Node node, String name, String value)
    {
        node.getAttributes().add( new DynamicProperty( name, String.class, value ) );
    }

    private static String definitionName(Compartment definition)
    {
        return WorkflowUtil.isTask( definition ) ? definition.getName() : WorkflowUtil.getWorkflowName( definition );
    }

    /** Name used in the generated process/workflow definition. */
    public static String getCallableName(Compartment definition)
    {
        String original = definitionName( definition );
        // copyTask clones the attributes of a definition. An alias clone has a
        // different physical name and must not inherit its source's NF name.
        String source = attribute( definition, CALLABLE_SOURCE );
        String safe = attribute( definition, CALLABLE_NAME );
        return original.equals( source ) && safe != null ? safe : original;
    }

    /** Public WDL name of a declaration, even after its internal name changed. */
    public static String getOriginalName(Node node)
    {
        String original = attribute( node, ORIGINAL_NAME );
        return original != null ? original : WorkflowUtil.getName( node );
    }

    public static String getOriginalCallName(Compartment call)
    {
        String original = attribute( call, ORIGINAL_CALL );
        return original != null ? original : WorkflowUtil.getCallName( call );
    }

    private static boolean isImported(Compartment call)
    {
        String ref = WorkflowUtil.getDiagramRef( call );
        return ref != null && !ref.isEmpty();
    }

    private static Compartment scopeOf(Node node)
    {
        if (node instanceof Diagram)
            return null;
        for( Compartment c = node.getCompartment(); c != null; c = c.getCompartment() )
        {
            if( WorkflowUtil.isStruct( c ) )
                return null;
            if( c instanceof Diagram || WorkflowUtil.isTask( c ) || WorkflowUtil.isWorkflow( c ) )
                return c;
        }
        return null;
    }

    private static boolean isDeclaration(Node node)
    {
        if (node instanceof Diagram)
            return false;
        if( WorkflowUtil.isCall( node.getCompartment() ) )
            return false;

        return WorkflowUtil.isInput( node ) || WorkflowUtil.isOutput( node )
                || WorkflowUtil.isExternalParameter( node ) || WorkflowUtil.isExternalOutput( node )
                || WorkflowUtil.isExpression( node ) || WorkflowUtil.isCycleVariable( node );
    }

    private static void remember(Set<String> names, String name)
    {
        if( name != null && !name.isBlank() )
            names.add( name );
    }

    private static Map<String, String> variableNames(Set<String> originalNames, Set<String> usedNames)
    {
        Map<String, String> result = new HashMap<>();
        // Allocate in stable order, including when an importing diagram
        // independently calculates the name plan for a module.
        for( String name : new TreeSet<>( originalNames ) )
        {
            if( isReserved( name ) )
                result.put( name, allocateName( name, "_v", usedNames ) );
        }
        return result;
    }

    private static final class NamePlan
    {
        final Set<String> usedNames = new HashSet<>();
        final Map<String, String> definitions = new HashMap<>();
        final Map<Compartment, Map<String, String>> variables = new IdentityHashMap<>();

        String callable(String original)
        {
            return definitions.getOrDefault( original, original );
        }

        Map<String, String> variables(Compartment scope)
        {
            return variables.getOrDefault( scope, Map.of() );
        }
    }

    private NamePlan plan(Diagram diagram)
    {
        NamePlan existing = plans.get( diagram );
        if( existing != null )
            return existing;

        NamePlan result = new NamePlan();
        List<Compartment> definitions = new ArrayList<>();
        definitions.addAll( WorkflowUtil.getTasks( diagram ) );
        definitions.addAll( WorkflowUtil.getWorkflows( diagram ) );
        definitions.add( diagram );
        definitions.sort( java.util.Comparator.comparing( ReservedNameProcessor::definitionName ) );

        List<Node> nodes = diagram.recursiveStream().select( Node.class ).toList();
        Map<Compartment, Set<String>> namesByScope = new IdentityHashMap<>();

        for( Compartment definition : definitions )
        {
            remember( result.usedNames, definitionName( definition ) );
            namesByScope.put( definition, new HashSet<>() );
        }

        for( Node node : nodes )
        {
            remember( result.usedNames, node.getName() );
            remember( result.usedNames, WorkflowUtil.getName( node ) );
            if( node instanceof Compartment && WorkflowUtil.isCall( node ) )
                remember( result.usedNames, WorkflowUtil.getCallName( (Compartment)node ) );
            if( !isDeclaration( node ) )
                continue;

            Compartment scope = scopeOf( node );
            if( scope != null && namesByScope.containsKey( scope ) )
                remember( namesByScope.get( scope ), WorkflowUtil.getName( node ) );
        }

        for( Compartment task : WorkflowUtil.getTasks( diagram ) )
        {
            for( ExpressionInfo declaration : WorkflowUtil.getBeforeCommandExpressions( task ) )
                remember( namesByScope.get( task ), declaration.getName() );
        }

        for( Set<String> names : namesByScope.values() )
            result.usedNames.addAll( names );

        // Definitions are globally visible in a Nextflow script.
        for( Compartment definition : definitions )
        {
            String name = definitionName( definition );
            if( isReserved( name ) && !result.definitions.containsKey( name ) )
                result.definitions.put( name, allocateName( name,
                        WorkflowUtil.isTask( definition ) ? "_task" : "_workflow", result.usedNames ) );
        }

        // Variables are local to their task/workflow. Include all original
        // identifiers and the generated callable names when checking collisions.
        for( Compartment definition : definitions )
            result.variables.put( definition, variableNames( namesByScope.get( definition ),
                    new HashSet<>( result.usedNames ) ) );

        // Local variables allocated above must also be avoided when subsequent
        // calls are assigned synthetic aliases.
        for( Map<String, String> names : result.variables.values() )
            result.usedNames.addAll( names.values() );

        plans.put( diagram, result );
        return result;
    }

    private record CallNames(String original, String generated, String originalResult, String generatedResult,
            Map<String, String> ports)
    {
        String port(String originalPort)
        {
            return ports.getOrDefault( originalPort, originalPort );
        }
    }

    private Compartment findCallee(Compartment call)
    {
        if( isImported( call ) && allDiagrams != null
                && allDiagrams.get( WorkflowUtil.getDiagramRef( call ) ) == null )
            return null;
        return WorkflowUtil.findCallee( call, allDiagrams );
    }

    private Map<Compartment, CallNames> prepareCalls(Diagram diagram, NamePlan local)
    {
        Map<Compartment, CallNames> result = new IdentityHashMap<>();
        for( Compartment call : WorkflowUtil.getAllCalls( diagram ) )
        {
            String oldName = WorkflowUtil.getCallName( call );
            String ref = WorkflowUtil.getTaskRef( call );
            String oldResult = WorkflowUtil.getResultName( call );
            String alias = WorkflowUtil.getAlias( call );

            Compartment callee = findCallee( call );
            NamePlan calleePlan = callee == null ? null
                    : plan( callee instanceof Diagram ? (Diagram)callee : Diagram.getDiagram( callee ) );

            if( calleePlan == null && isImported( call ) && isReserved( ref ) )
                throw new IllegalStateException( "Cannot resolve reserved imported name: " + ref );

            String targetName = calleePlan == null ? ref : calleePlan.callable( ref );
            boolean hasAlias = alias != null && !alias.isEmpty();
            String newName = hasAlias ? alias : targetName;

            if( isReserved( newName ) && ( hasAlias || isImported( call ) ) )
            {
                newName = allocateName( newName, "_task", local.usedNames );
                WorkflowUtil.setAlias( call, newName );
            }

            // A renamed export may have a different name than the one
            // imported in WDL. Avoid colliding with another local symbol.
            if( isImported( call ) && !hasAlias && !Objects.equals( oldName, targetName ) )
            {
                if( local.usedNames.contains( targetName ) )
                {
                    newName = allocateName( ref, "_task", local.usedNames );
                    WorkflowUtil.setAlias( call, newName );
                }
                else
                    local.usedNames.add( targetName );
            }

            if( !Objects.equals( oldName, newName ) )
            {
                setAttribute( call, ORIGINAL_CALL, oldName );
                setAttribute( call, CALL_NAME, newName );
            }

            if( isImported( call ) && !Objects.equals( ref, targetName ) )
                setAttribute( call, IMPORT_NAME, targetName );

            String newResult = oldResult;
            if( oldResult != null && oldResult.equals( oldName ) && !oldResult.equals( newName ) )
            {
                newResult = newName;
                WorkflowUtil.setResultName( call, newResult );
            }

            Map<String, String> ports = calleePlan == null ? Map.of() : calleePlan.variables( callee );
            result.put( call, new CallNames( oldName, newName, oldResult, newResult, ports ) );
        }
        return result;
    }

    /**
     * Rewrite declarations and expressions only on the converted diagram.
     * The actual diagram element names, task references and imports remain
     * available for resolving callees and navigating existing graph edges.
     */
    public void process(Diagram diagram)
    {
        NamePlan local = plan( diagram );
        List<Node> nodes = diagram.recursiveStream().select( Node.class ).without( diagram ).toList();
        Map<Compartment, CallNames> calls = prepareCalls( diagram, local );

        // Build expression-replacement maps before altering any port names.
        // Source edges identify the precise call output within its scope.
        Map<Node, Map<String, String>> references = new IdentityHashMap<>();
        Map<Node, String> renamed = new IdentityHashMap<>();

        for( Node node : nodes )
        {
            Compartment scope = scopeOf( node );
            Map<String, String> names = local.variables( scope );
            CallNames call = calls.get( node.getCompartment() );
            // A call output carries its callee output expression, not a
            // caller-scope declaration (OutputWrapperProcessor uses it).
            boolean callOutput = call != null && WorkflowUtil.isOutput( node );
            Map<String, String> replacements = new HashMap<>( callOutput ? call.ports() : names );

            if( !callOutput && scope != null && !WorkflowUtil.isTask( scope ) )
            {
                for( Node source : WorkflowUtil.getSources( node ) )
                {
                    if( source == null || !WorkflowUtil.isOutput( source ) )
                        continue;

                    CallNames sourceCall = calls.get( source.getCompartment() );
                    if( sourceCall == null )
                        continue;

                    String oldPort = WorkflowUtil.getName( source );
                    if( oldPort == null )
                        continue;
                    String newPort = sourceCall.port( oldPort );
                    addReferences( replacements, sourceCall.original(), sourceCall.generated(), oldPort, newPort );
                    if( sourceCall.originalResult() != null && sourceCall.generatedResult() != null )
                        addReferences( replacements, sourceCall.originalResult(), sourceCall.generatedResult(), oldPort, newPort );
                }
            }

            if( !replacements.isEmpty() )
                references.put( node, replacements );

            String old = WorkflowUtil.getName( node );
            String updated = old;

            if( old != null && call != null && ( WorkflowUtil.isInput( node ) || WorkflowUtil.isOutput( node ) ) )
                updated = call.port( old );
            else if( old != null && isDeclaration( node ) )
                updated = names.getOrDefault( old, old );

            if( !Objects.equals( old, updated ) )
                renamed.put( node, updated );
        }

        for( Node node : nodes )
        {
            Map<String, String> names = references.getOrDefault( node, Map.of() );
            CallNames call = calls.get( node.getCompartment() );
            Map<String, String> defaultNames = call != null && WorkflowUtil.isInput( node ) ? call.ports() : names;
            renameNode( node, renamed.get( node ), names, defaultNames );
        }

        for( Compartment task : WorkflowUtil.getTasks( diagram ) )
            renameTaskBody( task, local.variables( task ) );

        List<Compartment> definitions = new ArrayList<>();
        definitions.addAll( WorkflowUtil.getTasks( diagram ) );
        definitions.addAll( WorkflowUtil.getWorkflows( diagram ) );
        definitions.add( diagram );
        for( Compartment definition : definitions )
        {
            String original = definitionName( definition );
            String generated = local.callable( original );
            if( !original.equals( generated ) )
            {
                setAttribute( definition, CALLABLE_SOURCE, original );
                setAttribute( definition, CALLABLE_NAME, generated );
            }
        }
    }

    private static void addReferences(Map<String, String> replacements, String oldCall, String newCall,
            String oldPort, String newPort)
    {
        if( oldCall == null || newCall == null || oldPort == null || newPort == null )
            return;
        if( oldCall.equals( newCall ) && oldPort.equals( newPort ) && !replacements.containsKey( oldCall ) )
            return;

        replacements.put( oldCall + "." + oldPort, newCall + "." + newPort );
        replacements.put( oldCall + ".out." + oldPort, newCall + ".out." + newPort );
    }

    private static String replace(String expression, Map<String, String> names)
    {
        if( expression == null || expression.isBlank() || names.isEmpty() )
            return expression;

        // Do not reparse unrelated expressions. The first segment also
        // matches references written with whitespace around dots.
        for( String reference : names.keySet() )
        {
            int dot = reference.indexOf( '.' );
            String root = dot < 0 ? reference : reference.substring( 0, dot );
            if( expression.contains( root ) )
                return VariableRenamer.replaceReferences( expression, names );
        }
        return expression;
    }

    private static void renameNode(Node node, String newName, Map<String, String> names,
            Map<String, String> defaultNames)
    {
        if( newName == null && names.isEmpty() && defaultNames.isEmpty() )
            return;

        if( newName != null )
        {
            setAttribute( node, ORIGINAL_NAME, WorkflowUtil.getName( node ) );
            WorkflowUtil.setName( node, newName );
        }

        ExpressionInfo original = WorkflowUtil.getExpressionInfo( node );
        if( original != null )
        {
            String expression = replace( original.getExpression(), names );
            if( newName != null || !Objects.equals( original.getExpression(), expression ) )
            {
                ExpressionInfo copy = original.clone();
                if( newName != null )
                    copy.setName( newName );
                copy.setExpression( expression );
                WorkflowUtil.setExpressionInfo( node, copy );
            }
        }

        String oldDefault = WorkflowUtil.getDefaultValue( node );
        String newDefault = replace( oldDefault, defaultNames );
        if( !Objects.equals( oldDefault, newDefault ) )
            WorkflowUtil.setDefaultValue( node, newDefault );

        if( names.isEmpty() )
            return;

        String[] args = WorkflowUtil.getArguments( node );
        if( args != null )
        {
            boolean changed = false;
            Set<String> updated = new LinkedHashSet<>();
            for( String argument : args )
            {
                String replacement = replace( argument, names );
                changed |= !Objects.equals( argument, replacement );
                updated.add( replacement );
            }
            if( changed )
                WorkflowUtil.setArguments( node, updated );
        }
    }

    private static Map<String, String> renameProperties(Map<String, String> values, Map<String, String> names)
    {
        if( values == null )
            return null;
        Map<String, String> result = new HashMap<>();
        values.forEach( (key, value) -> result.put( key, replace( value, names ) ) );
        return result;
    }

    private static void renameTaskBody(Compartment task, Map<String, String> names)
    {
        if( names.isEmpty() )
            return;

        ExpressionInfo[] original = WorkflowUtil.getBeforeCommandExpressions( task );
        ExpressionInfo[] updated = new ExpressionInfo[original.length];
        for( int i = 0; i < original.length; i++ )
        {
            ExpressionInfo copy = original[i].clone();
            String name = copy.getName();
            copy.setName( names.getOrDefault( name, name ) );
            copy.setExpression( replace( copy.getExpression(), names ) );
            updated[i] = copy;
        }
        if( updated.length > 0 )
            WorkflowUtil.setBeforeCommand( task, updated );

        Map<String, String> runtime = renameProperties( WorkflowUtil.getRuntime( task ), names );
        if( runtime != null )
            WorkflowUtil.setRuntime( task, runtime );

        Map<String, String> requirements = renameProperties( WorkflowUtil.getRequirements( task ), names );
        if( requirements != null )
            WorkflowUtil.setRequirements( task, requirements );

        Map<String, String> hints = renameProperties( WorkflowUtil.getHints( task ), names );
        if( hints != null )
            WorkflowUtil.setHints( task, hints );

        String command = WorkflowUtil.getCommand( task );
        if( command != null )
            WorkflowUtil.setCommand( task, NextFlowPreprocessor.renameCommandReferences( task, command, names ) );
    }
}
