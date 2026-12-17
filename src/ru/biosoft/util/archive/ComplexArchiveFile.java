package ru.biosoft.util.archive;

import java.io.IOException;

/**
 * ArchiveFile which unpacks automatically all supported nested archives
 * @author lan
 */
public class ComplexArchiveFile implements ArchiveFile
{
    private ArchiveFile source;
    private ArchiveFile subFile = null;

    public ComplexArchiveFile(ArchiveFile source)
    {
        this.source = source;
    }

    @Override
    public boolean isValid()
    {
        return source.isValid();
    }

    @Override
    public ArchiveEntry getNextEntry() throws IOException
    {
        ArchiveEntry result = null;
        if(subFile != null)
        {
            result = subFile.getNextEntry();
            if(result != null) return result;
            subFile.close();
        }
        result = source.getNextEntry();
        if(result == null) return null;
        subFile = ArchiveFactory.getArchiveFile(result);
        if(subFile != null)
        {
            subFile = new ComplexArchiveFile(subFile);
            return getNextEntry();
        }
        return result;
    }

    @Override
    public void close()
    {
        if(subFile != null)
            subFile.close();
        if(source != null)
            source.close();
    }

    /**
     * Reports the position of the <b>outermost</b> layer only.
     *
     * The entries returned by {@link #getNextEntry()} come from the innermost archive, but that
     * archive may be reading a decompressed stream of unknown total length - e.g. for a .tar.gz
     * the inner tar counts uncompressed bytes, which run to several times the size of the .tar.gz
     * file on disk. Reporting its position would produce percentages beyond 100 when divided by
     * the size of the source file, so the outer layer - whose counter is bounded by that file -
     * is the only one that can be paired with it.
     */
    @Override
    public long offset()
    {
        return source.offset();
    }

    /**
     * Must stay consistent with {@link #offset()}: both describe the <b>outermost</b> layer, so
     * that {@code offset()/size()} is always a ratio of two counts of the same stream.
     */
    @Override
    public long size()
    {
        return source.size();
    }

}
