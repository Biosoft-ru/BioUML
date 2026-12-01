package biouml.plugins.mcp.support;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import biouml.plugins.research.workflow.RunWorkflowAnalysis;
import biouml.plugins.research.workflow.WorkflowDiagramType;
import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.access.core.CollectionFactory;
import ru.biosoft.access.core.DataElement;
import ru.biosoft.access.core.VectorDataCollection;
import ru.biosoft.access.security.biostore.AnalysisQuotaClient;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.jobcontrol.JobControlEvent;
import ru.biosoft.jobcontrol.JobControlListenerAdapter;

public class McpNestedWorkflowUsageTest extends AbstractBioUMLTest
{
    private record Report(long sequence, boolean last) {}

    public void testCancelBeforeChildAttachmentFinalizesUsage() throws Exception
    {
        VectorDataCollection<DataElement> root = new VectorDataCollection<>("mcp-nested-usage-test");
        CollectionFactory.registerRoot(root);
        try
        {
            var diagram = new WorkflowDiagramType().createDiagram(root, "workflow", null);
            root.put(diagram);
            var analysis = new RunWorkflowAnalysis(null, "nested workflow");
            analysis.getParameters().setWorkflowPath(diagram.getCompletePath());
            var job = analysis.getJobControl();
            var reports = new LinkedBlockingQueue<Report>();
            AtomicInteger endings = new AtomicInteger();

            try( var usage = new McpAnalysisUsage((user, taskId, sequence, seconds, last) -> {
                reports.add(new Report(sequence, last));
                return AnalysisQuotaClient.UsageResult.ACKNOWLEDGED;
            }, "test-user", job) )
            {
                job.addListener(new JobControlListenerAdapter()
                {
                    @Override
                    public void jobStarted(JobControlEvent event)
                    {
                        job.terminate();
                    }

                    @Override
                    public void jobTerminated(JobControlEvent event)
                    {
                        endings.incrementAndGet();
                    }
                });

                job.run();
                assertEquals(JobControl.TERMINATED_BY_REQUEST, job.getStatus());
                assertEquals(1, endings.get());
                // Assert before close() so the report must come from the job listener.
                assertEquals(new Report(1, true), reports.poll(5, TimeUnit.SECONDS));
            }
        }
        finally
        {
            CollectionFactory.unregisterRoot(root);
        }
    }
}
