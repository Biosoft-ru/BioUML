package biouml.plugins.mcp.support;

import java.util.LinkedHashMap;
import java.util.Map;

import ru.biosoft.access.security.SecurityManager;
import ru.biosoft.access.security.biostore.AnalysisQuotaClient;
import ru.biosoft.access.security.biostore.RemoteSecurityProvider;

final class McpAnalysisQuota
{
    private McpAnalysisQuota()
    {
    }

    static AnalysisQuotaClient client()
    {
        String user = McpRequestContext.getAuthenticatedUser();
        if( user == null || user.isBlank() || !(SecurityManager.getSecurityProvider() instanceof RemoteSecurityProvider provider) )
            return null;
        return provider.getAnalysisQuotaClient();
    }

    static McpEnvelope check()
    {
        AnalysisQuotaClient client = client();
        if( client == null )
            return null;
        String user = McpRequestContext.getAuthenticatedUser();
        AnalysisQuotaClient.Quota quota = client.getQuota(user);
        if( quota == null || quota.unlimited() || !quota.exhausted() )
            return null;

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("leftSeconds", quota.leftSeconds());
        String message = "Analysis time quota exhausted.";
        if( quota.paymentUrl() != null && !quota.paymentUrl().isBlank() )
        {
            data.put("paymentUrl", quota.paymentUrl());
            message += " Buy additional time: " + quota.paymentUrl();
        }
        return McpEnvelope.error("analysis_quota_exhausted", message, data);
    }
}
