package biouml.plugins.research.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import biouml.plugins.research.workflow.engine.ExecutionMap;
import biouml.plugins.research.workflow.engine.WorkflowElement;
import biouml.plugins.research.workflow.engine.WorkflowElementTask;
import biouml.plugins.research.workflow.engine.WorkflowEngine;
import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlListener;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

public class NestedWorkflowCancellationTest extends AbstractBioUMLTest
{
    public void testParentCancellationPreventsQueuedChildStep() throws Exception
    {
        var control = new RunWorkflowAnalysis(null, "parent").new SubWorkflowJobControl();
        var child = new QueuedWorkflow(control);
        control.begin();
        control.startChild(child, 0);
        assertEquals(1, child.tasks.size());
        control.terminate();
        child.tasks.get(0).run();
        assertEquals(JobControl.TERMINATED_BY_REQUEST, control.getStatus());
        assertEquals(0, child.executions.get());
    }

    public void testParentCancellationDuringChildCreationPreventsStart() throws Exception
    {
        var control = new RunWorkflowAnalysis(null, "parent").new SubWorkflowJobControl();
        AtomicInteger endings = new AtomicInteger();
        control.addListener(new JobControlListenerAdapter()
        {
            @Override
            public void jobTerminated(JobControlEvent event)
            {
                endings.incrementAndGet();
            }
        });
        control.begin();
        var child = new QueuedWorkflow(control);
        control.terminate();
        control.startChild(child, 0);
        assertTrue(child.tasks.isEmpty());
        assertEquals(JobControl.TERMINATED_BY_REQUEST, control.getStatus());
        assertEquals(1, endings.get());
    }

    public void testNestedPauseInvalidatesQueuedChildStep() throws Exception
    {
        var control = new RunWorkflowAnalysis(null, "parent").new SubWorkflowJobControl();
        var child = new QueuedWorkflow(control);
        control.begin();
        control.startChild(child, 0);
        control.pause();
        assertEquals(JobControl.PAUSED, control.getStatus());
        control.resume();
        assertEquals(2, child.tasks.size());
        child.tasks.get(0).run();
        assertEquals(0, child.executions.get());
        child.tasks.get(1).run();
        assertEquals(1, child.executions.get());
    }

    private static final class QueuedWorkflow extends WorkflowEngine
    {
        private final List<WorkflowElementTask> tasks = new ArrayList<>();
        private final AtomicInteger executions = new AtomicInteger();

        QueuedWorkflow(RunWorkflowAnalysis.SubWorkflowJobControl control) throws Exception
        {
            setWorkflow(new WorkflowDiagramType().createDiagram(null, "child", null));
            setJobControl(new RunWorkflowAnalysis.WorkflowEngineAdapter(control));
            initWorkflow();
        }

        @Override
        protected ExecutionMap buildExecutionMap()
        {
            ExecutionMap map = new ExecutionMap();
            map.addElement(new WorkflowElement(null)
            {
                @Override
                public boolean isComplete()
                {
                    return executions.get() > 0;
                }

                @Override
                public void startElementExecution(JobControlListener listener)
                {
                    executions.incrementAndGet();
                }
            });
            return map;
        }

        @Override
        protected void submitElementTask(WorkflowElementTask task)
        {
            tasks.add(task);
        }
    }
}
