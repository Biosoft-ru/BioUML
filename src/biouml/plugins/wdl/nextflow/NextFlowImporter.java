package biouml.plugins.wdl.nextflow;


import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MapEntryExpression;
import org.codehaus.groovy.ast.expr.MapExpression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.IfStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.CompilePhase;

import com.developmentontheedge.application.ApplicationUtils;

import biouml.model.Diagram;
import biouml.model.util.DiagramImageGenerator;
import biouml.plugins.wdl.FileScriptLoader;
import biouml.plugins.wdl.ScriptLoader;
import biouml.plugins.wdl.diagram.DiagramGenerator;
import biouml.plugins.wdl.diagram.WDLDiagramType;
import biouml.plugins.wdl.model.CallInfo;
import biouml.plugins.wdl.model.CommandInfo;
import biouml.plugins.wdl.model.ConditionalInfo;
import biouml.plugins.wdl.model.ContainerInfo;
import biouml.plugins.wdl.model.ExecutableInfo;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.plugins.wdl.model.ImportInfo;
import biouml.plugins.wdl.model.InputInfo;
import biouml.plugins.wdl.model.OutputInfo;
import biouml.plugins.wdl.model.ScriptInfo;
import biouml.plugins.wdl.model.TaskInfo;
import biouml.plugins.wdl.model.WorkflowInfo;
import biouml.plugins.wdl.nextflow.ast.ArgumentsCollector;
import biouml.plugins.wdl.nextflow.ast.NextFlowFormatter;
import biouml.plugins.wdl.nextflow.ast.NextflowParser;
import biouml.plugins.wdl.nextflow.ast.ParamsCollector;
import biouml.plugins.wdl.nextflow.ast.NextflowSSATransformer;
import one.util.streamex.StreamEx;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

public class NextFlowImporter
{
    private static final String NEXTFLOW_ENABLE_DSL = "nextflow.enable.dsl";
    private ScriptLoader scriptLoader = null;
    private NextFlowFormatter nextflowFormatter = new NextFlowFormatter();

    static File workDir = new File( "C:/Users/Damag/nextflow_work" );
    //    static File nextflowFile = new File(
    //            "C:/Users/Damag/eclipse_2024_6/BioUML/src/biouml/plugins/wdl/test_examples/nextflow/simple_if.nf" );
    //            static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/two_steps.nf" );

    //    static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/ifelse.nf" );

    //    static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/multiple_workflow.nf" );
    //    static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/nextflow_tests/fromPath.nf" );
    //        static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/sc analysis/main.nf" );
    static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/SNV/main.nf" );
    //            static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/metagenomics/main.nf" );
    //    static File nextflowFile = new File( "C:/Users/Damag/nextflow_work/tuples.nf" );
    static File imageFile = new File( workDir, "snv.png" );

    private ScriptInfo scriptInfo;

    private Map<String, ExecutableInfo> importedExecutables = new HashMap<>();
    private Map<String, ScriptInfo> importedScripts = new HashMap<>();

    private Set<String> params = new HashSet<>();

    public void setScriptLoader(ScriptLoader loader)
    {
        this.scriptLoader = loader;
    }
    public static void main(String[] args) throws Exception
    {
        try
        {
            String code = ApplicationUtils.readAsString( nextflowFile );
            NextFlowImporter importer = new NextFlowImporter();
            importer.scriptLoader = new FileScriptLoader( ScriptLoader.NEXTFLOW_TYPE, new File( "C:/Users/Damag/nextflow_work/SNV" ) );

            Diagram diagram = importer.importNextflow( code );

            BufferedImage image = DiagramImageGenerator.generateDiagramImage( diagram );
            ImageWriter writer = ImageIO.getImageWritersBySuffix( "png" ).next();

            imageFile.delete();
            try (ImageOutputStream stream = ImageIO.createImageOutputStream( imageFile ))
            {
                writer.setOutput( stream );
                writer.write( image );
            }
            writer.dispose();

            System.out.println( "Done" );
            System.out.println( "========================================" );
            NextFlowGenerator nextflowGenerator = new NextFlowGenerator();
            String regenerated = nextflowGenerator.generate( diagram );
            System.out.println( regenerated );
        }
        catch( Exception ex )
        {
            ex.printStackTrace();
        }
    }

    public Diagram importNextflow(String nextflow, Diagram diagram) throws Exception
    {
        parseNextflow( diagram.getName(), nextflow );
        new DiagramGenerator().generateDiagram( scriptInfo, diagram );
        return diagram;
    }

    public Diagram importNextflow(String nextflow) throws Exception
    {
        Diagram diagram = new WDLDiagramType().createDiagram( null, "test" );
        importNextflow( nextflow, diagram );
        return diagram;
    }

    public ScriptInfo parseNextflow(String name, String nextflow) throws Exception
    {
        nextflow = nextflow.replace( "\\\r\n", "\r\n" );
        scriptInfo = new ScriptInfo( name );
        List<ASTNode> nodes = NextflowParser.parse( nextflow, false, CompilePhase.SEMANTIC_ANALYSIS );
        NextflowUnwrapper unwrapper = new NextflowUnwrapper(this);
        unwrapper.unwrapAst( nodes );

        new NextflowSSATransformer().transform( nodes );
        for( MethodCallExpression include : getIncludes( nodes ) )
        {
            ImportInfo importInfo = parseInclude( include );
            if( importInfo != null )
                scriptInfo.addImport( importInfo );
        }
        for( MethodCallExpression process : getProcesses( nodes ) )
        {
            TaskInfo taskInfo = parseProcess( process );
            scriptInfo.addTask( taskInfo );
        }
        for( MethodCallExpression workflow : getWorkflows( nodes ) )
        {
            WorkflowInfo workflowInfo = parseWorkflow( workflow );
            if( workflowInfo.getName().isEmpty() )
                scriptInfo.setMainWorkflow( workflowInfo );
            else
                scriptInfo.addWorkflow( workflowInfo );
        }
        // Generated scripts declare a named workflow plus an anonymous entry workflow that only calls it.
        // In that case treat the named workflow as the main one: leaving the anonymous entry as main
        // would store an empty WORKFLOW_NAME on the diagram and break later generation.
        WorkflowInfo anonymousMain = scriptInfo.getMainWorkflow();
        Set<String> workflowNames = scriptInfo.getWorkflowNames();
        if( anonymousMain != null && anonymousMain.getName().isEmpty() && workflowNames.size() == 1 )
        {
            String namedWorkflow = workflowNames.iterator().next();
            scriptInfo.setMainWorkflow( scriptInfo.getWorkflow( namedWorkflow ) );
            scriptInfo.removeWorkflow( namedWorkflow );
        }
        for( String param : getParams( nodes ) )
        {
            InputInfo inputInfo = parseParam( param );
            scriptInfo.addInput( inputInfo );
        }
        WorkflowInfo main = scriptInfo.getMainWorkflow();
        for( Expression declaration : getDeclarations( nodes ) )
        {
            Expression left = ( (BinaryExpression)declaration ).getLeftExpression();
            Expression right = ( (BinaryExpression)declaration ).getRightExpression();
            String variable = nextflowFormatter.format( left );
            if( variable.equals( NEXTFLOW_ENABLE_DSL ) || variable.startsWith( "params." ) )
                continue;
            ExpressionInfo info = parseDeclaration( right );
            info.setName( variable );
            main.addObject( info );
        }
        unwrapper.unwrapModel( scriptInfo );
        return scriptInfo;
    }


    public InputInfo parseParam(String param) throws Exception
    {
        InputInfo inputInfo = new InputInfo();
        inputInfo.setName( param );
        return inputInfo;
    }

    public ImportInfo parseInclude(MethodCallExpression includeExpression) throws Exception
    {
        ImportInfo importInfo = new ImportInfo( null, null );
        importInfo.setTask( null );
        String task = null;
        String path = null;
        String alias = null;
        Expression objectExpression = includeExpression.getObjectExpression();
        if( objectExpression instanceof MethodCallExpression )
        {
            MethodCallExpression method = (MethodCallExpression)objectExpression;
            List<Statement> statements2 = getStatements( method );
            for( Statement statement : statements2 )
            {
                if( statement instanceof ExpressionStatement )
                {
                    Expression expr = ( (ExpressionStatement)statement ).getExpression();
                    if( expr instanceof VariableExpression )
                    {
                        task = ( (VariableExpression)expr ).getName();
                    }
                }
            }
        }

        Expression argumentsExpression = includeExpression.getArguments();
        if( argumentsExpression instanceof ArgumentListExpression )
        {
            for( Expression argumentExpression : (ArgumentListExpression)argumentsExpression )
            {
                if( argumentExpression instanceof ConstantExpression )
                {
                    path = ( (ConstantExpression)argumentExpression ).getValue().toString();
                }
            }
        }
        if (path.equals( "./biouml_function.nf" ))
                return null;

        ScriptInfo importedScript = scriptLoader.loadScript( path );
        this.importedScripts.put( path, importedScript );
        ExecutableInfo imported = importedScript.getTask( task );
        if( imported == null )
            imported = importedScript.getWorkflow( task );
        this.importedExecutables.put( task, imported );
        importInfo.setImported( importedScript );
        importInfo.setTask( task );
        importInfo.setSource( path );
        importInfo.setAlias( alias );
        return importInfo;
    }

    public TaskInfo parseProcess(MethodCallExpression processExpression) throws Exception
    {
        String name = getWorkflowName( processExpression );
        TaskInfo taskInfo = new TaskInfo( name );
        List<Statement> statements = getStatements( processExpression );
        List<String> currentLabels = null;
        int outIndex = 0;
        for( Statement step : statements )
        {
            List<String> labels = step.getStatementLabels();
            if( labels != null )
                currentLabels = labels;

            if( ! ( step instanceof ExpressionStatement ) )
                throw new Exception( "Unknown process part " + step );

            Expression expression = ( (ExpressionStatement)step ).getExpression();

            if( expression instanceof MethodCallExpression )
            {
                MethodCallExpression methodCall = (MethodCallExpression)expression;
                String methodName = getMethodName( methodCall );
                boolean inout = methodName.equals( "val" ) || methodName.equals( "path" ) || methodName.equals( "tuple" );
                if( inout && isInput( currentLabels ) )
                    parseInput( methodCall, taskInfo );
                else if( inout && isOutput( currentLabels ) )
                {
                    parseOutput( methodCall, taskInfo, "out" + outIndex );
                    outIndex++;
                }
                else if( !inout )
                    parseDirective( methodCall, taskInfo );
            }
            else if( isScript( currentLabels ) )
            {
                String type = getScriptType(currentLabels);
                String command = nextflowFormatter.format( expression, false );
                if( type.equals( CommandInfo.TYPE_EXEC ) )
                {
                    CommandInfo info = taskInfo.getCommand();
                    info.setType( type );
                    String script = info.getScript();
                    if (script == null)
                        script = "";
                    script = script + "\n  " + command;
                    info.setScript( script );
                }
                else
                {
                    CommandInfo commandInfo = new CommandInfo( command );
                    commandInfo.setType( type );
                    taskInfo.setCommand( commandInfo );
                }
            }
        }
        return taskInfo;
    }

    private void parseOutput(MethodCallExpression expression, TaskInfo taskInfo, String emitName)
    {
        String outputName = emitName;
        String outputType = getMethodName( expression );
        Expression arguments = expression.getArguments();

        List<String> args = new ArrayList<>();
        for( Expression argumentExpression : ( (ArgumentListExpression)arguments ).getExpressions() )
        {
            if( argumentExpression instanceof ConstantExpression )
            {
                args.add( nextflowFormatter.format( argumentExpression, true ) );
            }
            else if( argumentExpression instanceof VariableExpression )
            {
                args.add( nextflowFormatter.format( argumentExpression, false ) );
            }
            else if( argumentExpression instanceof MapExpression )
            {
                MapExpression mapping = ( (MapExpression)argumentExpression );
                for( MapEntryExpression entry : mapping.getMapEntryExpressions() )
                {
                    Expression key = entry.getKeyExpression();
                    if( key instanceof ConstantExpression && ( (ConstantExpression)key ).getValue().equals( "emit" ) )
                    {
                        outputName = entry.getValueExpression().getText();
                    }
                    else
                    {
                        System.out.println( "ERROR: Unknown modificator for output " + nextflowFormatter.format( key ) );
                    }
                }
            }
            else
            {
                args.add( nextflowFormatter.format( argumentExpression, true ) );
            }
        }

        ExpressionInfo outputInfo = new ExpressionInfo();
        outputInfo.setName( outputName );
        outputInfo.setExpression( StreamEx.of( args ).joining( ", " ) );
        outputInfo.setType( outputType );
        taskInfo.addOutput( outputInfo );
    }

    private void parseDirective(MethodCallExpression methodExpression, TaskInfo taskInfo)
    {
        nextflowFormatter.setTransformGString( false );
        String key = nextflowFormatter.format( methodExpression.getMethod() );
        String value = nextflowFormatter.format( methodExpression.getArguments() );
        if( key != null && value != null )
            taskInfo.setRuntime( getBioUMLName( key ), value );
        nextflowFormatter.setTransformGString( true );
    }

    private static String getBioUMLName(String directive)
    {
        if( directive.equals( "container" ) )
            return "docker";
        return directive;
    }

    private void parseInput(MethodCallExpression expression, TaskInfo taskInfo)
    {
        String inputName = null;
        String inputType = getMethodName( expression );
        if( inputType.equals( "tuple" ) )
        {
            InputInfo inputInfo = new InputInfo();
            inputInfo.setName( nextflowFormatter.format( expression.getArguments() ) );
            inputInfo.setType( inputType );
            taskInfo.addInput( inputInfo );
        }
        else
        {
            Expression argumentExpressions = expression.getArguments();
            for( Expression argumentExpression : ( (ArgumentListExpression)argumentExpressions ).getExpressions() )
            {
                if( argumentExpression instanceof VariableExpression )
                {
                    inputName = ( (VariableExpression)argumentExpression ).getName();
                    InputInfo inputInfo = new InputInfo();
                    inputInfo.setName( inputName );
                    inputInfo.setType( inputType );
                    taskInfo.addInput( inputInfo );
                }
                else if( argumentExpression instanceof MethodCallExpression )
                {
                    parseInput( (MethodCallExpression)argumentExpression, taskInfo );
                }
            }
        }
    }

    public WorkflowInfo parseWorkflow(MethodCallExpression workflow) throws Exception
    {
        String name = getWorkflowName( workflow );
        WorkflowInfo workflowInfo = new WorkflowInfo( name );
        List<Statement> statements = getStatements( workflow );

        if( name.isEmpty() )
        {
            for( Statement step : statements )
            {
                parseStep( step, workflowInfo.getSteps(), workflowInfo );
            }
        }
        else
        {
            for( Statement take : findLabeled( statements, "take" ) )
            {
                parseTake( take, workflowInfo );
            }

            for( Statement emit : findLabeled( statements, "emit" ) )
            {
                parseEmit( emit, workflowInfo );
            }

            for( Statement step : findLabeled( statements, "main" ) )
            {
                parseStep( step, workflowInfo.getSteps(), workflowInfo );
            }
        }
        return workflowInfo;
    }

    private static boolean hasAny(List<String> labels, String ... toFind)
    {
        if( labels == null )
            return false;

        Set<String> labelSet = StreamEx.of( labels ).toSet();
        for( String s : toFind )
        {
            if( labelSet.contains( s ) )
                return true;
        }
        return false;
    }

    private static boolean isInput(List<String> labels)
    {
        return hasAny( labels, "input" );
    }

    private static boolean isOutput(List<String> labels)
    {
        return hasAny( labels, "output" );
    }

    private static boolean isScript(List<String> labels)
    {
        return hasAny( labels, CommandInfo.TYPE_EXEC ) || hasAny(labels, CommandInfo.TYPE_SCRIPT) || hasAny(labels, CommandInfo.TYPE_SHELL);
    }
    
    private static String getScriptType(List<String> labels)
    {
        if( hasAny( labels, CommandInfo.TYPE_EXEC ) )
            return CommandInfo.TYPE_EXEC;
        else if( hasAny( labels, CommandInfo.TYPE_SHELL ) )
            return CommandInfo.TYPE_SHELL;
        return CommandInfo.TYPE_SCRIPT;
    }


    public List<Statement> findLabeled(List<Statement> statements, String label)
    {
        List<Statement> result = new ArrayList<>();
        boolean labelFound = false;
        for( Statement statement : statements )
        {
            List<String> labels = statement.getStatementLabels();

            boolean hasLabel = hasAny( labels, label );
            boolean noLabels = labels == null;
            boolean otherLabel = !hasLabel && !noLabels;

            if( hasLabel )
                labelFound = true;
            else if( otherLabel && labelFound )
                break;

            if( labelFound && ( hasLabel || noLabels ) )
            {
                result.add( statement );
            }
        }
        return result;
    }

    public void parseStep(Statement statement, ContainerInfo parent, WorkflowInfo workflowInfo) throws Exception
    {
        if( statement instanceof ExpressionStatement )
        {
            Expression expression = ( (ExpressionStatement)statement ).getExpression();
            if( isTaskCall( expression ) )
            {
                parent.addObject( createCallInfo( (MethodCallExpression)expression, workflowInfo ) );
            }
            else if( expression instanceof BinaryExpression )
            {
                Expression left = ( (BinaryExpression)expression ).getLeftExpression();
                Expression right = ( (BinaryExpression)expression ).getRightExpression();
                if( isTaskCall( right ) )
                {
                    CallInfo callInfo = createCallInfo( (MethodCallExpression)right, workflowInfo );
                    parent.addObject( callInfo );
                    String varName = ( (VariableExpression)left ).getName();
                    callInfo.setResultName( varName );
                }
                else
                {
                    ExpressionInfo info = parseDeclaration( right );
                    String varName = ( (VariableExpression)left ).getName();
                    info.setName( varName );
                    parent.addObject( info );
                }
            }
            else if( expression instanceof MethodCallExpression )
            {
                parent.addObject( parseDeclaration( expression ) );
            }
            else
            {
                throw new Exception( "Unknown statement " + statement );
            }
        }
        else if( statement instanceof IfStatement )
        {
            parent.addObject( parseConditional( (IfStatement)statement, workflowInfo ) );
        }
        else
        {
            throw new Exception( "Unknown statement " + statement );
        }
    }

    private ConditionalInfo parseConditional(IfStatement ifStatement, WorkflowInfo workflowInfo) throws Exception
    {
        ConditionalInfo conditionalInfo = new ConditionalInfo();
        parseConditionalBlock( ifStatement, conditionalInfo, workflowInfo );
        return conditionalInfo;
    }

    private void parseConditionalBlock(IfStatement ifStatement, ConditionalInfo conditionalInfo, WorkflowInfo workflowInfo) throws Exception
    {
        String condition = nextflowFormatter.format( ifStatement.getBooleanExpression() );
        Set<String> arguments = new ArgumentsCollector(this).getArguments( ifStatement.getBooleanExpression() );
        conditionalInfo.addCondition( condition, arguments );
        BlockStatement ifBlock = (BlockStatement)ifStatement.getIfBlock();
        for( Statement inBlockStatement : ifBlock.getStatements() )
        {
            parseStep( inBlockStatement, conditionalInfo.get( condition ), workflowInfo );
        }
        Statement elseStatement = ifStatement.getElseBlock();
        if( elseStatement instanceof BlockStatement )
        {
            for( Statement inBlockStatement : ( (BlockStatement)elseStatement ).getStatements() )
            {
                parseStep( inBlockStatement, conditionalInfo.getElse(), workflowInfo );
            }
        }
        else if( elseStatement instanceof IfStatement )
        {
            parseConditionalBlock( (IfStatement)elseStatement, conditionalInfo, workflowInfo );
        }
    }

    private ExpressionInfo parseDeclaration(Expression methodCall)
    {
        ExpressionInfo expressionInfo = new ExpressionInfo();
        expressionInfo.setExpression( nextflowFormatter.format( methodCall ) );
        expressionInfo.setName( "" );
        expressionInfo.setArguments( new ArgumentsCollector(this).getArguments( methodCall ) );
        return expressionInfo;
    }

    private InputInfo parseTake(Statement statement, WorkflowInfo workflowInfo)
    {
        if( statement instanceof ExpressionStatement )
        {
            Expression expression = ( (ExpressionStatement)statement ).getExpression();
            VariableExpression variableExpression = (VariableExpression)expression;
            String name = variableExpression.getName();
            InputInfo inputInfo = new InputInfo();
            inputInfo.setName( name );
            workflowInfo.addInput( inputInfo );
            return inputInfo;
        }
        return null;
    }

    private OutputInfo parseEmit(Statement statement, WorkflowInfo workflowInfo)
    {
        if( statement instanceof ExpressionStatement )
        {
            Expression expression = ( (ExpressionStatement)statement ).getExpression();
            String variable = null;
            String rhs = null;

            if( expression instanceof BinaryExpression )
            {
                BinaryExpression binaryExpression = (BinaryExpression)expression;
                Expression left = binaryExpression.getLeftExpression();
                Expression right = binaryExpression.getRightExpression();
                if( left instanceof VariableExpression )
                    variable = ( (VariableExpression)left ).getName();
                rhs = nextflowFormatter.format( right );
            }
            else if( expression instanceof VariableExpression )
            {
                variable = ( (VariableExpression)expression ).getName();
            }

            OutputInfo outputInfo = new OutputInfo();
            outputInfo.setName( variable );
            outputInfo.setExpression( rhs );
            workflowInfo.addOutput( outputInfo );
            return outputInfo;
        }
        return null;
    }

    private String parsePropertyExpression(PropertyExpression propertyExpression, WorkflowInfo workflowInfo)
    {
        Expression objectExpression = propertyExpression.getObjectExpression();
        Expression property = propertyExpression.getProperty();
        String source = null;
        String propertyString = null;
        source = nextflowFormatter.format( objectExpression );
        propertyString = nextflowFormatter.format( property );
        CallInfo callInfo = findCallByResult( workflowInfo, source );
        if( callInfo != null )
        {
            String callName = callInfo.getAlias();
            return callName + "." + propertyString;
        }
        else
        {
            return nextflowFormatter.format( propertyExpression );
        }
    }

    public CallInfo findCallByResult(Iterable<Object> objects, String resultName)
    {
        if( resultName.endsWith( ".out" ) )
        {
            resultName = resultName.substring( 0, resultName.lastIndexOf( "." ) );
        }
        for( Object object : objects )
        {
            if( object instanceof CallInfo )
            {
                CallInfo callInfo = (CallInfo)object;
                Object resultAttribute = callInfo.getAttribute( "NextflowResult" );
                if( resultAttribute != null )
                {
                    String callResult = resultAttribute.toString();
                    if( resultName.equals( callResult ) )
                        return (CallInfo)object;
                }
                else
                {
                    if( resultName.equals( callInfo.getAlias() ) )
                        return (CallInfo)object;
                }
            }
            else if( object instanceof ConditionalInfo )
            {
                ConditionalInfo conditionalInfo = (ConditionalInfo)object;
                for( String condition : conditionalInfo.getConditions() )
                {
                    CallInfo callInfo = findCallByResult( conditionalInfo.get( condition ), resultName );
                    if( callInfo != null )
                        return callInfo;
                }
                CallInfo callInfo = findCallByResult( conditionalInfo.getElse(), resultName );
                if( callInfo != null )
                    return callInfo;
            }
        }
        return null;
    }
    
    public boolean isTaskCall(Expression expression)
    {
        if( expression instanceof MethodCallExpression )
        {
            Expression method = ( (MethodCallExpression)expression ).getMethod();
            Expression object = ( (MethodCallExpression)expression ).getObjectExpression();
            if( isThis( object ) && method instanceof ConstantExpression )
            {
                String name = ( (ConstantExpression)method ).getValue().toString();
                return scriptInfo.getTask( name ) != null || scriptInfo.getWorkflow( name ) != null
                        || importedExecutables.containsKey( name );
            }
        }
        return false;
    }

    private ExecutableInfo findExecutable(String name)
    {
        ExecutableInfo executable = scriptInfo.getTask( name );
        if( executable == null )
            executable = scriptInfo.getWorkflow( name );
        if( executable == null )
            executable = importedExecutables.get( name );
        return executable;
    }

    public CallInfo createCallInfo(MethodCallExpression methodCall, WorkflowInfo workflowInfo)
    {
        CallInfo callInfo = new CallInfo();
        Expression method = methodCall.getMethod();
        Expression object = methodCall.getObjectExpression();

        if( isThis( object ) && method instanceof ConstantExpression ) //this is call
        {
            String taskName = ( (ConstantExpression)method ).getValue().toString();

            ExecutableInfo executable = this.findExecutable( taskName );
            List<ExpressionInfo> taskInputs = executable.getInputs();

            callInfo.setTaskName( taskName );
            callInfo.setAlias( taskName );

            Expression arguments = methodCall.getArguments();
            List<Expression> argumentLst = ( (ArgumentListExpression)arguments ).getExpressions();
            int index = 0;
            for( Expression argument : argumentLst )
            {
                ExpressionInfo taskInput = taskInputs.get( index );
                if( argument instanceof VariableExpression )
                {
                    String input = ( (VariableExpression)argument ).getName();

                    CallInfo inputCall = findCallByResult( workflowInfo, input );
                    if( inputCall != null )
                        input = inputCall.getAlias();
                    InputInfo inputInfo = new InputInfo();
                    inputInfo.setExpression( input );
                    inputInfo.setName( taskInput.getName() );
                    inputInfo.setArguments( new ArgumentsCollector(this).getArguments( argument ) );
                    callInfo.addInputInfo( inputInfo );
                    index++;
                }
                else if( argument instanceof PropertyExpression )
                {
                    String rhs = parsePropertyExpression( (PropertyExpression)argument, workflowInfo );
                    InputInfo inputInfo = new InputInfo();
                    inputInfo.setName( taskInput.getName() );
                    inputInfo.setExpression( rhs );
                    inputInfo.setArguments( new ArgumentsCollector(this).getArguments( argument ) );
                    callInfo.addInputInfo( inputInfo );
                    index++;
                }
            }
        }
        return callInfo;
    }

    public static boolean isThis(Expression expression)
    {
        if( expression instanceof VariableExpression )
        {
            return "this".equals( ( (VariableExpression)expression ).getName() );
        }
        return false;
    }

    public List<Statement> getStatements(MethodCallExpression workflow)
    {
        Expression arguments = workflow.getArguments();
        if( arguments instanceof ArgumentListExpression )
        {
            List<Expression> expressions = ( (ArgumentListExpression)arguments ).getExpressions();
            Expression first = expressions.get( 0 );
            if( first instanceof ClosureExpression )
            {
                Statement code = ( (ClosureExpression)first ).getCode();
                if( code instanceof BlockStatement )
                    return ( (BlockStatement)code ).getStatements();
            }
            else if( first instanceof MethodCallExpression )
            {
                return getStatements( (MethodCallExpression)first );
            }
        }
        return null;
    }

    public String getWorkflowName(MethodCallExpression workflow)
    {
        Expression arguments = workflow.getArguments();
        if( arguments instanceof ArgumentListExpression )
        {
            List<Expression> expressions = ( (ArgumentListExpression)arguments ).getExpressions();
            if( expressions.size() > 0 )
            {
                Expression firstArgument = expressions.get( 0 );
                if( firstArgument instanceof MethodCallExpression )
                    return getMethodName( (MethodCallExpression)firstArgument );
            }
        }
        return "";
    }

    public static String getMethodName(MethodCallExpression expression)
    {
        Expression method = expression.getMethod();
        if( method instanceof ConstantExpression )
            return ( (ConstantExpression)method ).getValue().toString();
        return "";
    }

    private static List<Expression> getExpressions(List<ASTNode> nodes)
    {
        List<Expression> result = new ArrayList<>();
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                for( Statement statement : ( (BlockStatement)node ).getStatements() )
                {
                    if( statement instanceof ExpressionStatement )
                    {
                        Expression expression = ( (ExpressionStatement)statement ).getExpression();
                        result.add( expression );
                    }
                }
            }
        }
        return result;
    }


    public Set<String> getParams(List<ASTNode> nodes)
    {
        ParamsCollector paramsCollector = new ParamsCollector();
        paramsCollector.visit( nodes );
        return paramsCollector.getParameters();
    }

    public List<Expression> getDeclarations(List<ASTNode> nodes)
    {
        List<Expression> expressions = new ArrayList<Expression>();
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                for( Statement statement : ( (BlockStatement)node ).getStatements() )
                {
                    if( statement instanceof ExpressionStatement )
                    {
                        Expression expression = ( (ExpressionStatement)statement ).getExpression();
                        if( expression instanceof BinaryExpression )
                        {
                            expressions.add( expression );
                        }
                    }
                }
            }
        }

        return expressions;
    }

    public List<MethodCallExpression> getIncludes(List<ASTNode> nodes)
    {
        List<MethodCallExpression> result = new ArrayList<>();
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                for( Statement statement : ( (BlockStatement)node ).getStatements() )
                {
                    if( statement instanceof ExpressionStatement )
                    {
                        Expression expression = ( (ExpressionStatement)statement ).getExpression();
                        if( expression instanceof MethodCallExpression )
                        {
                            String methodName = getMethodName( (MethodCallExpression)expression );
                            if( methodName.equals( "from" ) )//TODO: double check
                                result.add( (MethodCallExpression)expression );
                        }
                    }
                }
            }
        }
        return result;
    }

    public List<MethodCallExpression> getProcesses(List<ASTNode> nodes)
    {
        List<MethodCallExpression> result = new ArrayList<>();
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                for( Statement statement : ( (BlockStatement)node ).getStatements() )
                {
                    if( statement instanceof ExpressionStatement )
                    {
                        Expression expression = ( (ExpressionStatement)statement ).getExpression();
                        if( expression instanceof MethodCallExpression )
                        {
                            String methodName = getMethodName( (MethodCallExpression)expression );
                            if( methodName.equals( "process" ) )
                            {
                                result.add( (MethodCallExpression)expression );
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    public List<MethodCallExpression> getWorkflows(List<ASTNode> nodes)
    {
        List<MethodCallExpression> result = new ArrayList<>();
        for( ASTNode node : nodes )
        {
            if( node instanceof BlockStatement )
            {
                for( Statement statement : ( (BlockStatement)node ).getStatements() )
                {
                    if( statement instanceof ExpressionStatement )
                    {
                        Expression expression = ( (ExpressionStatement)statement ).getExpression();
                        if( expression instanceof MethodCallExpression )
                        {
                            String methodName = getMethodName( (MethodCallExpression)expression );
                            if( methodName.equals( "workflow" ) )
                            {
                                result.add( (MethodCallExpression)expression );
                            }
                        }
                    }
                }
            }
        }
        return result;
    }
}