package biouml.plugins.wdl.nextflow;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.ClassCodeExpressionTransformer;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.ListExpression;
import org.codehaus.groovy.ast.expr.MapEntryExpression;
import org.codehaus.groovy.ast.expr.MapExpression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.TernaryExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.SourceUnit;

import com.developmentontheedge.application.ApplicationUtils;

import biouml.model.Diagram;
import biouml.plugins.wdl.WDLGenerator;
import biouml.plugins.wdl.diagram.WDLImporter;
import biouml.plugins.wdl.model.CallInfo;
import biouml.plugins.wdl.model.CommandInfo;
import biouml.plugins.wdl.model.ConditionalInfo;
import biouml.plugins.wdl.model.ExecutableInfo;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.model.InputInfo;
import biouml.plugins.wdl.model.ScatterInfo;
import biouml.plugins.wdl.model.ScriptInfo;
import biouml.plugins.wdl.model.TaskInfo;
import biouml.plugins.wdl.model.WorkflowInfo;
import biouml.plugins.wdl.nextflow.ast.ArgumentsCollector;
import biouml.plugins.wdl.nextflow.ast.NextFlowFormatter;
import biouml.plugins.wdl.nextflow.ast.NextflowASTUtil;

/**
 * Unwraps BioUML-generated Nextflow helper constructs during import.
 * Activated only when the script includes biouml_function.nf.
 */
public class NextflowUnwrapper
{
    private static final String BIOUML_FUNCTIONS_FILE = "biouml_function.nf";

    private static final Set<String> TRANSPARENT_WRAPPERS = Set.of( "noNull", "orNull", "toChannel" );
    private static final Set<String> CONTEXT_ADD_METHODS = Set.of( "addValue", "addValues", "addConditionalValue", "addConditionalValues" );

    private static final Map<String, String> FUNCTION_RENAMES = Map.ofEntries( Map.entry( "read_int_wdl", "read_int" ),
            Map.entry( "read_float_wdl", "read_float" ), Map.entry( "read_string_wdl", "read_string" ),
            Map.entry( "read_boolean_wdl", "read_boolean" ), Map.entry( "read_lines_wdl", "read_lines" ),
            Map.entry( "read_tsv_wdl", "read_tsv" ), Map.entry( "read_json_wdl", "read_json" ), Map.entry( "read_map_wdl", "read_map" ),
            Map.entry( "read_objects_wdl", "read_objects" ) );

    private static final Map<String, String> FUNCTION_RETURN_TYPES = Map.ofEntries( Map.entry( "read_int", "Int" ),
            Map.entry( "read_float", "Float" ), Map.entry( "read_string", "String" ), Map.entry( "read_boolean", "Boolean" ),
            Map.entry( "read_lines", "Array[String]" ), Map.entry( "read_tsv", "Array[Array[String]]" ) );

    private static final Pattern STDOUT_REDIRECT_PATTERN = Pattern.compile( "^\\s*\\{\\s*(.*)\\s*\\}\\s*>\\s*stdout\\.txt\\s*$",
            Pattern.DOTALL );

    private final NextFlowImporter importer;
    private boolean bioUmlScript = false;
    private String entryWorkflowName = null;
    private final Set<String> importedFunctions = new HashSet<>();
    private final Set<String> knownCallables = new HashSet<>();
    private final Set<String> knownWorkflows = new HashSet<>();
    private final Map<String, String> outputTypes = new HashMap<>();
    private final Map<String, String> paramDefaults = new LinkedHashMap<>();
    private final Map<String, List<PendingScatter>> pendingScatters = new HashMap<>();
    private final Map<String, Map<String, String>> pendingOutputExprs = new HashMap<>();
    private final List<PendingOutputWrapper> pendingOutputWrappers = new ArrayList<>();

    private final NextFlowFormatter formatter = new NextFlowFormatter();

    private static class PendingScatter
    {
        String contextVar;
        String arrayExpr;
        String variable;
        final List<PendingCall> calls = new ArrayList<>();
    }

    private static class PendingCondition
    {
        String expr;
        Expression exprNode;
    }

    private static class PendingInput
    {
        String expr;
        Expression exprNode;
    }

    private static class PendingCall
    {
        String taskName;
        String resultName;
        PendingCondition condition;
        final List<PendingInput> inputs = new ArrayList<>();
    }

    private static class PendingOutputWrapper
    {
        String taskName;
        String outputName;
        String paramName;
        Expression expr;
    }

    public NextflowUnwrapper(NextFlowImporter importer)
    {
        this.importer = importer;
    }

    public boolean isBioUmlScript()
    {
        return bioUmlScript;
    }

    public String getEntryWorkflowName()
    {
        return entryWorkflowName;
    }

    public boolean unwrapAst(List<ASTNode> nodes)
    {
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                removeBioUmlIncludes( (BlockStatement)node );
            }
        }
        if( !bioUmlScript )
            return false;

        collectKnownCallables( nodes );
        promoteEntryWorkflow( nodes );

        for( ASTNode node : nodes )
        {
            if( ! ( node instanceof BlockStatement ) )
                continue;

            for( Statement stmt : ( (BlockStatement)node ).getStatements() )
            {
                if( ! ( stmt instanceof ExpressionStatement ) )
                    continue;

                Expression expr = ( (ExpressionStatement)stmt ).getExpression();
                if( ! ( expr instanceof MethodCallExpression ) )
                    continue;

                MethodCallExpression call = (MethodCallExpression)expr;
                String methodName = NextflowASTUtil.getMethodName( call );
                if( "process".equals( methodName ) )
                {
                    unwrapProcess( call );
                }
                else if( "workflow".equals( methodName ) )
                {
                    unwrapWorkflow( call );
                }
            }
        }
        return true;
    }

    public void unwrapModel(ScriptInfo scriptInfo)
    {
        if( !bioUmlScript )
            return;

        for( String taskName : scriptInfo.getTaskNames() )
        {
            unwrapTaskModel( scriptInfo.getTask( taskName ) );
        }
        applyOutputWrappers( scriptInfo );
        applyPendingScatters( scriptInfo );
        applyOutputExpressions( scriptInfo );
        applyOutputTypes( scriptInfo );
        applyParamDefaults( scriptInfo );
    }

    private void collectKnownCallables(List<ASTNode> nodes)
    {
        for( ASTNode node : nodes )
        {
            if( ! ( node instanceof BlockStatement ) )
                continue;

            for( Statement stmt : ( (BlockStatement)node ).getStatements() )
            {
                if( ! ( stmt instanceof ExpressionStatement ) )
                    continue;

                Expression expr = ( (ExpressionStatement)stmt ).getExpression();
                if( ! ( expr instanceof MethodCallExpression ) )
                    continue;

                MethodCallExpression call = (MethodCallExpression)expr;
                String methodName = NextflowASTUtil.getMethodName( call );
                if( "process".equals( methodName ) || "workflow".equals( methodName ) )
                {
                    String name = getBlockName( call );
                    if( !name.isEmpty() )
                    {
                        knownCallables.add( name );
                        if( "workflow".equals( methodName ) )
                            knownWorkflows.add( name );
                    }
                }
            }
        }
    }

    private void promoteEntryWorkflow(List<ASTNode> nodes)
    {
        for( ASTNode node : nodes )
        {
            if( ! ( node instanceof BlockStatement ) )
                continue;

            BlockStatement block = (BlockStatement)node;
            List<Statement> statements = block.getStatements();
            Statement entryStmt = null;
            String candidateName = null;

            for( Statement stmt : statements )
            {
                if( ! ( stmt instanceof ExpressionStatement ) )
                    continue;
                Expression expr = ( (ExpressionStatement)stmt ).getExpression();
                if( ! ( expr instanceof MethodCallExpression ) )
                    continue;

                MethodCallExpression call = (MethodCallExpression)expr;
                if( !"workflow".equals( NextflowASTUtil.getMethodName( call ) ) || !getBlockName( call ).isEmpty() )
                    continue;

                String singleWf = findSingleWorkflowCall( call );
                if( singleWf != null )
                {
                    entryStmt = stmt;
                    candidateName = singleWf;
                    break;
                }
            }

            if( entryStmt == null )
                continue;

            MethodCallExpression entryCall = (MethodCallExpression) ( (ExpressionStatement)entryStmt ).getExpression();
            List<Statement> entryBody = getBlockStatements( entryCall );
            if( entryBody != null )
            {
                for( Statement s : entryBody )
                {
                    if( isSaveOutputsStatement( s ) )
                        extractSaveOutputs( (MethodCallExpression) ( (ExpressionStatement)s ).getExpression() );
                }
            }

            entryWorkflowName = candidateName;
            statements.remove( entryStmt );
            removeAndCollectParamDefaults( block );
            break;
        }
    }

    private String findSingleWorkflowCall(MethodCallExpression anonWorkflow)
    {
        List<Statement> body = getBlockStatements( anonWorkflow );
        if( body == null )
            return null;

        String calledWorkflow = null;
        for( Statement stmt : body )
        {
            if( isSaveOutputsStatement( stmt ) )
                continue;

            if( ! ( stmt instanceof ExpressionStatement ) )
                return null;
            Expression expr = ( (ExpressionStatement)stmt ).getExpression();
            if( ! ( expr instanceof MethodCallExpression ) )
                return null;

            MethodCallExpression call = (MethodCallExpression)expr;
            String name = NextflowASTUtil.getMethodName( call );
            if( !NextFlowImporter.isThis( call.getObjectExpression() ) || name == null || !knownWorkflows.contains( name ) )
                return null;

            if( calledWorkflow != null )
                return null;
            calledWorkflow = name;
        }
        return calledWorkflow;
    }

    private void removeAndCollectParamDefaults(BlockStatement block)
    {
        List<Statement> kept = new ArrayList<>();
        for( Statement stmt : block.getStatements() )
        {
            if( stmt instanceof ExpressionStatement )
            {
                Expression expr = ( (ExpressionStatement)stmt ).getExpression();
                if( expr instanceof BinaryExpression && "=".equals( ( (BinaryExpression)expr ).getOperation().getText() )
                        && ( (BinaryExpression)expr ).getLeftExpression() instanceof PropertyExpression )
                {
                    PropertyExpression prop = (PropertyExpression) ( (BinaryExpression)expr ).getLeftExpression();
                    if( prop.getObjectExpression() instanceof VariableExpression
                            && "params".equals( ( (VariableExpression)prop.getObjectExpression() ).getName() ) )
                    {
                        String paramName = getStringConstant( prop.getProperty() );
                        if( paramName != null )
                        {
                            Expression rhs = ( (BinaryExpression)expr ).getRightExpression();
                            paramDefaults.put( paramName, formatter.format( rhs ) );
                            continue;
                        }
                    }
                }
            }
            kept.add( stmt );
        }
        block.getStatements().clear();
        block.getStatements().addAll( kept );
    }

    private void removeBioUmlIncludes(BlockStatement block)
    {
        List<Statement> statements = block.getStatements();
        List<Statement> kept = new ArrayList<>();
        for( Statement stmt : statements )
        {
            if( isBioUmlInclude( stmt ) )
            {
                bioUmlScript = true;
                collectIncludedFunctions( stmt );
            }
            else
            {
                kept.add( stmt );
            }
        }
        if( bioUmlScript )
        {
            statements.clear();
            statements.addAll( kept );
        }
    }

    private boolean isBioUmlInclude(Statement stmt)
    {
        if( ! ( stmt instanceof ExpressionStatement ) )
            return false;
        Expression expr = ( (ExpressionStatement)stmt ).getExpression();
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;

        MethodCallExpression fromCall = (MethodCallExpression)expr;
        if( !"from".equals( NextflowASTUtil.getMethodName( fromCall ) ) )
            return false;

        Expression args = fromCall.getArguments();
        if( args instanceof ArgumentListExpression )
        {
            List<Expression> exprs = ( (ArgumentListExpression)args ).getExpressions();
            if( !exprs.isEmpty() )
            {
                String source = getStringConstant( exprs.get( 0 ) );
                return source != null && source.endsWith( BIOUML_FUNCTIONS_FILE );
            }
        }
        return false;
    }

    private void collectIncludedFunctions(Statement stmt)
    {
        MethodCallExpression fromCall = (MethodCallExpression) ( (ExpressionStatement)stmt ).getExpression();
        Expression obj = fromCall.getObjectExpression();
        if( ! ( obj instanceof MethodCallExpression ) )
            return;

        List<Statement> included = getBlockStatements( (MethodCallExpression)obj );
        if( included == null )
            return;

        for( Statement inner : included )
        {
            if( inner instanceof ExpressionStatement && ( (ExpressionStatement)inner ).getExpression() instanceof VariableExpression )
            {
                importedFunctions.add( ( (VariableExpression) ( (ExpressionStatement)inner ).getExpression() ).getName() );
            }
        }
    }

    private void unwrapProcess(MethodCallExpression processCall)
    {
        List<Statement> statements = getBlockStatements( processCall );
        if( statements == null )
            return;

        statements.removeIf( this::isFairDirective );
    }

    private boolean isFairDirective(Statement stmt)
    {
        if( ! ( stmt instanceof ExpressionStatement ) )
            return false;
        if( stmt.getStatementLabels() != null && !stmt.getStatementLabels().isEmpty() )
            return false;
        Expression expr = ( (ExpressionStatement)stmt ).getExpression();
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;

        MethodCallExpression call = (MethodCallExpression)expr;
        return NextFlowImporter.isThis( call.getObjectExpression() ) && "fair".equals( NextflowASTUtil.getMethodName( call ) );
    }

    private void unwrapWorkflow(MethodCallExpression workflowCall)
    {
        String wfName = getBlockName( workflowCall );
        List<Statement> statements = getBlockStatements( workflowCall );
        if( statements == null )
            return;

        List<Statement> kept = new ArrayList<>();
        ExpressionUnwrapper transformer = new ExpressionUnwrapper();
        for( Statement stmt : statements )
        {
            if( isSaveOutputsStatement( stmt ) )
            {
                extractSaveOutputs( (MethodCallExpression) ( (ExpressionStatement)stmt ).getExpression() );
                continue;
            }
            if( stmt instanceof ExpressionStatement )
            {
                ExpressionStatement exprStmt = (ExpressionStatement)stmt;
                exprStmt.setExpression( transformer.transform( exprStmt.getExpression() ) );
            }
            kept.add( stmt );
        }

        List<Statement> afterScatter = unwrapScatterStatements( wfName, kept );
        statements.clear();
        statements.addAll( afterScatter );
    }

    private List<Statement> unwrapScatterStatements(String wfName, List<Statement> statements)
    {
        List<Statement> result = new ArrayList<>();
        PendingScatter active = null;
        Map<String, PendingCondition> condContexts = new HashMap<>();
        Map<String, PendingInput> pendingInputs = new HashMap<>();
        Map<String, String> wrapperAliases = new HashMap<>();
        Map<String, String> paramAliases = new HashMap<>();

        for( Statement stmt : statements )
        {
            if( ! ( stmt instanceof ExpressionStatement ) )
            {
                result.add( stmt );
                continue;
            }

            Expression expr = ( (ExpressionStatement)stmt ).getExpression();

            if( expr instanceof BinaryExpression && "=".equals( ( (BinaryExpression)expr ).getOperation().getText() )
                    && ( (BinaryExpression)expr ).getLeftExpression() instanceof VariableExpression )
            {
                BinaryExpression bin = (BinaryExpression)expr;
                String lhs = ( (VariableExpression)bin.getLeftExpression() ).getName();
                Expression rhs = bin.getRightExpression();

                // context = createScatter(array)
                if( isBareCall( rhs, "createScatter" ) )
                {
                    List<Expression> args = getCallArgs( (MethodCallExpression)rhs );
                    if( args.size() == 1 )
                    {
                        active = new PendingScatter();
                        active.contextVar = lhs;
                        active.arrayExpr = formatter.format( args.get( 0 ) );
                        pendingScatters.computeIfAbsent( wfName, k -> new ArrayList<>() ).add( active );
                        continue;
                    }
                }

                if( active != null )
                {
                    // Echo_context = condition(context) { x_v -> x_v > 1 }
                    if( isBareCall( rhs, "condition" ) )
                    {
                        List<Expression> args = getCallArgs( (MethodCallExpression)rhs );
                        if( args.size() == 2 && args.get( 1 ) instanceof ClosureExpression )
                        {
                            ClosureExpression closure = (ClosureExpression)args.get( 1 );
                            setScatterVariableIfUnset( active, closure );
                            Expression body = getSingleClosureExpression( closure );
                            if( body != null )
                            {
                                Expression unwrapped = renameClosureParams( body, paramAliases );
                                PendingCondition cond = new PendingCondition();
                                cond.expr = formatter.format( unwrapped );
                                cond.exprNode = unwrapped;
                                condContexts.put( lhs, cond );
                                continue;
                            }
                        }
                    }

                    // Echo_input_n = calcInScatter(Echo_context) { x_v -> x_v }
                    // Echo_result_wrapped = calcInScatter(context) { x_v,Echo_result_wrapped_v -> Echo_result_wrapped_v }
                    if( isBareCall( rhs, "calcInScatter" ) )
                    {
                        List<Expression> args = getCallArgs( (MethodCallExpression)rhs );
                        if( args.size() == 2 && args.get( 1 ) instanceof ClosureExpression )
                        {
                            ClosureExpression closure = (ClosureExpression)args.get( 1 );
                            setScatterVariableIfUnset( active, closure );
                            String ctxArg = formatter.format( args.get( 0 ) );
                            Expression body = getSingleClosureExpression( closure );
                            if( body != null )
                            {
                                if( active.contextVar.equals( ctxArg ) && isPureParamPullOut( body, closure ) )
                                {
                                    continue;
                                }
                                Expression unwrapped = renameClosureParams( body, paramAliases );
                                PendingInput input = new PendingInput();
                                input.expr = formatter.format( unwrapped );
                                input.exprNode = unwrapped;
                                pendingInputs.put( lhs, input );
                                continue;
                            }
                        }
                    }

                    // Echo_result_wrapped_mapped = Echo.out.result.map { x1 -> (x1 != wdlNull()) ? (read_int(x1)) : wdlNull() }
                    if( rhs instanceof MethodCallExpression
                            && tryExtractOutputWrapper( lhs, (MethodCallExpression)rhs, wrapperAliases, paramAliases ) )
                    {
                        continue;
                    }

                    // context = addConditionalValue(context, ..., Echo_context)
                    if( lhs.equals( active.contextVar ) && isContextAddCall( rhs ) )
                    {
                        continue;
                    }
                }

                // Echo_result_wrapped_collected = Echo_result_wrapped.toList()
                if( isToListOnAlias( rhs, wrapperAliases ) )
                {
                    String receiver = ( (VariableExpression) ( (MethodCallExpression)rhs ).getObjectExpression() ).getName();
                    wrapperAliases.put( lhs, wrapperAliases.get( receiver ) );
                    continue;
                }

                // results = Echo_result_wrapped_collected
                if( rhs instanceof VariableExpression && wrapperAliases.containsKey( ( (VariableExpression)rhs ).getName() ) )
                {
                    String target = wrapperAliases.get( ( (VariableExpression)rhs ).getName() );
                    pendingOutputExprs.computeIfAbsent( wfName, k -> new LinkedHashMap<>() ).put( lhs, target );
                    continue;
                }

                // result = Echo( Echo_input_n )
                if( active != null && isKnownCallableCall( rhs ) )
                {
                    recordPendingCall( active, (MethodCallExpression)rhs, lhs, condContexts, pendingInputs );
                    continue;
                }
            }
            else if( active != null && isKnownCallableCall( expr ) )
            {
                // Echo( Echo_input_n )
                recordPendingCall( active, (MethodCallExpression)expr, null, condContexts, pendingInputs );
                continue;
            }

            result.add( stmt );
        }
        return result;
    }

    private void recordPendingCall(PendingScatter active, MethodCallExpression call, String resultName,
            Map<String, PendingCondition> condContexts, Map<String, PendingInput> pendingInputs)
    {
        String taskName = NextflowASTUtil.getMethodName( call );
        PendingCall pc = new PendingCall();
        pc.taskName = taskName;
        pc.resultName = resultName;
        pc.condition = condContexts.get( taskName + "_context" );

        for( Expression arg : getCallArgs( call ) )
        {
            if( arg instanceof VariableExpression )
            {
                String argName = ( (VariableExpression)arg ).getName();
                PendingInput pi = pendingInputs.get( argName );
                if( pi != null )
                {
                    pc.inputs.add( pi );
                    continue;
                }
            }
            PendingInput pi = new PendingInput();
            pi.expr = formatter.format( arg );
            pi.exprNode = arg;
            pc.inputs.add( pi );
        }
        active.calls.add( pc );
    }

    private boolean tryExtractOutputWrapper(String lhs, MethodCallExpression rhs, Map<String, String> wrapperAliases,
            Map<String, String> paramAliases)
    {
        if( !"map".equals( NextflowASTUtil.getMethodName( rhs ) ) )
            return false;
        Expression obj = rhs.getObjectExpression();
        if( ! ( obj instanceof PropertyExpression ) )
            return false;

        PropertyExpression outProp = (PropertyExpression)obj;
        if( ! ( outProp.getObjectExpression() instanceof PropertyExpression ) )
            return false;

        PropertyExpression callOutProp = (PropertyExpression)outProp.getObjectExpression();
        String callName = callOutProp.getObjectExpression() instanceof VariableExpression
                ? ( (VariableExpression)callOutProp.getObjectExpression() ).getName() : null;
        String outKeyword = getStringConstant( callOutProp.getProperty() );
        String outName = getStringConstant( outProp.getProperty() );
        if( callName == null || !"out".equals( outKeyword ) || outName == null )
            return false;

        List<Expression> args = getCallArgs( rhs );
        if( args.size() != 1 || ! ( args.get( 0 ) instanceof ClosureExpression ) )
            return false;

        ClosureExpression closure = (ClosureExpression)args.get( 0 );
        Parameter[] params = closure.getParameters();
        if( params == null || params.length != 1 )
            return false;

        Expression body = getSingleClosureExpression( closure );
        if( body == null )
            return false;

        // Unwrap: (x1 != wdlNull()) ? (expr) : wdlNull()
        Expression inner = body;
        if( body instanceof TernaryExpression )
        {
            TernaryExpression ternary = (TernaryExpression)body;
            if( isBareCall( ternary.getFalseExpression(), "wdlNull" ) )
                inner = ternary.getTrueExpression();
        }

        PendingOutputWrapper wrapper = new PendingOutputWrapper();
        wrapper.taskName = callName;
        wrapper.outputName = outName;
        wrapper.paramName = params[0].getName();
        wrapper.expr = inner;
        pendingOutputWrappers.add( wrapper );

        String baseName = lhs.endsWith( "_mapped" ) ? lhs.substring( 0, lhs.length() - "_mapped".length() ) : lhs;
        String qualified = callName + "." + outName;
        wrapperAliases.put( lhs, qualified );
        wrapperAliases.put( baseName, qualified );
        paramAliases.put( baseName + "_v", qualified );
        return true;
    }

    private void applyOutputWrappers(ScriptInfo scriptInfo)
    {
        for( PendingOutputWrapper wrapper : pendingOutputWrappers )
        {
            TaskInfo task = scriptInfo.getTask( wrapper.taskName );
            if( task == null )
                continue;

            // Skip identity wrapper (x1 -> x1)
            if( wrapper.expr instanceof VariableExpression && wrapper.paramName.equals( ( (VariableExpression)wrapper.expr ).getName() ) )
            {
                continue;
            }

            for( ExpressionInfo out : task.getOutputs() )
            {
                if( !wrapper.outputName.equals( out.getName() ) )
                    continue;

                String baseExpr = out.getExpression() != null ? out.getExpression() : "stdout()";
                Expression replaced = replaceParamWithExpr( wrapper.expr, wrapper.paramName, baseExpr );
                out.setExpression( formatter.format( replaced ) );
                if( replaced instanceof MethodCallExpression )
                {
                    String fn = NextflowASTUtil.getMethodName( (MethodCallExpression)replaced );
                    if( fn != null && FUNCTION_RETURN_TYPES.containsKey( fn ) )
                        out.setType( FUNCTION_RETURN_TYPES.get( fn ) );
                }
            }
        }
    }

    private void applyPendingScatters(ScriptInfo scriptInfo)
    {
        ArgumentsCollector collector = new ArgumentsCollector( importer );

        for( Map.Entry<String, List<PendingScatter>> entry : pendingScatters.entrySet() )
        {
            WorkflowInfo wf = findWorkflow( scriptInfo, entry.getKey() );
            if( wf == null )
                continue;

            for( PendingScatter ps : entry.getValue() )
            {
                ScatterInfo scatter = new ScatterInfo();
                scatter.setVariable( ps.variable != null ? ps.variable : "item" );

                ExpressionInfo existing = findExpressionByName( wf, ps.arrayExpr );
                if( existing != null )
                {
                    scatter.setExpression( existing );
                }
                else
                {
                    ExpressionInfo arrayInfo = new ExpressionInfo();
                    arrayInfo.setName( ps.arrayExpr );
                    arrayInfo.setExpression( ps.arrayExpr );
                    scatter.setExpression( arrayInfo );
                }

                Map<String, ConditionalInfo> conditionals = new LinkedHashMap<>();
                for( PendingCall pc : ps.calls )
                {
                    CallInfo call = buildCallInfo( scriptInfo, pc, collector );
                    if( pc.condition != null )
                    {
                        ConditionalInfo cond = conditionals.computeIfAbsent( pc.condition.expr, key -> {
                            ConditionalInfo ci = new ConditionalInfo();
                            ci.addCondition( key, collector.getArguments( pc.condition.exprNode ) );
                            return ci;
                        } );
                        cond.add( pc.condition.expr, call );
                    }
                    else
                    {
                        scatter.addObject( call );
                    }
                }
                for( ConditionalInfo ci : conditionals.values() )
                {
                    scatter.addObject( ci );
                }
                wf.addObject( scatter );
            }
        }
    }

    private CallInfo buildCallInfo(ScriptInfo scriptInfo, PendingCall pc, ArgumentsCollector collector)
    {
        CallInfo call = new CallInfo();
        call.setTaskName( pc.taskName );
        call.setResultName( pc.resultName );

        ExecutableInfo executable = scriptInfo.getTask( pc.taskName );
        if( executable == null )
            executable = findWorkflow( scriptInfo, pc.taskName );
        List<ExpressionInfo> formalInputs = executable != null ? executable.getInputs() : List.of();

        for( int i = 0; i < pc.inputs.size(); i++ )
        {
            PendingInput pi = pc.inputs.get( i );
            InputInfo input = new InputInfo();
            input.setName( i < formalInputs.size() ? formalInputs.get( i ).getName() : "in" + i );
            input.setExpression( pi.expr );
            input.setArguments( collector.getArguments( pi.exprNode ) );
            call.addInputInfo( input );
        }
        return call;
    }

    private void applyOutputExpressions(ScriptInfo scriptInfo)
    {
        for( Map.Entry<String, Map<String, String>> entry : pendingOutputExprs.entrySet() )
        {
            WorkflowInfo wf = findWorkflow( scriptInfo, entry.getKey() );
            if( wf == null )
                continue;

            for( ExpressionInfo out : wf.getOutputs() )
            {
                String expr = entry.getValue().get( out.getName() );
                if( expr != null )
                    out.setExpression( expr );
            }
        }
    }

    private void applyParamDefaults(ScriptInfo scriptInfo)
    {
        if( entryWorkflowName == null || paramDefaults.isEmpty() )
            return;

        WorkflowInfo wf = findWorkflow( scriptInfo, entryWorkflowName );
        if( wf == null )
            return;

        for( ExpressionInfo input : wf.getInputs() )
        {
            if( ( input.getExpression() == null || input.getExpression().isEmpty() ) && paramDefaults.containsKey( input.getName() ) )
            {
                input.setExpression( paramDefaults.get( input.getName() ) );
            }
        }
    }

    private boolean isSaveOutputsStatement(Statement stmt)
    {
        if( ! ( stmt instanceof ExpressionStatement ) )
            return false;
        return isBareCall( ( (ExpressionStatement)stmt ).getExpression(), "saveOutputs" );
    }

    private void extractSaveOutputs(MethodCallExpression saveOutputsCall)
    {
        List<Expression> exprs = getCallArgs( saveOutputsCall );
        if( exprs.isEmpty() || ! ( exprs.get( 0 ) instanceof ListExpression ) )
            return;

        for( Expression item : ( (ListExpression)exprs.get( 0 ) ).getExpressions() )
        {
            if( ! ( item instanceof MapExpression ) )
                continue;

            String name = null;
            String type = null;
            for( MapEntryExpression entry : ( (MapExpression)item ).getMapEntryExpressions() )
            {
                String key = getStringConstant( entry.getKeyExpression() );
                if( "name".equals( key ) )
                    name = getStringConstant( entry.getValueExpression() );
                else if( "type".equals( key ) )
                    type = getStringConstant( entry.getValueExpression() );
            }
            if( name != null && type != null )
            {
                outputTypes.put( name, type );
            }
        }
    }

    private void unwrapTaskModel(TaskInfo task)
    {
        if( task == null )
            return;

        CommandInfo command = task.getCommand();
        if( command == null || command.getScript() == null )
            return;

        Matcher matcher = STDOUT_REDIRECT_PATTERN.matcher( command.getScript() );
        if( !matcher.matches() )
            return;

        boolean hasStdoutOutput = false;
        for( ExpressionInfo output : task.getOutputs() )
        {
            if( "path".equals( output.getType() ) && isStdoutPath( output.getExpression() ) )
            {
                output.setExpression( "stdout()" );
                output.setType( "File" );
                hasStdoutOutput = true;
            }
        }

        if( hasStdoutOutput )
        {
            command.setScript( matcher.group( 1 ).trim() );
        }
    }

    private void applyOutputTypes(ScriptInfo scriptInfo)
    {
        for( Map.Entry<String, String> entry : outputTypes.entrySet() )
        {
            String fullName = entry.getKey();
            String type = entry.getValue();
            int dot = fullName.indexOf( '.' );

            WorkflowInfo wf;
            String outName;
            if( dot > 0 )
            {
                wf = findWorkflow( scriptInfo, fullName.substring( 0, dot ) );
                outName = fullName.substring( dot + 1 );
            }
            else
            {
                wf = scriptInfo.getMainWorkflow();
                outName = fullName;
            }
            if( wf == null )
                continue;

            for( ExpressionInfo output : wf.getOutputs() )
            {
                if( outName.equals( output.getName() ) )
                {
                    output.setType( type );
                }
            }
        }
    }

    private static WorkflowInfo findWorkflow(ScriptInfo scriptInfo, String wfName)
    {
        if( wfName == null || wfName.isEmpty() )
            return scriptInfo.getMainWorkflow();
        WorkflowInfo main = scriptInfo.getMainWorkflow();
        if( main != null && wfName.equals( main.getName() ) )
            return main;
        return scriptInfo.getWorkflow( wfName );
    }

    private static ExpressionInfo findExpressionByName(WorkflowInfo wf, String name)
    {
        for( Object obj : wf.getSteps().getObjects() )
        {
            if( obj instanceof ExpressionInfo && name.equals( ( (ExpressionInfo)obj ).getName() ) )
                return (ExpressionInfo)obj;
        }
        return null;
    }

    private static void setScatterVariableIfUnset(PendingScatter scatter, ClosureExpression closure)
    {
        if( scatter.variable != null )
            return;
        Parameter[] params = closure.getParameters();
        if( params != null && params.length > 0 )
        {
            scatter.variable = stripContextSuffix( params[0].getName() );
        }
    }

    private static String stripContextSuffix(String paramName)
    {
        return paramName.endsWith( "_v" ) ? paramName.substring( 0, paramName.length() - 2 ) : paramName;
    }

    private static boolean isPureParamPullOut(Expression body, ClosureExpression closure)
    {
        if( ! ( body instanceof VariableExpression ) || closure.getParameters() == null )
            return false;
        String name = ( (VariableExpression)body ).getName();
        for( Parameter p : closure.getParameters() )
        {
            if( name.equals( p.getName() ) )
                return true;
        }
        return false;
    }

    private static boolean isContextAddCall(Expression expr)
    {
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;
        MethodCallExpression call = (MethodCallExpression)expr;
        if( !NextFlowImporter.isThis( call.getObjectExpression() ) )
            return false;
        String name = NextflowASTUtil.getMethodName( call );
        return name != null && CONTEXT_ADD_METHODS.contains( name );
    }

    private static boolean isToListOnAlias(Expression expr, Map<String, String> wrapperAliases)
    {
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;
        MethodCallExpression call = (MethodCallExpression)expr;
        if( !"toList".equals( NextflowASTUtil.getMethodName( call ) ) )
            return false;
        if( ! ( call.getObjectExpression() instanceof VariableExpression ) )
            return false;
        String receiver = ( (VariableExpression)call.getObjectExpression() ).getName();
        return wrapperAliases.containsKey( receiver ) && getCallArgs( call ).isEmpty();
    }

    private boolean isKnownCallableCall(Expression expr)
    {
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;
        MethodCallExpression call = (MethodCallExpression)expr;
        if( !NextFlowImporter.isThis( call.getObjectExpression() ) )
            return false;
        String name = NextflowASTUtil.getMethodName( call );
        return name != null && knownCallables.contains( name );
    }

    private static boolean isBareCall(Expression expr, String name)
    {
        if( ! ( expr instanceof MethodCallExpression ) )
            return false;
        MethodCallExpression call = (MethodCallExpression)expr;
        return NextFlowImporter.isThis( call.getObjectExpression() ) && name.equals( NextflowASTUtil.getMethodName( call ) );
    }

    private static List<Expression> getCallArgs(MethodCallExpression call)
    {
        if( call.getArguments() instanceof ArgumentListExpression )
            return ( (ArgumentListExpression)call.getArguments() ).getExpressions();
        return List.of();
    }

    private static Expression getSingleClosureExpression(ClosureExpression closure)
    {
        if( closure.getCode() instanceof BlockStatement )
        {
            List<Statement> stmts = ( (BlockStatement)closure.getCode() ).getStatements();
            if( stmts.size() == 1 && stmts.get( 0 ) instanceof ExpressionStatement )
                return ( (ExpressionStatement)stmts.get( 0 ) ).getExpression();
        }
        return null;
    }

    private static Expression renameClosureParams(Expression expr, Map<String, String> paramAliases)
    {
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
                    if( paramAliases.containsKey( name ) )
                        return new VariableExpression( paramAliases.get( name ) );
                    if( name.endsWith( "_v" ) )
                        return new VariableExpression( stripContextSuffix( name ) );
                }
                return super.transform( exp );
            }
        };
        return transformer.transform( expr );
    }

    private static Expression replaceParamWithExpr(Expression expr, String paramName, String replacement)
    {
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
                if( exp instanceof VariableExpression && paramName.equals( ( (VariableExpression)exp ).getName() ) )
                    return new VariableExpression( replacement );
                return super.transform( exp );
            }
        };
        return transformer.transform( expr );
    }

    private static boolean isStdoutPath(String expr)
    {
        if( expr == null )
            return false;
        String trimmed = expr.trim();
        return "stdout.txt".equals( trimmed ) || "'stdout.txt'".equals( trimmed ) || "\"stdout.txt\"".equals( trimmed );
    }

    private static String getStringConstant(Expression expr)
    {
        if( expr instanceof ConstantExpression && ( (ConstantExpression)expr ).getValue() != null )
            return ( (ConstantExpression)expr ).getValue().toString();
        return null;
    }

    private static String getBlockName(MethodCallExpression blockCall)
    {
        List<Expression> expressions = getCallArgs( blockCall );
        if( !expressions.isEmpty() && expressions.get( 0 ) instanceof MethodCallExpression )
        {
            String name = NextflowASTUtil.getMethodName( (MethodCallExpression)expressions.get( 0 ) );
            return name != null ? name : "";
        }
        return "";
    }

    private static List<Statement> getBlockStatements(MethodCallExpression blockCall)
    {
        Expression arguments = blockCall.getArguments();
        if( ! ( arguments instanceof ArgumentListExpression ) )
            return null;

        List<Expression> expressions = ( (ArgumentListExpression)arguments ).getExpressions();
        if( expressions.isEmpty() )
            return null;

        Expression first = expressions.get( 0 );
        if( first instanceof ClosureExpression )
        {
            Statement code = ( (ClosureExpression)first ).getCode();
            if( code instanceof BlockStatement )
                return ( (BlockStatement)code ).getStatements();
        }
        else if( first instanceof MethodCallExpression )
        {
            return getBlockStatements( (MethodCallExpression)first );
        }
        return null;
    }

    private final class ExpressionUnwrapper extends ClassCodeExpressionTransformer
    {
        @Override
        protected SourceUnit getSourceUnit()
        {
            return null;
        }

        @Override
        public Expression transform(Expression exp)
        {
            if( exp instanceof ClosureExpression )
            {
                ClosureExpression closure = (ClosureExpression)exp;
                visitClosureExpression( closure );
                return closure;
            }
            if( exp instanceof MethodCallExpression )
            {
                MethodCallExpression call = (MethodCallExpression)exp;
                if( NextFlowImporter.isThis( call.getObjectExpression() ) )
                {
                    String name = NextflowASTUtil.getMethodName( call );
                    if( name != null && TRANSPARENT_WRAPPERS.contains( name ) && call.getArguments() instanceof ArgumentListExpression )
                    {
                        List<Expression> args = ( (ArgumentListExpression)call.getArguments() ).getExpressions();
                        if( args.size() == 1 )
                            return transform( args.get( 0 ) );
                    }
                    if( name != null && importedFunctions.contains( name ) && FUNCTION_RENAMES.containsKey( name ) )
                    {
                        call.setMethod( new ConstantExpression( FUNCTION_RENAMES.get( name ) ) );
                    }
                }
            }
            return super.transform( exp );
        }
    }

    public static void main(String[] args) throws Exception
    {
        File file = new File( args.length > 0 ? args[0]
                : "C:/Users/Damag/eclipse_2024_6/BioUML/src/biouml/plugins/wdl/_test/resources/candidades/test.wdl" );
        String input = ApplicationUtils.readAsString( file );
        String name = file.getName();

        NextFlowImporter nfImporter = new NextFlowImporter();
        NextFlowGenerator nfGenerator = new NextFlowGenerator();
        WDLImporter wdlImporter = new WDLImporter();
        WDLGenerator wdlGenerator = new WDLGenerator();

        System.out.println( "=== INPUT (" + name + ") ===" );
        System.out.println( input );

        if( name.endsWith( ".wdl" ) )
        {
            Diagram diagram1 = wdlImporter.generateDiagram( input, name, null );
            String nextflow = nfGenerator.generate( diagram1 );
            System.out.println( "=== 1. WDL -> NEXTFLOW ===" );
            System.out.println( nextflow );

            Diagram diagram2 = nfImporter.importNextflow( nextflow );
            String wdlBack = wdlGenerator.generate( diagram2 );
            System.out.println( "=== 2. NEXTFLOW -> WDL ===" );
            System.out.println( wdlBack );
        }
        else
        {
            Diagram diagram1 = nfImporter.importNextflow( input );
            String wdl = wdlGenerator.generate( diagram1 );
            System.out.println( "=== 1. NEXTFLOW -> WDL ===" );
            System.out.println( wdl );

            Diagram diagram2 = wdlImporter.generateDiagram( wdl, name, null );
            String nextflowBack = nfGenerator.generate( diagram2 );
            System.out.println( "=== 2. WDL -> NEXTFLOW ===" );
            System.out.println( nextflowBack );
        }
    }
}