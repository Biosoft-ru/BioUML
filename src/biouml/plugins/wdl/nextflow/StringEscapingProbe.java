package biouml.plugins.wdl.nextflow;

public class StringEscapingProbe
{
    private static String escapeNextflowStringLiterals(String expression)
    {
        if( expression == null || expression.isEmpty() )
            return expression;

        StringBuilder result = new StringBuilder();
        int index = 0;
        while( index < expression.length() )
        {
            char c = expression.charAt( index );
            if( c == '"' || c == '\'' )
                index = appendEscapedStringLiteral( expression, index, result );
            else
            {
                result.append( c );
                index++;
            }
        }
        return result.toString();
    }

    private static int appendEscapedStringLiteral(String text, int start, StringBuilder result)
    {
        char quote = text.charAt( start );
        result.append( quote );
        int index = start + 1;

        while( index < text.length() )
        {
            char c = text.charAt( index );

            if( c == '\\' )
            {
                int end = index;
                while( end < text.length() && text.charAt( end ) == '\\' )
                    end++;

                int count = end - index;
                if( end < text.length() && count % 2 != 0 )
                {
                    char next = text.charAt( end );

                    if( "btnfru\\\"'$".indexOf( next ) >= 0 || next == '\n' || next == '\r' )
                    {
                        result.append( "\\".repeat( count ) ).append( next );
                        index = end + 1;
                        continue;
                    }

                    // The old WDL regex normalization treated three backslashes
                    // before a dot as two. Retain this compatibility rule.
                    if( next == '.' && count > 1 )
                        count--;
                    else
                        count++;

                    // A loose WDL escape such as \. or \[ must be represented
                    // as an escaped backslash in a Groovy string.
                }

                result.append( "\\".repeat( count ) );
                index = end;
                continue;
            }

            if( c == quote )
            {
                result.append( c );
                return index + 1;
            }

            if( quote == '"' && ( c == '$' || c == '~' ) && index + 1 < text.length() && text.charAt( index + 1 ) == '{' )
            {
                int end = findPlaceholderEnd( text, index );
                if( end < 0 )
                    throw new IllegalArgumentException( "Unclosed string interpolation: " + text );

                result.append( text, index, index + 2 );
                result.append( escapeNextflowStringLiterals( text.substring( index + 2, end ) ) );
                result.append( '}' );
                index = end + 1;
                continue;
            }

            // A dollar sign reached here is literal and has not already
            // been escaped by an odd number of backslashes.
            if( c == '$' && quote == '"' )
                result.append( '\\' );

            result.append( c );
            index++;
        }
        return index;
    }

    private static int findPlaceholderEnd(String text, int start)
    {
        int depth = 1;

        boolean insideSingleQuotedString = false;
        boolean insideDoubleQuotedString = false;
        boolean escaped = false;

        for( int index = start + 2; index < text.length(); index++ )
        {
            char current = text.charAt( index );

            if( insideSingleQuotedString || insideDoubleQuotedString )
            {
                if( escaped )
                {
                    escaped = false;
                    continue;
                }

                if( current == '\\' )
                {
                    escaped = true;
                    continue;
                }

                if( insideSingleQuotedString && current == '\'' )
                {
                    insideSingleQuotedString = false;
                }
                else if( insideDoubleQuotedString && current == '"' )
                {
                    insideDoubleQuotedString = false;
                }

                continue;
            }

            if( current == '\'' )
            {
                insideSingleQuotedString = true;
                continue;
            }

            if( current == '"' )
            {
                insideDoubleQuotedString = true;
                continue;
            }

            if( current == '{' )
            {
                depth++;
            }
            else if( current == '}' )
            {
                depth--;

                if( depth == 0 )
                {
                    return index;
                }
            }
        }

        return -1;
    }


    public static void main(String[] args)
    {
        String[][] cases = {{"\"prefix 'quoted'$\"", "\"prefix 'quoted'\\$\""},
                {"\"\\\\$r:\\\\$a:\\\\$1:\\\\$2\"", "\"\\\\\\$r:\\\\\\$a:\\\\\\$1:\\\\\\$2\""},
                {"\"$r:$a:$1:$2\"", "\"\\$r:\\$a:\\$1:\\$2\""}, {"sub_wdl(directory, \"/$\", \"\")", "sub_wdl(directory, \"/\\$\", \"\")"},
                {"\"\\\\.bam$\"", "\"\\\\.bam\\$\""}, {"\"\\.bam(?!.{1,})\"", "\"\\\\.bam(?!.{1,})\""},
                {"\"\\\\\\.bam$\"", "\"\\\\.bam\\$\""}, {"\"[!$\\[\\]{}]\"", "\"[!\\$\\\\[\\\\]{}]\""},
                {"\"[!$\\\\[\\\\]{}]\"", "\"[!\\$\\\\[\\\\]{}]\""},
                {"\"(EVIDENCE == \\\"SR\\\" || EVIDENCE ~ '^RD,SR$')\"", "\"(EVIDENCE == \\\"SR\\\" || EVIDENCE ~ '^RD,SR\\$')\""},
                {"\"\\n\\t\\r\\\\\"", "\"\\n\\t\\r\\\\\""}, {"\"\\${sample}\"", "\"\\${sample}\""},
                {"\"${sample.id}\"", "\"${sample.id}\""}, {"\"${sub(a, \"/$\", \"\")}\"", "\"${sub(a, \"/\\$\", \"\")}\""},
                {"'literal $1'", "'literal $1'"}, {"\"sample ~{sample} ${sample}\"", "\"sample ~{sample} ${sample}\""},
                {"\"\\\\${sample}\"", "\"\\\\${sample}\""}, {"\"C:\\\\data\\\\sample.bam\"", "\"C:\\\\data\\\\sample.bam\""},
                {"\"a\\\"b\" + \"\\$1\"", "\"a\\\"b\" + \"\\$1\""}, {"\"\\d+\\.\\w\"", "\"\\\\d+\\\\.\\\\w\""}};
        for( String[] c : cases )
        {
            String actual = escapeNextflowStringLiterals( c[0] );
            if( !actual.equals( c[1] ) )
                throw new AssertionError( "input=" + c[0] + " expected=" + c[1] + " actual=" + actual );
            if( !escapeNextflowStringLiterals( actual ).equals( actual ) )
                throw new AssertionError( "not idempotent: " + actual );
            System.out.println( c[0] + " -> " + actual );
        }
        System.out.println( "Passed " + cases.length + " tests" );
    }
}
