package biouml.plugins.mcp.support;

import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import ru.biosoft.access.security.biostore.AnalysisQuotaClient;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

final class McpAnalysisUsage extends JobControlListenerAdapter implements AutoCloseable
{
    static final String METERED = "mcpAnalysisUsageMetered";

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
    private final String user;
    private final String taskId = UUID.randomUUID().toString();
    private JobControl job;
    private long sequence = 1;
    private long reportedSeconds;
    private long elapsedNanos;
    private long startedAt;
    private boolean running;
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

    McpAnalysisUsage(UsageReporter reporter, String user, JobControl job)
    {
        this.reporter = reporter;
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
        if( closed || running )
            return;
        running = true;
        startedAt = System.nanoTime();
        if( timer == null )
            timer = REPORTER.scheduleWithFixedDelay(this::report, 60, 60, TimeUnit.SECONDS);
    }

    private synchronized void pause()
    {
        if( running )
        {
            elapsedNanos += System.nanoTime() - startedAt;
            running = false;
        }
    }

    @Override
    public void jobStarted(JobControlEvent event)
    {
        start();
    }

    @Override
    public void jobResumed(JobControlEvent event)
    {
        start();
    }

    @Override
    public void jobPaused(JobControlEvent event)
    {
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

    private void report()
    {
        synchronized( this )
        {
            if( sending || timer == null || (retryDelaySeconds != 0 && System.nanoTime() - retryAtNanos < 0) )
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
                        long nanos = elapsedNanos + (running ? System.nanoTime() - startedAt : 0);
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
                        retryAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(retryDelaySeconds);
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
