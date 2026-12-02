package biouml.plugins.mcp.support;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.analysiscore.AnalysisJobControl;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlListener;
import biouml.plugins.research.workflow.WorkflowDiagramType;
import biouml.plugins.research.workflow.engine.WorkflowEngine;
import biouml.plugins.research.workflow.engine.ExecutionMap;
import biouml.plugins.research.workflow.engine.WorkflowElement;
import biouml.plugins.research.workflow.engine.WorkflowElementTask;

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

    public void testCancelWhileSelectingStepPreventsSubmission() throws Exception
    {
        CountDownLatch selecting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();
        WorkflowElement step = step(executions);
        AtomicInteger submissions = new AtomicInteger();
        WorkflowEngine engine = new WorkflowEngine()
        {
            @Override
            protected ExecutionMap buildExecutionMap()
            {
                ExecutionMap map = new ExecutionMap()
                {
                    @Override
                    public WorkflowElement getAvailableElement()
                    {
                        selecting.countDown();
                        await(release);
                        return super.getAvailableElement();
                    }
                };
                map.addElement(step);
                return map;
            }

            @Override
            protected void submitElementTask(WorkflowElementTask task)
            {
                submissions.incrementAndGet();
                task.run();
            }
        };
        var job = initializedJob(engine);
        FutureTask<Void> start = new FutureTask<>(job::startWorkflow, null);
        new Thread(start, "workflow-selection-test").start();
        try
        {
            assertTrue(selecting.await(5, TimeUnit.SECONDS));
            job.terminate();
        }
        finally
        {
            release.countDown();
        }
        start.get(5, TimeUnit.SECONDS);
        assertEquals(0, submissions.get());
        assertEquals(0, executions.get());
        assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
    }

    public void testQueuedStepCannotExecuteAfterCancellation() throws Exception
    {
        AtomicInteger executions = new AtomicInteger();
        WorkflowElement step = step(executions);
        AtomicReference<WorkflowElementTask> queued = new AtomicReference<>();
        WorkflowEngine engine = new WorkflowEngine()
        {
            @Override
            protected ExecutionMap buildExecutionMap()
            {
                ExecutionMap map = new ExecutionMap();
                map.addElement(step);
                return map;
            }

            @Override
            protected void submitElementTask(WorkflowElementTask task)
            {
                queued.set(task);
            }
        };
        var job = initializedJob(engine);
        job.startWorkflow();
        assertNotNull(queued.get());
        job.terminate();
        queued.get().run();
        assertEquals(0, executions.get());
        assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
    }

    public void testAnalysisJobCannotEnterBodyAfterCancellationBeforeBegin() throws Exception
    {
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger executions = new AtomicInteger();
        CountDownLatch entering = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AnalysisJobControl analysis = new AnalysisJobControl(null)
        {
            @Override
            public void begin()
            {
                entering.countDown();
                await(release);
                super.begin();
            }

            @Override
            protected void doRun()
            {
                executions.incrementAndGet();
            }
        };
        FutureTask<Void> run = new FutureTask<>(() -> analysis.runWorkflowStep(allowed::get), null);
        new Thread(run, "workflow-analysis-start-test").start();
        try
        {
            assertTrue(entering.await(5, TimeUnit.SECONDS));
            allowed.set(false);
            analysis.terminate();
        }
        finally
        {
            release.countDown();
        }
        run.get(5, TimeUnit.SECONDS);
        assertEquals(0, executions.get());
    }

    public void testPauseInvalidatesQueuedStepEvenAfterResume() throws Exception
    {
        AtomicInteger executions = new AtomicInteger();
        WorkflowElement step = step(executions);
        java.util.List<WorkflowElementTask> queued = new java.util.ArrayList<>();
        WorkflowEngine engine = new WorkflowEngine()
        {
            @Override
            protected ExecutionMap buildExecutionMap()
            {
                ExecutionMap map = new ExecutionMap();
                map.addElement(step);
                return map;
            }

            @Override
            protected void submitElementTask(WorkflowElementTask task)
            {
                queued.add(task);
            }
        };
        var job = initializedJob(engine);
        job.startWorkflow();
        assertEquals(1, queued.size());
        job.pause();
        assertEquals(JobControl.PAUSED, job.getStatus());
        job.resume();
        assertEquals(2, queued.size());
        queued.get(0).run();
        assertEquals(0, executions.get());
        queued.get(1).run();
        assertEquals(1, executions.get());
    }

    private static WorkflowElement step(AtomicInteger executions)
    {
        return new WorkflowElement(null)
        {
            @Override
            public boolean isComplete()
            {
                return executions.get() != 0;
            }

            @Override
            public void startElementExecution(JobControlListener listener)
            {
                executions.incrementAndGet();
            }
        };
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        }
        catch( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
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
