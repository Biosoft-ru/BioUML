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
        RemoteSecurityProvider provider = provider();
        return provider == null ? null : provider.getAnalysisQuotaClient();
    }

    private static RemoteSecurityProvider provider()
    {
        String user = McpRequestContext.getAuthenticatedUser();
        if( user == null || user.isBlank() || !(SecurityManager.getSecurityProvider() instanceof RemoteSecurityProvider provider) )
            return null;
        return provider;
    }

    static McpEnvelope check()
    {
        RemoteSecurityProvider provider = provider();
        if( provider != null && provider.hasAnalysisQuotaConfigurationError() )
            return McpEnvelope.error("analysis_quota_unavailable", "Analysis quotas are misconfigured. Contact the BioUML administrator.");
        try
        {
            return exhausted(false);
        }
        catch( AnalysisQuotaClient.CredentialsRejectedException e )
        {
            return McpEnvelope.error("analysis_quota_unavailable", "BioStore rejected the quota credentials. Contact the BioUML administrator.");
        }
    }

    static McpEnvelope exhausted(boolean status)
    {
        AnalysisQuotaClient client = client();
        if( client == null )
            return null;
        String user = McpRequestContext.getAuthenticatedUser();
        AnalysisQuotaClient.Quota quota = status ? client.getQuotaForStatus(user) : client.getQuota(user);
        return exhausted(quota);
    }

    static McpEnvelope exhausted(AnalysisQuotaClient.Quota quota)
    {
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
        if( !quota.packages().isEmpty() )
        {
            data.put("packages", quota.packages().stream()
                    .map(pkg -> Map.of("id", pkg.id(), "hours", pkg.hours(), "price", pkg.price(),
                            "currency", pkg.currency(), "purchaseUrl", pkg.purchaseUrl()))
                    .toList());
        }
        return McpEnvelope.error("analysis_quota_exhausted", message, data);
    }
}
