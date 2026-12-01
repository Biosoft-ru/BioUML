package biouml.plugins.mcp.support;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.jobcontrol.JobControl;
import biouml.plugins.research.workflow.WorkflowDiagramType;
import biouml.plugins.research.workflow.engine.WorkflowEngine;

public class McpWorkflowCancellationTest extends AbstractBioUMLTest
{
    public void testCancelBeforeStartLeavesCancelledJobAndSchedulesNothing() throws Exception
    {
        AtomicInteger scheduled = new AtomicInteger();
        WorkflowEngine engine = new WorkflowEngine()
        {
            @Override
            protected void runAvailableAnalysis()
            {
                scheduled.incrementAndGet();
                super.runAvailableAnalysis();
            }
        };
        var job = initializedJob(engine);

        assertEquals(JobControl.CREATED, job.getStatus());
        job.terminate();
        job.startWorkflow();

        assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
        assertEquals(0, scheduled.get());
    }

    public void testCancelDoesNotWaitForSchedulingToReturn() throws Exception
    {
        CountDownLatch scheduling = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WorkflowEngine engine = new WorkflowEngine()
        {
            @Override
            protected void runAvailableAnalysis()
            {
                scheduling.countDown();
                try
                {
                    if( !release.await(10, TimeUnit.SECONDS) )
                        throw new AssertionError("Timed out waiting to resume scheduling");
                }
                catch( InterruptedException e )
                {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                super.runAvailableAnalysis();
            }
        };
        var job = initializedJob(engine);
        FutureTask<Void> start = new FutureTask<>(job::startWorkflow, null);
        FutureTask<Void> cancel = new FutureTask<>(job::terminate, null);
        new Thread(start, "workflow-start-test").start();
        try
        {
            assertTrue(scheduling.await(5, TimeUnit.SECONDS));
            new Thread(cancel, "workflow-cancel-test").start();
            cancel.get(5, TimeUnit.SECONDS);
            assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
        }
        finally
        {
            release.countDown();
        }
        start.get(5, TimeUnit.SECONDS);
        assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
    }

    private static McpWorkflowSupport.WorkflowJobControl initializedJob(WorkflowEngine engine) throws Exception
    {
        var diagram = new WorkflowDiagramType().createDiagram(null, "workflow", null);
        engine.setWorkflow(diagram);
        var job = new McpWorkflowSupport.WorkflowJobControl(engine);
        engine.setJobControl(job);
        engine.initWorkflow();
        return job;
    }
}
