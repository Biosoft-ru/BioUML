package biouml.plugins.wdl.model;

import biouml.plugins.wdl.diagram.WDLConstants;

public class CommandInfo
{
    public static String TYPE_EXEC = "exec";
    public static String TYPE_SCRIPT = "script";
    public static String TYPE_SHELL = "shell";
    
    private String type = TYPE_SCRIPT;
    private String wdlType = WDLConstants.ARROW_COMMAND_TYPE;
    
    private String script;
    
    public CommandInfo()
    {
        
    }

    public CommandInfo(String script)
    {
        this( script, WDLConstants.ARROW_COMMAND_TYPE );
    }

    public CommandInfo(String script, String wdlType)
    {
        this.script = script;
        this.wdlType = wdlType;
    }
    public String getScript()
    {
        return script;
    }
    public void setScript(String script)
    {
        this.script = script;
    }
    
    public String getType()
    {
        return type;
    }

    public void setType(String type)
    {
        this.type = type;
    }
    
    public String[] getAvailableTypes()
    {
        return new String[] {TYPE_SCRIPT, TYPE_SHELL, TYPE_EXEC};
    }

    public String getWdlType()
    {
        return wdlType;
    }

    public void setWdlType(String wdlType)
    {
        this.wdlType = wdlType;
    }
}