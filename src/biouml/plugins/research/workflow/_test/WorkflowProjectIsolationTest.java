package biouml.plugins.research.workflow;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.developmentontheedge.beans.DynamicProperty;

import biouml.model.Node;
import biouml.plugins.research.DataCollectionJournal;
import biouml.plugins.research.workflow.engine.WorkflowElement;
import biouml.plugins.research.workflow.engine.WorkflowElementTask;
import biouml.plugins.research.workflow.engine.WorkflowEngine;
import biouml.standard.type.Stub;
import ru.biosoft.access._test.AbstractBioUMLTest;
import ru.biosoft.access.core.CollectionFactory;
import ru.biosoft.access.core.DataElement;
import ru.biosoft.access.core.VectorDataCollection;
import ru.biosoft.jobcontrol.JobControlListener;
import ru.biosoft.journal.Journal;
import ru.biosoft.journal.JournalRegistry;

public class WorkflowProjectIsolationTest extends AbstractBioUMLTest
{
    private final VectorDataCollection<DataElement> root = new VectorDataCollection<>("workflowIsolation");

    private static VectorDataCollection<DataElement> folder(VectorDataCollection<DataElement> parent, String name) throws Exception
    {
        var child = new VectorDataCollection<DataElement>(name, DataElement.class, parent);
        parent.put(child);
        return child;
    }

    public void testSwitchBeforeSchedulingAndCancellation() throws Exception
    {
        CollectionFactory.registerRoot(root);
        try
        {
            var a = folder(root, "A");
            var b = folder(root, "B");
            var tmpA = folder(a, "tmp");
            var tmpB = folder(b, "tmp");
            folder(tmpA, "intermediate");
            folder(tmpB, "intermediate");
            Journal launch = new DataCollectionJournal(folder(a, "Journal"));
            Journal other = new DataCollectionJournal(folder(b, "Journal"));
            var engine = new QueuedEngine();
            try( var scope = JournalRegistry.withJournal(launch) )
            {
                engine.initWorkflow();
            }
            try( var scope = JournalRegistry.withJournal(other) )
            {
                engine.runStep();
                assertSame(launch, engine.weighed);
                assertSame(launch, engine.observed);
                assertSame(other, JournalRegistry.getCurrentJournal());
                engine.stop();
                assertFalse(tmpA.contains("intermediate"));
                assertTrue(tmpB.contains("intermediate"));
                assertSame(other, JournalRegistry.getCurrentJournal());
            }
        }
        finally
        {
            CollectionFactory.unregisterRoot(root);
        }
    }

    public void testHeadlessRunDoesNotAdoptLaterJournal() throws Exception
    {
        var engine = new QueuedEngine();
        try( var scope = JournalRegistry.withJournal(null) )
        {
            engine.initWorkflow();
        }
        Journal later = new DataCollectionJournal(root);
        try( var scope = JournalRegistry.withJournal(later) )
        {
            engine.runStep();
            assertNull(engine.observed);
            assertSame(later, JournalRegistry.getCurrentJournal());
        }
    }

    private static class QueuedEngine extends WorkflowEngine
    {
        private WorkflowElementTask task;
        private Journal observed;
        private Journal weighed;

        QueuedEngine() throws Exception
        {
            setWorkflow(new WorkflowDiagramType().createDiagram(null, "test", null));
        }

        void runStep() throws Exception
        {
            scheduleElementExecution(new WorkflowElement(null)
            {
                @Override
                public double getWeight()
                {
                    weighed = JournalRegistry.getCurrentJournal();
                    return 1;
                }

                @Override
                public boolean isComplete()
                {
                    return false;
                }

                @Override
                public void startElementExecution(JobControlListener listener)
                {
                    observed = JournalRegistry.getCurrentJournal();
                }
            }, this);
            task.estimateWeight();
            Journal current = JournalRegistry.getCurrentJournal();
            var worker = new FutureTask<>(() -> {
                try( var scope = JournalRegistry.withJournal(current) )
                {
                    task.run();
                    return JournalRegistry.getCurrentJournal();
                }
            });
            new Thread(worker, "workflow-project-test").start();
            assertSame(current, worker.get(5, TimeUnit.SECONDS));
            Node node = new Node(workflow, new Stub(null, "step", "stub"));
            node.getAttributes().add(new DynamicProperty(EDGE_TMP_VALUE_PROPERTY, String.class, "intermediate"));
            workflow.put(node);
        }

        @Override
        protected void submitElementTask(WorkflowElementTask task)
        {
            this.task = task;
        }
    }
}
