package biouml.plugins.research.workflow.engine;

import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListener;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

import ru.biosoft.access.security.SecurityManager;
import ru.biosoft.access.task.AbstractTask;
import ru.biosoft.journal.Journal;
import ru.biosoft.journal.JournalRegistry;

/**
 * @author lan
 *
 */
public class WorkflowElementTask extends AbstractTask
{
    private final WorkflowElement element;
    private final Journal launchJournal;
    private final JobControlListener listener;

    public WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener)
    {
        this(name, element, listener, JournalRegistry.getCurrentJournal());
    }

    WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener, Journal launchJournal)
    {
        super("Workflow: "+name+" (user: "+SecurityManager.getSessionUser()+")");
        this.element = element;
        this.launchJournal = launchJournal;
        this.listener = listener;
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
        try( var scope = JournalRegistry.withJournal(launchJournal) )
        {
            element.startElementExecution(listener);
        }
    }

    @Override
    public double estimateWeight()
    {
        // Cycle weights evaluate variables and build child execution maps before submission.
        try( var scope = JournalRegistry.withJournal(launchJournal) )
        {
            return element.getWeight();
        }
    }
}
