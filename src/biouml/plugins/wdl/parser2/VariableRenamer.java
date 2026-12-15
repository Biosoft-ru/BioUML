package biouml.plugins.wdl.parser2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import biouml.plugins.wdl.nextflow.WDLNextflowFormatter;

public class VariableRenamer
{
    private String oldName;
    private String newName;

    public String rename(String expression, String oldName, String newName) throws ParseException
    {
        if (expression == null)
            return null;
        AstExpression astExpression = new ExpressionParser().parseExpression( expression );
        rename( astExpression, oldName, newName );
        return new WDLNextflowFormatter().format( astExpression );
    }

    public void rename(Node start, String oldName, String newName)
    {
        this.oldName = oldName;
        this.newName = newName;
        if( start != null )
        {
            int n = start.jjtGetNumChildren();
            for( int i = 0; i < n; i++ )
                visit( start.jjtGetChild( i ) );
        }
    }

    protected void visit(Node node)
    {
        if( node instanceof AstSymbol )
        {
            visit( (AstSymbol)node );
        }
        else if (node instanceof AstRegularFormulaElement)
        {
            visit( (AstRegularFormulaElement)node );
        }
        else if (node instanceof AstText)
        {
            visit((AstText)node);
        }
        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            visit( node.jjtGetChild( i ) );
        }
    }
    
    private void visit(AstText node)
    {
        String text = node.getText();
        text = text.replace( "${" + oldName + "}", "${" + newName + "}" );
        node.setText( text );
    }

    private void visit(AstSymbol node)
    {
        if( node.getName() == null || ! ( oldName.equals( node.getName() ) ) ) //TODO: check null name
            return;
        SimpleNode parent = (SimpleNode)node.jjtGetParent();
        int index = ParserUtil.findIndex( parent, node );
        AstSymbol newChild = new AstSymbol( ExpressionParserTreeConstants.JJTSYMBOL );
        newChild.setName( newName );
        newChild.jjtSetFirstToken( new Token( ExpressionParserTreeConstants.JJTSYMBOL, newName ) );
        parent.children[index] = newChild;
    }
    
    private void visit(AstRegularFormulaElement node)
    {
        if( !node.isVariable || ! oldName.equals(node.toString()) )
            return;
        SimpleNode parent = (SimpleNode)node.jjtGetParent();
        int index = ParserUtil.findIndex( parent, node );
        AstRegularFormulaElement newChild = new AstRegularFormulaElement( ExpressionParserTreeConstants.JJTREGULARFORMULAELEMENT );
        newChild.setElement( newName );
        parent.children[index] = newChild;
    }

    /**
     * Replaces references simultaneously using the AST and original token positions.
     * Unlike rename(), this method neither mutates a supplied AST nor converts WDL
     * syntax to Nextflow. Unsupported expressions fail explicitly.
     */
    public static String replaceReferences(String expression, Map<String, String> replacements)
    {
        try
        {
            return replaceReferencesParsed( expression, replacements );
        }
        catch( ParseException ex )
        {
            throw new IllegalArgumentException( "Cannot parse expression for reference replacement: " + expression, ex );
        }
    }

    public static String replaceReference(String expression, String oldName, String newName)
    {
        return replaceReferences( expression, Map.of( oldName, newName ) );
    }

    private record Edit(int start, int end, String replacement) {}

    private static String replaceReferencesParsed(String expression, Map<String, String> replacements) throws ParseException
    {
        if( expression == null || expression.isBlank() || replacements.isEmpty() )
            return expression;
        AstExpression ast = new ExpressionParser().parseExpression( expression );
        return replaceReferencesParsed( expression, ast, replacements );
    }

    private static String replaceReferencesParsed(String expression, AstExpression ast, Map<String, String> replacements ) throws ParseException
    {
        List<Edit> edits = new ArrayList<>();
        collectEdits( ast, expression, replacements, edits );
        edits.sort( Comparator.comparingInt( Edit::start ).reversed() );
        StringBuilder result = new StringBuilder( expression );
        int previous = expression.length();
        for( Edit edit : edits )
        {
            if( edit.end() > previous )
                throw new IllegalStateException( "Overlapping AST edits: " + edit );
            result.replace( edit.start(), edit.end(), edit.replacement() );
            previous = edit.start();
        }
        return result.toString();
    }

    private static void collectEdits(Node node, String source, Map<String, String> replacements, List<Edit> edits) throws ParseException
    {
        if( node instanceof AstClosureParameters )
            return;
        if( node instanceof AstClosure )
            replacements = withoutClosureParameters( node, replacements );
        if( node instanceof AstSubSymbol )
        {
            collectSubSymbol( node, source, replacements, edits );
            return;
        }
        if( node instanceof AstKeyValue keyValue )
        {
            collectMapKey( keyValue, source, replacements, edits );
            // The value remains a normal child expression.
        }
        if( node instanceof AstText text )
        {
            String original = text.getText();
            String updated = renameInterpolations( original, replacements );
            if( !original.equals( updated ) )
                addEdit( text, original, updated, source, edits );
            return;
        }
        String name = null;
        if( node instanceof AstSymbol symbol )
            name = symbol.getName();
        else if( node instanceof AstRegularFormulaElement element && element.isVariable )
            name = element.toString();
        if( name != null )
        {
            String replacement = replacements.get( name );
            if( replacement != null && !replacement.equals( name ) )
                addEdit( (SimpleNode)node, name, replacement, source, edits );
            return;
        }
        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
            collectEdits( node.jjtGetChild( i ), source, replacements, edits );
    }

    /**
     * Groovy bare map keys are literal names; parenthesized keys are expressions.
     * AstKeyValue stores the key separately from its value children.
     */
    private static void collectMapKey(AstKeyValue node, String source,
            Map<String, String> replacements, List<Edit> edits) throws ParseException
    {
        if( node.jjtGetParent() instanceof AstConstructor )
            return;
        String key = node.getKey().trim();
        if( !key.startsWith( "(" ) && !key.startsWith( "\"" ) )
            return;

        Token first = node.jjtGetFirstToken();
        if( first == null )
            throw new IllegalStateException( "Missing map key token: " + key );

        for( int i = 0; i < node.jjtGetNumChildren(); i++ )
        {
            if( !( node.jjtGetChild( i ) instanceof AstColon colon ) )
                continue;

            int start = tokenOffset( node, first.image, source );
            int end = tokenOffset( colon, ":", source );
            if( end <= start )
                throw new IllegalStateException( "Invalid map key span: " + key );

            String original = source.substring( start, end );
            String trimmed = original.trim();
            if( !( trimmed.startsWith( "(" ) && trimmed.endsWith( ")" )
                    || trimmed.startsWith( "\"" ) && trimmed.endsWith( "\"" ) ) )
                throw new IllegalStateException( "Unexpected map key span: " + original );

            String updated = replaceReferencesParsed( original, replacements );
            if( !updated.equals( original ) )
                edits.add( new Edit( start, end, updated ) );
            return;
        }
        throw new IllegalStateException( "Missing colon for map key: " + key );
    }

    private static void collectSubSymbol(Node chain, String source, Map<String, String> replacements, List<Edit> edits) throws ParseException
    {
        StringBuilder name = new StringBuilder();
        AstSymbol first = null;
        AstSymbol last = null;
        String replacement = null;
        for( int i = 0; i < chain.jjtGetNumChildren(); i++ )
        {
            if( !( chain.jjtGetChild( i ) instanceof AstSymbol symbol ) )
                break;
            if( first == null )
                first = symbol;
            else
                name.append( '.' );
            name.append( symbol.getName() );
            String candidate = replacements.get( name.toString() );
            if( candidate != null )
            {
                last = symbol;
                replacement = candidate;
            }
        }
        if( last != null )
        {
            int start = tokenOffset( first, first.getName(), source );
            int end = tokenOffset( last, last.getName(), source ) + last.getName().length();
            String original = source.substring( start, end );
            String qualified = original.replaceAll( "\\s+", "" );
            if( !replacement.equals( qualified ) )
            {
                if( !replacement.equals( replacements.get( qualified ) ) )
                    throw new IllegalStateException( "Unexpected reference span: " + original );
                edits.add( new Edit( start, end, replacement ) );
            }
        }
        // Member names are not root references. Visit only complex children.
        for( int i = 0; i < chain.jjtGetNumChildren(); i++ )
        {
            Node child = chain.jjtGetChild( i );
            if( !( child instanceof AstSymbol ) )
                collectEdits( child, source, replacements, edits );
        }
    }

    private static void addEdit(SimpleNode node, String original, String replacement, String source, List<Edit> edits)
    {
        int start = tokenOffset( node, original, source );
        edits.add( new Edit( start, start + original.length(), replacement ) );
    }

    // JavaCC stores 1-based line/column coordinates. Verify the source span before editing.
    private static int tokenOffset(SimpleNode node, String original, String source)
    {
        Token token = node.jjtGetFirstToken();
        if( token == null )
            throw new IllegalStateException( "Missing token for " + original );
        int offset = 0;
        for( int line = 1; line < token.beginLine && offset < source.length(); line++ )
        {
            while( offset < source.length() && source.charAt( offset ) != '\r' && source.charAt( offset ) != '\n' )
                offset++;
            if( offset < source.length() && source.charAt( offset ) == '\r' )
                offset++;
            if( offset < source.length() && source.charAt( offset ) == '\n' )
                offset++;
        }
        int column = 1;
        while( column < token.beginColumn && offset < source.length() )
        {
            char c = source.charAt( offset++ );
            if( c == '\r' || c == '\n' )
                throw new IllegalStateException( "Token column exceeds line: " + original );
            // The observed parser counts tabs as one column, like other characters.
            column++;
        }
        if( column != token.beginColumn || !source.startsWith( original, offset ) )
            throw new IllegalStateException( "Token position mismatch for " + original + " at " + token.beginLine + ":" + token.beginColumn );
        return offset;
    }

    private static String renameInterpolations(String text, Map<String, String> replacements) throws ParseException
    {
        if( text == null || text.length() < 2 )
            return text;
        char quote = text.charAt( 0 );
        StringBuilder result = new StringBuilder();
        int start = 0;
        for( int i = 0; i < text.length() - 1; i++ )
        {
            if( text.charAt( i ) == '\\' )
            {
                i++;
                continue;
            }
            if( !text.startsWith( "~{", i ) && !( quote == '"' && text.startsWith( "${", i ) ) )
                continue;
            int end = findPlaceholderEnd( text, i );
            if( end < 0 )
                throw new IllegalArgumentException( "Unclosed placeholder in " + text );
            result.append( text, start, i + 2 );
            result.append( replaceReferencesParsed( text.substring( i + 2, end ), replacements ) );
            start = end;
            i = end;
        }
        return result.append( text, start, text.length() ).toString();
    }

    private static Map<String, String> withoutClosureParameters(Node closure, Map<String, String> replacements)
    {
        Set<String> parameters = new HashSet<>();
        for( int i = 0; i < closure.jjtGetNumChildren(); i++ )
        {
            Node child = closure.jjtGetChild( i );
            if( child instanceof AstClosureParameters )
            {
                for( int j = 0; j < child.jjtGetNumChildren(); j++ )
                {
                    Node parameter = child.jjtGetChild( j );
                    if( parameter instanceof AstSymbol )
                        parameters.add( ((AstSymbol)parameter).getName() );
                }
            }
        }
        Map<String, String> visible = new HashMap<>( replacements );
        visible.keySet().removeIf( key -> parameters.stream().anyMatch( p -> key.equals( p ) || key.startsWith( p + "." ) ) );
        return visible;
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

    public static void main(String ... args)
    {
        try
        {
//            String expression = "(ii + i + ii)*kji + i";
//            String expression = "i.k";
            String expression = "calls( x, y)";
            String result = new VariableRenamer().rename( expression, "x", "oo" );
            System.out.println( expression +" -> "+result );

        }
        catch( Exception ex )
        {
            ex.printStackTrace();
        }
    }
}
