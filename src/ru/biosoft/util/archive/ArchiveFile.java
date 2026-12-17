package ru.biosoft.util.archive;

import java.io.IOException;

/**
 * Interface to read an archive
 * @author lan
 */
public interface ArchiveFile
{
    /**
     * @return true if object in the valid state
     */
    public boolean isValid();
    
    /**
     * Returns next entry or null if no more entries in the archive
     * Calling this method implies that previously returned entries cannot be read anymore
     * @throws IOException
     */
    public ArchiveEntry getNextEntry() throws IOException;

    /**
     * @return current offset in the input stream
     */
    public long offset();

    /**
     * Total size in bytes of the stream this archive reads, i.e. the value {@link #offset()}
     * is measured against. Always use it together with {@link #offset()} - the two are only
     * meaningful as a pair, since different archive layers count different streams
     * (compressed bytes for a zip/gzip layer, uncompressed for a tar layer).
     *
     * @return total size in bytes, or -1 if it is not known in advance
     */
    public long size();
    
    /**
     * Close file and release all associated resources
     */
    public void close();
}
