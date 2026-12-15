package biouml.plugins.wdl._test;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.JFrame;
import javax.swing.JPanel;

import com.developmentontheedge.application.ApplicationUtils;

import biouml.model.Diagram;
import biouml.plugins.wdl.cwl.CWLParser;
import biouml.plugins.wdl.diagram.WDLImporter;
import biouml.plugins.wdl.diagram.WDLLayouter;
import biouml.plugins.wdl.diagram.WDLViewBuilder;
import biouml.workbench.diagram.ImageExporter;
import one.util.streamex.StreamEx;
import ru.biosoft.access.DataElementExporterRegistry;
import ru.biosoft.graphics.CompositeView;

public class TestUtil
{
    public static final String TEST_OK = "Ok";
    public static final String TEST_FAILED_OK = "Ok (Failed)";

    public static Diagram generateDiagram(String name, String wdl) throws Exception
    {
        WDLImporter importer = new WDLImporter();
        return importer.generateDiagram( wdl, name, null );
    }

    public static String loadDescription(String name) throws Exception
    {
        URL url = TestWDL.class.getResource( "../test_examples/descriptions/" + name + ".txt" );
        if( url == null )
            return "TBA";

        File file = new File( url.getFile() );
        return ApplicationUtils.readAsString( file );
    }

    public static File loadTestFolder(String name) throws Exception
    {
        URL url = TestWDL.class.getResource( "../test_examples/tests/" + name );
        if( url == null )
            throw new IllegalArgumentException( "No folder exists: " + name );

        return new File( url.getFile() );
    }

    public static String loadWDL(String name) throws Exception
    {
        URL url = TestWDL.class.getResource( "../test_examples/wdl/" + name + ".wdl" );
        if( url == null )
            throw new IllegalArgumentException( "No input file exists: " + name );

        File file = new File( url.getFile() );
        return ApplicationUtils.readAsString( file );
    }

    public static Diagram loadDiagram(String name, String wdl) throws Exception
    {
        return generateDiagram( name, wdl );
    }

    public static void exportImage(File imageFile, Diagram diagram) throws Exception
    {
        ImageExporter imageWriter = new ImageExporter();
        //        File file = new File( imagesDir, diagram.getName() + ".png" );
        Properties properties = new Properties();
        properties.setProperty( DataElementExporterRegistry.FORMAT, "PNG" );
        properties.setProperty( DataElementExporterRegistry.SUFFIX, ".png" );
        imageWriter.init( properties );
        imageWriter.doExport( diagram, imageFile );
    }


    public static Diagram loadDiagram(String name) throws Exception
    {
        return generateDiagram( name, loadWDL( name ) );

    }

    public static Diagram loadDiagramCWL(String name) throws Exception
    {
        URL url = TestWDL.class.getResource( "../test_examples/cwl/" + name + ".cwl" );
        if( url == null )
            throw new IllegalArgumentException( "No input file exists: " + name );

        return new CWLParser().loadDiagram( new File( url.getFile() ), null, name );
    }

    public static void deleteDir(File dir)
    {
        if( dir.isDirectory() )
        {
            for( File f : dir.listFiles() )
                deleteDir( f );
        }
        dir.delete();
    }

    public static String executeProcess(Process process) throws Exception
    {
        CommandRunner r = new CommandRunner( process, new NextFlowResultChecker() );
        Thread thread = new Thread( r );
        thread.start();
        process.waitFor();
        return r.isSuccess() ? TEST_OK : r.getError();
    }

    public static String executeCommand(String[] command) throws Exception
    {
        System.out.println( "Executing command " + StreamEx.of( command ).joining( " " ) );
        Process process = Runtime.getRuntime().exec( command );
        return executeProcess( process );
    }

    private static class CommandRunner implements Runnable
    {
        Process process;
        ResultChecker resultChecker;
        String error = "";
        boolean checked = false;

        public CommandRunner(Process process, ResultChecker resultChecker)
        {
            this.process = process;
            this.resultChecker = resultChecker;
        }

        public String getError()
        {
            return error;
        }

        public boolean isSuccess()
        {
            return error.isEmpty() && checked;
        }

        @Override
        public void run()
        {
            try (BufferedReader input = new BufferedReader( new InputStreamReader( process.getInputStream() ) ))
            {
                checked = resultChecker.check( input );
                error = StreamEx.of( resultChecker.getErrors() ).joining( "\n" );

                // Важно: check() должен дочитывать поток до EOF.
            }
            catch( IOException e )
            {
                error = e.toString();
                e.printStackTrace();
            }
        }
    }

    private static abstract class ResultChecker
    {
        List<String> errors = new ArrayList<>();
        public List<String> getErrors()
        {
            return errors;
        }
        public abstract boolean check(BufferedReader input) throws IOException;
    }

    private static class NextFlowResultChecker extends ResultChecker
    {

        public boolean check(BufferedReader input) throws IOException
        {
            String line = null;
            while( ( line = input.readLine() ) != null )
            {
                System.out.println( line );
                if( line.startsWith( "ERROR" ) /**|| line.startsWith( "WARN" )**/
                        || line.startsWith( "Missing" ) )
                {
                    errors.add( line );
                }
            }
            return errors.isEmpty();
        }
    }

    private static class WDLValidationResultChecker extends ResultChecker
    {
        @Override
        public boolean check(BufferedReader input) throws IOException
        {
            boolean success = false;
            String line;

            while( ( line = input.readLine() ) != null )
            {
                System.out.println( line );

                if( line.startsWith( "Success" ) )
                    success = true;
            }

            return success;
        }
    }

    public static BufferedImage generateImage(Diagram diagram, int width, int height)
    {
        new WDLLayouter().layout( diagram );
        BufferedImage image = new BufferedImage( width, height, BufferedImage.TYPE_INT_ARGB );
        Graphics2D graphics2D = image.createGraphics();
        CompositeView view = new WDLViewBuilder().createDiagramView( diagram, graphics2D );
        view.paint( graphics2D );
        return image;
    }

    public static void showDiagram(Diagram diagram) throws Exception
    {
        int width = 1000;
        int height = 800;
        BufferedImage image = generateImage( diagram, width, height );

        JFrame frame = new JFrame( diagram.getName() );
        frame.setDefaultCloseOperation( JFrame.EXIT_ON_CLOSE );
        ImagePanel panel = new ImagePanel( image );
        frame.setSize( new Dimension( width, height ) );
        frame.add( panel );
        frame.setVisible( true );
    }


    public static class ImagePanel extends JPanel
    {
        private BufferedImage image;

        public ImagePanel(BufferedImage img)
        {
            this.image = img;
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            super.paintComponent( g );
            if( image != null )
                g.drawImage( image, 0, 0, this );
        }
    }


    public static String execute2(String c) throws Exception
    {
        //        String[] command = new String[] {"java", "-jar", womtoolPath, "validate", wdlPath};
        //        String c = "wsl /home/damag/.local/bin/miniwdl check /mnt/c/Users/Damag/wdl/dockstore/new3/downloads/GEMSTONE_Isolates_Illumina_PE_v1.0.4_6877a9/workflows/gemstone/wf_gemstone_isolates.wdl --suppress CommandShellCheck";
        Process process = Runtime.getRuntime().exec( c );
        CommandRunner r = new CommandRunner( process, new MiniWDLValidationResultChecker() );
        System.out.println( "VALIDATING: " + c );

        Thread thread = new Thread( r );
        thread.start();

        int exitCode = process.waitFor();
        thread.join();

        if( exitCode == 0 && r.isSuccess() )
            return TEST_OK;

        return r.getError();
    }

    public static String execute(String c) throws Exception
    {
        Process process = Runtime.getRuntime().exec( c );

        CommandRunner r = new CommandRunner( process, new MiniWDLValidationResultChecker() );

        System.out.println( "VALIDATING: " + c );

        StringBuilder stderr = new StringBuilder();

        Thread stdoutThread = new Thread( r );

        Thread stderrThread = new Thread( () -> {
            try (BufferedReader reader = new BufferedReader( new InputStreamReader( process.getErrorStream() ) ))
            {
                String line;
                while( ( line = reader.readLine() ) != null )
                {
                    System.err.println( line );

                    synchronized( stderr )
                    {
                        stderr.append( line ).append( "\n" );
                    }
                }
            }
            catch( IOException e )
            {
                synchronized( stderr )
                {
                    stderr.append( e.toString() );
                }
            }
        } );

        stdoutThread.start();
        stderrThread.start();

        int exitCode = process.waitFor();

        stdoutThread.join();
        stderrThread.join();

        if( exitCode == 0 && r.isSuccess() )
            return TEST_OK;

        String error = r.getError();

        if( stderr.length() > 0 )
            error += "\n" + stderr;

        if( error.trim().isEmpty() )
            error = "Validation failed with exit code " + exitCode;

        return error;
    }

    private static class MiniWDLValidationResultChecker extends ResultChecker
    {
        @Override
        public boolean check(BufferedReader input) throws IOException
        {
            String line;

            while( ( line = input.readLine() ) != null )
            {
                System.out.println( line );
            }

            return true;
        }
    }

    public static String validateWDL(String wdlPath, String womtoolPath) throws Exception
    {
        String[] command = new String[] {"java", "-jar", womtoolPath, "validate", wdlPath};
        Process process = new ProcessBuilder( command ).redirectErrorStream( true ).start();
        CommandRunner r = new CommandRunner( process, new WDLValidationResultChecker() );

        System.out.println( "VALIDATING: " + StreamEx.of( command ).joining( " " ) );

        Thread thread = new Thread( r );
        thread.start();

        int exitCode = process.waitFor();
        thread.join();

        if( exitCode == 0 && r.isSuccess() )
            return TEST_OK;

        return r.getError();
    }

    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+\"([^\"]+)\"");
    
    /**
     * Returns all imported files (recursively) without parsing this wdl
     */
    public static List<Path> getDependecies(Path path)
    {
        List<Path> result = new ArrayList<Path>();
        try
        {
            List<String> strings = ApplicationUtils.readAsList( path.toFile() );
            for( String str : strings )
            {
                Matcher matcher = IMPORT_PATTERN.matcher( str );

                if( matcher.find() )
                {
                    String depPath = matcher.group( 1 ).replace( '\\', '/' );

                    if( depPath.contains( "://" ) )
                        continue;

                    Path dep = path.getParent().resolve( depPath ).normalize();

                    result.add( dep );
                    result.addAll( getDependecies( dep ) );
                }
            }
        }
        catch( IOException e )
        {
            // TODO Auto-generated catch block
            e.printStackTrace();
        }
        return result;
    }
}
//            List<String> strings = ApplicationUtils.readAsList( path.toFile() );
//
//            for( String str : strings )
//            {
//                if( str.startsWith( "import \"" ) )
//                {
//                    if( str.contains( "://" ) )
//                    {
//                        continue;
//                    }
//                    
//                    String depPath = str.substring( str.indexOf( "\"" ) );
//                    depPath = depPath.substring( depPath.lastIndexOf( "/" ) );
//                    if( depPath.contains( " as" ) )
//                        depPath = depPath.substring( 0, depPath.lastIndexOf( " as " ) );
//
//                    depPath = depPath.replace( "\"", "" );
//
//                    Path filePath = Path.of( depPath );
//                    Path dep = path.getParent().resolve( filePath );
//                    result.add( dep );
//                    result.addAll( getDependecies( dep ) );
//                }
//            }
//        }
//        catch( IOException e )
//        {
//            // TODO Auto-generated catch block
//            e.printStackTrace();
//        }
//
//        return result;
//    }
//}