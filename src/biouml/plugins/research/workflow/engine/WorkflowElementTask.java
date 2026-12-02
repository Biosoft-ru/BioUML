package biouml.plugins.research.workflow.engine;

import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListener;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

import ru.biosoft.access.security.SecurityManager;
import ru.biosoft.access.task.AbstractTask;

/**
 * @author lan
 *
 */
public class WorkflowElementTask extends AbstractTask
{
    private WorkflowElement element;
    private JobControlListener listener;
    private final java.util.function.BooleanSupplier canStart;

    public WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener)
    {
        this(name, element, listener, () -> true);
    }

    WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener,
            java.util.function.BooleanSupplier canStart)
    {
        super("Workflow: "+name+" (user: "+SecurityManager.getSessionUser()+")");
        this.element = element;
        this.listener = listener;
        this.canStart = canStart;
        if(element.getJobControl() != null)
        {
            element.getJobControl().addListener(new JobControlListenerAdapter()
            {
                @Override
                public void jobTerminated(JobControlEvent event)
                {
                    if(event.getStatus() == JobControl.TERMINATED_BY_REQUEST)
                    {
                        stop();
                    }
                }
            });
        }
    }
    
    @Override
    protected void doRun()
    {
        if( canStart.getAsBoolean() )
            element.startElementExecution(listener, canStart);
    }

    @Override
    public double estimateWeight()
    {
        return element.getWeight();
    }
}
