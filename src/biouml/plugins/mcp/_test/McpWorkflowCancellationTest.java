package biouml.plugins.mcp.support;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.analysiscore.AnalysisJobControl;
import ru.biosoft.analysiscore.WorkflowQuota;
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

    public void testQuotaWaitDrainsRunningStepAndDefersQueuedSteps() throws Exception
    {
        Quota quota = new Quota();
        QuotaWorkflow engine = new QuotaWorkflow();
        var first = engine.addStep();
        var second = engine.addStep();

        var job = initializedJob(engine);
        engine.setWorkflowQuota(quota);
        try
        {
            job.startWorkflow();
            assertEquals(2, engine.queue.size());
            engine.runNext();
            quota.setAvailable(false);

            engine.runNext();
            assertFalse(quota.waiting);
            assertEquals(1, engine.executions.get());
            QuotaWorkflow.Step running = first.listener != null ? first : second;
            running.finish();
            assertTrue(quota.entered.await(5, TimeUnit.SECONDS));
            assertTrue(engine.queue.isEmpty());

            quota.setAvailable(true);
            engine.runNext();
            assertFalse(quota.waiting);
            assertEquals(2, engine.executions.get());
            (running == first ? second : first).finish();
            assertEquals(JobControl.COMPLETED, job.getStatus());
            assertTrue(engine.queue.isEmpty());
        }
        finally
        {
            job.terminate();
        }
    }

    public void testCancelledQuotaWaitCannotScheduleAfterPurchase() throws Exception
    {
        Quota quota = new Quota();
        quota.setAvailable(false);
        QuotaWorkflow engine = new QuotaWorkflow();
        engine.addStep();

        var job = initializedJob(engine);
        engine.setWorkflowQuota(quota);
        try
        {
            job.startWorkflow();
            assertTrue(quota.entered.await(5, TimeUnit.SECONDS));
            job.terminate();
            quota.setAvailable(true);
            Thread waiter = quota.waiter;
            waiter.join(5000);
            assertFalse(waiter.isAlive());
            assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
            assertTrue(engine.queue.isEmpty());
        }
        finally
        {
            job.terminate();
        }
    }

    private static final class Quota extends WorkflowQuota
    {
        final CountDownLatch entered = new CountDownLatch(1);
        volatile boolean available = true;
        volatile boolean waiting;
        volatile Thread waiter;

        @Override
        public boolean allowsSteps()
        {
            return available;
        }

        @Override
        public synchronized boolean awaitSteps() throws InterruptedException
        {
            waiter = Thread.currentThread();
            entered.countDown();
            while( !available )
                wait();
            return true;
        }

        @Override
        public void setWaiting(boolean waiting)
        {
            this.waiting = waiting;
        }

        synchronized void setAvailable(boolean available)
        {
            this.available = available;
            notifyAll();
        }
    }

    private static final class QuotaWorkflow extends WorkflowEngine
    {
        final BlockingQueue<WorkflowElementTask> queue = new LinkedBlockingQueue<>();
        final AtomicInteger executions = new AtomicInteger();
        final ExecutionMap steps = new ExecutionMap();

        final class Step extends WorkflowElement
        {
            private boolean complete;
            private JobControlListener listener;

            Step()
            {
                super(null);
            }

            @Override
            public boolean isComplete()
            {
                return complete;
            }

            @Override
            public void startElementExecution(JobControlListener listener)
            {
                assertNull(this.listener);
                executions.incrementAndGet();
                this.listener = listener;
            }

            void finish()
            {
                complete = true;
                listener.jobTerminated(null);
            }
        }

        Step addStep()
        {
            var step = new Step();
            steps.addElement(step);
            return step;
        }

        @Override
        protected ExecutionMap buildExecutionMap()
        {
            return steps;
        }

        @Override
        protected void submitElementTask(WorkflowElementTask task)
        {
            queue.add(task);
        }

        void runNext() throws InterruptedException
        {
            WorkflowElementTask task = queue.poll(5, TimeUnit.SECONDS);
            assertNotNull(task);
            task.run();
        }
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
