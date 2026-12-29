package biouml.plugins.wdl.diagram;

import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nonnull;

import com.developmentontheedge.beans.annot.PropertyName;

import ru.biosoft.access.core.DataCollection;
import biouml.model.Compartment;
import biouml.model.Diagram;
import biouml.model.DiagramTypeSupport;
import biouml.model.Edge;
import biouml.model.Node;
import biouml.plugins.wdl.WorkflowUtil;
import biouml.plugins.wdl.model.ExpressionInfo;
import biouml.standard.type.Base;
import biouml.standard.type.DiagramInfo;

/**
 * Workflow diagram type
 */
@PropertyName("Workflow diagram")
public class WDLDiagramType extends DiagramTypeSupport
{
    @Override
    public boolean needAutoLayout(Edge edge)
    {
        return true;
    }

    public WDLDiagramType()
    {
        diagramViewBuilder = new WDLViewBuilder();
        semanticController = new WDLSemanticController();
    }

    @Override
    public Object[] getNodeTypes()
    {
        return new String[] {WDLConstants.TASK_TYPE, WDLConstants.CALL_TYPE, WDLConstants.INPUT_TYPE, WDLConstants.OUTPUT_TYPE, WDLConstants.EXPRESSION_TYPE, WDLConstants.CONDITIONAL_TYPE,
                WDLConstants.CONDITION_TYPE, WDLConstants.SCATTER_TYPE, WDLConstants.WORKFLOW_INPUT_TYPE, WDLConstants.WORKFLOW_OUTPUT_TYPE};
    }

    @Override
    public Object[] getEdgeTypes()
    {
        return new Object[] {WDLConstants.LINK_TYPE};
    }

    @Override
    public @Nonnull Diagram createDiagram(DataCollection<?> origin, String diagramName, Base kernel) throws Exception
    {
        Diagram d = super.createDiagram( origin, diagramName, kernel );
        WorkflowUtil.setWDLVersion( d, "1.2");
        return d;
    }
    
    public @Nonnull Diagram createDiagram(DataCollection<?> origin, String diagramName) throws Exception
    {
        return createDiagram( origin,  diagramName, new DiagramInfo(diagramName) );
    }

    @Override
    public boolean needLayout(Node node)
    {
        return (WorkflowUtil.isCycle( node ) || WorkflowUtil.isConditional( node ));
    }

    @Override
    public boolean useConverterOnAdd()
    {
        return false;
    }

    @Override
    public boolean isGeneralPurpose()
    {
        return true;
    }
    
    @Override
    public void postProcessClone(Diagram source, Diagram clone)
    {
        super.postProcessClone( source, clone );
        for( Node n : clone.recursiveStream().select( Node.class ) )
        {
            ExpressionInfo info = WorkflowUtil.getExpressionInfo( n );
            if( info != null )
                WorkflowUtil.setExpressionInfo( n, info ); // calls info.clone()

            if( WorkflowUtil.isStruct( n ) )
            {
                ExpressionInfo[] members = WorkflowUtil.getStructMembers( n );
                if( members.length > 0 )
                {
                    ExpressionInfo[] copy = new ExpressionInfo[members.length];
                    for( int i = 0; i < members.length; i++ )
                        copy[i] = members[i].clone();
                    WorkflowUtil.setStructMembers( n, copy );
                }
            }
        }
        for( Compartment task : WorkflowUtil.getTasks( clone ) )
        {
            ExpressionInfo[] before = WorkflowUtil.getBeforeCommandExpressions( task );
            if( before.length > 0 )
            {
                ExpressionInfo[] copy = new ExpressionInfo[before.length];
                for( int i = 0; i < before.length; i++ )
                    copy[i] = before[i].clone();
                WorkflowUtil.setBeforeCommand( task, copy );
            }
            Map<String, String> hints = WorkflowUtil.getHints( task );
            if( hints != null )
                WorkflowUtil.setHints( task, new HashMap<>( hints ) );
            Map<String, String> reqs = WorkflowUtil.getRequirements( task );
            if( reqs != null )
                WorkflowUtil.setRequirements( task, new HashMap<>( reqs ) );
        }
    }
}
