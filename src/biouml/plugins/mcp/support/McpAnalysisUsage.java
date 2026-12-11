package biouml.plugins.mcp.support;

import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import ru.biosoft.access.security.biostore.AnalysisQuotaClient;
import ru.biosoft.analysiscore.AnalysisTask;
import ru.biosoft.analysiscore.WorkflowQuota;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

final class McpAnalysisUsage extends JobControlListenerAdapter implements AutoCloseable
{
    static final String METERED = "mcpAnalysisUsageMetered";
    static final String WORKFLOW_QUOTA = "mcpWorkflowQuota";

    private static final Logger LOG = Logger.getLogger(McpAnalysisUsage.class.getName());

    private static final ScheduledThreadPoolExecutor REPORTER = new ScheduledThreadPoolExecutor(2, runnable -> {
        Thread thread = new Thread(runnable, "mcp-analysis-usage");
        thread.setDaemon(true);
        return thread;
    });

    static
    {
        REPORTER.setRemoveOnCancelPolicy(true);
    }

    private record Report(long seconds, boolean last) {}

    @FunctionalInterface
    interface UsageReporter
    {
        AnalysisQuotaClient.UsageResult report(String user, String taskId, long sequence, long seconds, boolean last);
    }

    private final UsageReporter reporter;
    private final LongSupplier nanoTime;
    private final String user;
    private final String taskId = UUID.randomUUID().toString();
    private JobControl job;
    private long sequence = 1;
    private long reportedSeconds;
    private long elapsedNanos;
    private long startedAt;
    private boolean running;
    private boolean jobPaused;
    private QuotaGate workflowQuota;
    private boolean closed;
    private boolean sending;
    private long retryAtNanos;
    private long retryDelaySeconds;
    private Report pending;
    private ScheduledFuture<?> timer;

    static McpAnalysisUsage track(JobControl job)
    {
        String user = McpRequestContext.getAuthenticatedUser();
        AnalysisQuotaClient client = McpAnalysisQuota.client();
        return new McpAnalysisUsage(client == null ? null : client::reportUsage, user, job);
    }

    static McpAnalysisUsage trackTask(ru.biosoft.tasks.TaskInfo task)
    {
        McpAnalysisUsage usage = track(task.getJobControl());
        if( usage.reporter != null )
            task.setTransient(METERED, Boolean.TRUE);
        return usage;
    }

    WorkflowQuota enableWorkflowQuota(ru.biosoft.tasks.TaskInfo task)
    {
        AnalysisQuotaClient client = McpAnalysisQuota.client();
        if( reporter == null || client == null )
            return null;
        QuotaGate gate = createWorkflowQuota(() -> client.getQuotaForStatus(user));
        task.setTransient(WORKFLOW_QUOTA, gate);
        if( task.getTask() instanceof AnalysisTask analysis )
            analysis.setWorkflowQuota(gate);
        return gate;
    }

    QuotaGate createWorkflowQuota(Supplier<AnalysisQuotaClient.Quota> lookup)
    {
        workflowQuota = new QuotaGate(lookup);
        return workflowQuota;
    }

    final class QuotaGate extends WorkflowQuota
    {
        private final Supplier<AnalysisQuotaClient.Quota> lookup;
        private volatile AnalysisQuotaClient.Quota exhausted;
        private volatile boolean waiting;
        private volatile boolean attached;

        QuotaGate(Supplier<AnalysisQuotaClient.Quota> lookup)
        {
            this.lookup = lookup;
        }

        @Override
        public boolean allowsSteps()
        {
            attached = true;
            return exhausted == null;
        }

        @Override
        public boolean awaitSteps() throws InterruptedException
        {
            synchronized( McpAnalysisUsage.this )
            {
                while( !closed && exhausted != null )
                    McpAnalysisUsage.this.wait();
                return !closed;
            }
        }

        @Override
        public void setWaiting(boolean waiting)
        {
            synchronized( McpAnalysisUsage.this )
            {
                this.waiting = waiting;
                if( waiting )
                {
                    pause();
                    REPORTER.execute(McpAnalysisUsage.this::report);
                }
                else if( !jobPaused )
                    start();
            }
        }

        boolean isWaiting()
        {
            return waiting;
        }

        AnalysisQuotaClient.Quota exhaustedQuota()
        {
            return exhausted;
        }

        void refresh()
        {
            if( !attached )
                return;
            AnalysisQuotaClient.Quota quota = lookup.get();
            // Once suspended, resume only on an explicit result from BioStore.
            if( quota != null )
            {
                synchronized( McpAnalysisUsage.this )
                {
                    if( closed )
                        return;
                    exhausted = !quota.unlimited() && quota.exhausted() ? quota : null;
                    McpAnalysisUsage.this.notifyAll();
                }
            }
        }
    }

    void tick()
    {
        try
        {
            report();
        }
        catch( RuntimeException e )
        {
            LOG.log(Level.WARNING, "Analysis usage reporting failed: {0}", e.getClass().getSimpleName());
        }
        try
        {
            if( workflowQuota != null )
                workflowQuota.refresh();
        }
        catch( RuntimeException e )
        {
            LOG.log(Level.WARNING, "Workflow quota refresh failed: {0}", e.getClass().getSimpleName());
        }
    }

    McpAnalysisUsage(UsageReporter reporter, String user, JobControl job)
    {
        this(reporter, user, job, System::nanoTime);
    }

    McpAnalysisUsage(UsageReporter reporter, String user, JobControl job, LongSupplier nanoTime)
    {
        this.reporter = reporter;
        this.nanoTime = nanoTime;
        this.user = user;
        this.job = job;
        if( reporter == null )
            return;
        if( job == null )
            start();
        else
            job.addListener(this);
    }

    private synchronized void start()
    {
        if( closed || running || jobPaused || ( workflowQuota != null && workflowQuota.isWaiting() ) )
            return;
        running = true;
        startedAt = nanoTime.getAsLong();
        if( timer == null )
            timer = REPORTER.scheduleWithFixedDelay(this::tick, 60, 60, TimeUnit.SECONDS);
    }

    private synchronized void pause()
    {
        if( running )
        {
            elapsedNanos += nanoTime.getAsLong() - startedAt;
            running = false;
        }
    }

    @Override
    public void jobStarted(JobControlEvent event)
    {
        start();
    }

    @Override
    public synchronized void jobResumed(JobControlEvent event)
    {
        jobPaused = false;
        start();
    }

    @Override
    public synchronized void jobPaused(JobControlEvent event)
    {
        jobPaused = true;
        pause();
    }

    @Override
    public void jobTerminated(JobControlEvent event)
    {
        close();
    }

    @Override
    public void close()
    {
        JobControl attached;
        boolean started;
        synchronized( this )
        {
            if( closed || reporter == null )
                return;
            closed = true;
            if( workflowQuota != null )
                workflowQuota.waiting = false;
            notifyAll();
            pause();
            attached = job;
            job = null;
            started = timer != null;
        }
        if( attached != null )
            attached.removeListener(this);
        if( started )
            REPORTER.execute(this::report);
    }

    void report()
    {
        synchronized( this )
        {
            if( sending || timer == null || (retryDelaySeconds != 0 && nanoTime.getAsLong() - retryAtNanos < 0) )
                return;
            sending = true;
        }
        try
        {
            while( true )
            {
                Report next;
                synchronized( this )
                {
                    if( pending == null )
                    {
                        long nanos = elapsedNanos + (running ? nanoTime.getAsLong() - startedAt : 0);
                        long remaining = TimeUnit.NANOSECONDS.toSeconds(nanos) - reportedSeconds;
                        if( remaining == 0 && !closed )
                            return;
                        pending = new Report(Math.min(remaining, 86400), closed && remaining <= 86400);
                    }
                    next = pending;
                }
                var result = reporter.report(user, taskId, sequence, next.seconds(), next.last());
                synchronized( this )
                {
                    if( result != AnalysisQuotaClient.UsageResult.ACKNOWLEDGED )
                    {
                        if( result == AnalysisQuotaClient.UsageResult.UNAUTHORIZED )
                            retryDelaySeconds = 600;
                        else
                            retryDelaySeconds = retryDelaySeconds == 0 ? 30 : Math.min(600, retryDelaySeconds * 2);
                        retryAtNanos = nanoTime.getAsLong() + TimeUnit.SECONDS.toNanos(retryDelaySeconds);
                        return;
                    }
                    retryDelaySeconds = 0;
                    sequence++;
                    reportedSeconds += next.seconds();
                    pending = null;
                    if( next.last() )
                    {
                        timer.cancel(false);
                        timer = null;
                        return;
                    }
                    if( !closed )
                        return;
                }
            }
        }
        finally
        {
            synchronized( this )
            {
                sending = false;
            }
        }
    }
}
