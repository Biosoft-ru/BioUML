package biouml.plugins.research.workflow.engine;

import ru.biosoft.analysiscore.WorkflowQuota;

/** Job controls that supply the enclosing analysis task's workflow quota. */
public interface WorkflowQuotaSource
{
    WorkflowQuota getWorkflowQuota();
}
