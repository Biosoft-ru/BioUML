package biouml.plugins.wdl.nextflow;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

import biouml.model.Diagram;
import biouml.plugins.wdl.WorkflowTextGenerator;
import biouml.plugins.wdl.WorkflowVelocityHelper;

public class NextFlowGenerator extends WorkflowTextGenerator
{
    private static String TEMPLATE_PATH = "resources/nextflow.vm";
    private static String TEMPLATE_NAME = "Nextflow template";
    private boolean isEntryWorkflow = true;
    private String publishDir = "";
    private NextflowSettings settings = null;
    private String resultPath = "";
    private Map<String, Diagram> allDiagrams = null;
    private Path wdlFile;
    private Path nextflowFile;

    public void setAllDiagrams(Map<String, Diagram> diagrams)
    {
        this.allDiagrams = diagrams;
    }

    public NextFlowGenerator()
    {
        this.isEntryWorkflow = true;
    }

    public NextFlowGenerator(boolean isEntryWorkflow)
    {
        this.isEntryWorkflow = isEntryWorkflow;
    }

    public void setNextflowSettings(NextflowSettings settings)
    {
        this.settings = settings;
    }

    public void setPublishDir(String publishDir)
    {
        this.publishDir = publishDir;
    }

    /**
     * Sets the original WDL file and the generated Nextflow entry script.
     * The paths must be supplied before generate() is called.
     */
    public void setWdlSourcePaths(Path wdlFile, Path nextflowFile)
    {
        this.wdlFile = Objects.requireNonNull( wdlFile );
        this.nextflowFile = Objects.requireNonNull( nextflowFile );
    }

    @Override
    public String getTemplateName()
    {
        return TEMPLATE_NAME;
    }

    @Override
    public String getTemplatePath()
    {
        return TEMPLATE_PATH;
    }

    @Override
    public WorkflowVelocityHelper getVelocityHelper(Diagram diagram)
    {
        NextFlowVelocityHelper helper = new NextFlowVelocityHelper( diagram, isEntryWorkflow );
        helper.setSettings( settings );
        helper.setResultPath( resultPath );
        helper.setAllDiagrams( allDiagrams );
        if( wdlFile != null && nextflowFile != null )
            helper.setWdlSourcePaths( wdlFile, nextflowFile );
        return helper;
    }

    @Override
    public Diagram preprocess(Diagram diagram) throws Exception
    {
        NextFlowPreprocessor preprocessor = new NextFlowPreprocessor();
        preprocessor.setAllDiagrams( allDiagrams );
        preprocessor.setPublishDir( publishDir );
        return preprocessor.preprocess( diagram );
    }

    public void setResultPath(String resultPath)
    {
        this.resultPath = resultPath;
    }
}
