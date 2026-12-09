package ru.biosoft.analysiscore;

/** Admission and metering for a workflow inside a metered analysis task. */
public abstract class WorkflowQuota
{
    private static final ThreadLocal<WorkflowQuota> CURRENT = new ThreadLocal<>();

    public abstract boolean allowsSteps();

    public abstract void setWaiting(boolean waiting);

    /** Wait for a confirmed balance or return false if the enclosing task has ended. */
    public abstract boolean awaitSteps() throws InterruptedException;

    public static WorkflowQuota take()
    {
        WorkflowQuota quota = CURRENT.get();
        CURRENT.remove();
        return quota;
    }

    void runAnalysis(Runnable analysis)
    {
        WorkflowQuota previous = CURRENT.get();
        CURRENT.set(this);
        try
        {
            analysis.run();
        }
        finally
        {
            if( previous == null )
                CURRENT.remove();
            else
                CURRENT.set(previous);
        }
    }
}
