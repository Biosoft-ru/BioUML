package biouml.plugins.research.workflow.engine;

import java.util.function.BooleanSupplier;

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
    private final BooleanSupplier admit;
    private final BooleanSupplier canStart;

    public WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener)
    {
        this(name, element, listener, JournalRegistry.getCurrentJournal(), () -> true, () -> true);
    }

    WorkflowElementTask(String name, WorkflowElement element, JobControlListener listener, Journal launchJournal,
            BooleanSupplier admit, BooleanSupplier canStart)
    {
        super("Workflow: "+name+" (user: "+SecurityManager.getSessionUser()+")");
        this.element = element;
        this.launchJournal = launchJournal;
        this.listener = listener;
        this.admit = admit;
        this.canStart = canStart;
    }

    @Override
    protected void doRun()
    {
        if( !admit.getAsBoolean() || !canStart.getAsBoolean() )
            return;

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
        try( var scope = JournalRegistry.withJournal(launchJournal) )
        {
            element.startElementExecution(listener, canStart);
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
