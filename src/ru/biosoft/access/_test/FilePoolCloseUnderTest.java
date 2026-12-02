package ru.biosoft.access._test;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

import junit.framework.TestCase;
import ru.biosoft.access.FilePool;
import ru.biosoft.util.TempFiles;

public class FilePoolCloseUnderTest extends TestCase
{
    public void testCloseUnderClosesOnlyHandlesInsideDirectory() throws Exception
    {
        Path root = TempFiles.dir( "file-pool-close-under" ).toPath();
        Path project = Files.createDirectories( root.resolve( "project" ) );
        Path sibling = Files.createDirectories( root.resolve( "project-copy" ) );
        Path insideFile = Files.writeString( project.resolve( "Journal.dat" ), "journal" );
        Path siblingFile = Files.writeString( sibling.resolve( "Journal.dat" ), "copy" );

        String insidePath = insideFile.toAbsolutePath().toString();
        String siblingPath = siblingFile.toAbsolutePath().toString();
        RandomAccessFile insideHandle = FilePool.acquire( insidePath );
        FilePool.release( insidePath, insideHandle );
        RandomAccessFile siblingHandle = FilePool.acquire( siblingPath );
        FilePool.release( siblingPath, siblingHandle );

        FilePool.closeUnder( project );

        try
        {
            insideHandle.length();
            fail( "Pooled handle under the directory must be closed" );
        }
        catch( IOException expected )
        {}

        //a sibling directory sharing the name prefix is not affected: the handle is still pooled
        assertSame( siblingHandle, FilePool.acquire( siblingPath ) );
        siblingHandle.close();

        //a fresh acquire for the closed path returns a working handle
        RandomAccessFile fresh = FilePool.acquire( insidePath );
        try
        {
            assertEquals( "journal".length(), fresh.length() );
        }
        finally
        {
            fresh.close();
        }
    }

    public void testCloseUnderWithoutPooledHandlesDoesNothing() throws Exception
    {
        Path root = TempFiles.dir( "file-pool-close-under-empty" ).toPath();
        FilePool.closeUnder( root );
    }
}
