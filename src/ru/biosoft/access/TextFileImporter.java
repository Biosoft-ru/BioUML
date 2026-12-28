
package ru.biosoft.access;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.developmentontheedge.application.ApplicationUtils;

import ru.biosoft.access.core.DataCollection;
import ru.biosoft.access.core.DataElement;
import ru.biosoft.access.core.TextDataElement;
import ru.biosoft.jobcontrol.JobControl;
import ru.biosoft.table.TableDataCollection;

/**
 * @author anna
 *
 */
public class TextFileImporter extends FileImporter
{
    @Override
    public int accept(DataCollection parent, File file)
    {
        if( parent == null || !parent.isMutable() || !DataCollectionUtils.isAcceptable(parent, TextDataElement.class) )
            return ACCEPT_UNSUPPORTED;
        if( file == null )
            return ACCEPT_HIGH_PRIORITY;
        if( isTextFile(file) )
        {
            /*if( super.accept(parent, file) == ACCEPT_UNSUPPORTED )
                return ACCEPT_UNSUPPORTED;*/
            if( file.getName().toLowerCase().endsWith(".txt") )
            {
                // delimited tables are usually stored as .txt: defer them to TableCSVImporter,
                // but only if the collection can actually hold tables
                if( DataCollectionUtils.isAcceptable( parent, TableDataCollection.class ) && isDelimitedTable( file ) )
                    return ACCEPT_LOWEST_PRIORITY;
                // otherwise HIGH, like .log/.info: content-based importers (CSV/Track) sniff plain text
                // at MEDIUM or lower, and a tie would let them win for e.g. "Hello, Alice!"
                return ACCEPT_HIGH_PRIORITY;
            }
            if( file.getName().endsWith(".log") || file.getName().endsWith(".info") )
                return ACCEPT_HIGH_PRIORITY;
            return ACCEPT_LOWEST_PRIORITY;
        }
        return ACCEPT_UNSUPPORTED;
    }

    /**
     * True if the file looks like a delimited table: within the first 20 lines
     * (the same sniffing window as the other content-based importers) there are
     * at least two non-empty lines separated by tabs or commas, with a similar
     * number of columns. Prose with scattered commas is not a table.
     */
    public static boolean isDelimitedTable(File file)
    {
        List<Integer> tabColumns = new ArrayList<>();
        List<Integer> commaColumns = new ArrayList<>();
        try( BufferedReader reader = ApplicationUtils.utfReader( file ) )
        {
            String line;
            for( int i = 0; i < 20 && ( line = reader.readLine() ) != null; i++ )
            {
                if( line.trim().isEmpty() )
                    continue;
                int tabs = countChar( line, '\t' );
                if( tabs > 0 )
                    tabColumns.add( tabs + 1 );
                else
                {
                    int commas = countChar( line, ',' );
                    if( commas > 0 )
                        commaColumns.add( commas + 1 );
                }
            }
        }
        catch( Exception e )
        {
            return false;
        }
        return isSimilarColumnCounts( tabColumns ) || isSimilarColumnCounts( commaColumns );
    }

    private static int countChar(String line, char ch)
    {
        int count = 0;
        for( int i = 0; i < line.length(); i++ )
        {
            if( line.charAt( i ) == ch )
                count++;
        }
        return count;
    }

    private static boolean isSimilarColumnCounts(List<Integer> columns)
    {
        if( columns.size() < 2 )
            return false;
        int min = Collections.min( columns );
        int max = Collections.max( columns );
        // allow a trailing empty field here and there
        return max - min <= 1;
    }

    @Override
    public Class<? extends DataElement> getResultType()
    {
        return TextDataElement.class;
    }
    
    @Override
    protected DataElement createElement(DataCollection parent, String name, File file, JobControl jobControl) throws IOException
    {
        String data = ApplicationUtils.readAsString(file);
        return new TextDataElement(name, parent, data);
    }
}
