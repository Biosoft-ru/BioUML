package ru.biosoft.access.security.biostore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonObject;

import junit.framework.TestCase;

public class AnalysisQuotaClientTest extends TestCase
{
    private static final String EXHAUSTED = """
            {"type":"ok","quota":{"unlimited":false,"exhausted":true,"leftSeconds":0,"paymentUrl":"https://example.test/buy"}}
            """;
    private static final String REPLENISHED = """
            {"type":"ok","quota":{"unlimited":false,"exhausted":false,"leftSeconds":10}}
            """;

    public void testHttpsIsRequiredOnlyWhenSecretIsConfigured()
    {
        RemoteSecurityProvider provider = new RemoteSecurityProvider();
        Properties properties = new Properties();
        properties.setProperty("securityProviderLink", "http://example.test");
        properties.setProperty("securityProviderServer", "biouml.example.test");

        provider.init(properties);
        assertNull(provider.getAnalysisQuotaClient());
        assertFalse(provider.hasAnalysisQuotaConfigurationError());

        properties.setProperty("serverSecret", "test-secret");
        provider.init(properties);
        assertNull(provider.getAnalysisQuotaClient());
        assertTrue(provider.hasAnalysisQuotaConfigurationError());

        properties.setProperty("securityProviderLink", "https://example.test");
        provider.init(properties);
        assertNotNull(provider.getAnalysisQuotaClient());
        assertFalse(provider.hasAnalysisQuotaConfigurationError());
    }

    public void testStatusCachesExhaustionAndLaunchRechecksIt()
    {
        StubConnector connector = new StubConnector();
        AnalysisQuotaClient client = new AnalysisQuotaClient(connector, "test-secret");
        assertEquals("https://example.test/buy", client.getQuotaForStatus("user").paymentUrl());
        assertTrue(client.getQuotaForStatus("user").exhausted());
        assertEquals(1, connector.requests.size());

        connector.response = REPLENISHED;
        assertEquals(10L, client.getQuota("user").leftSeconds());
        assertEquals(2, connector.requests.size());
    }

    public void testOptionalPackagesPreserveQuotaAndSkipMalformedOffers()
    {
        StubConnector connector = new StubConnector();
        AnalysisQuotaClient client = new AnalysisQuotaClient(connector, "test-secret");
        assertTrue(client.getQuota("user").packages().isEmpty());

        connector.response = """
                {"type":"ok","quota":{"unlimited":false,"exhausted":true,"leftSeconds":0,
                  "paymentUrl":"https://example.test/buy",
                  "packages":[null, {"id":"missing-fields"},
                    {"id":"bad-hours","hours":"10","price":"99.00","currency":"EUR","purchaseUrl":"https://example.test/buy/10"},
                    {"id":"bad-url","hours":10,"price":"99.00","currency":"EUR","purchaseUrl":"javascript:alert(1)"},
                    {"id":"hours-10","hours":10,"price":"99.00","currency":"EUR","purchaseUrl":"https://example.test/buy/10"}]}}
                """;
        AnalysisQuotaClient.Quota quota = client.getQuota("user");
        assertTrue(quota.exhausted());
        assertEquals("https://example.test/buy", quota.paymentUrl());
        assertEquals(List.of(new AnalysisQuotaClient.HourPackage("hours-10", 10, "99.00", "EUR",
                "https://example.test/buy/10")), quota.packages());

        connector.response = """
                {"type":"ok","quota":{"unlimited":false,"exhausted":true,"leftSeconds":0,"packages":{}}}
                """;
        quota = client.getQuota("user");
        assertTrue(quota.exhausted());
        assertTrue(quota.packages().isEmpty());
    }

    public void testStatusCachesOutageButLaunchCanRecover()
    {
        StubConnector connector = new StubConnector();
        connector.response = null;
        AnalysisQuotaClient client = new AnalysisQuotaClient(connector, "test-secret");
        assertNull(client.getQuotaForStatus("user"));
        assertNull(client.getQuotaForStatus("user"));
        assertEquals(1, connector.requests.size());

        connector.response = REPLENISHED;
        assertNotNull(client.getQuota("user"));
        assertEquals(2, connector.requests.size());
    }

    public void testReportAcknowledgementInvalidatesCachedQuota()
    {
        StubConnector connector = new StubConnector();
        AnalysisQuotaClient client = new AnalysisQuotaClient(connector, "test-secret");
        assertNotNull(client.getQuotaForStatus("user"));
        connector.response = "{\"type\":\"ok\"}";
        assertEquals(AnalysisQuotaClient.UsageResult.ACKNOWLEDGED, client.reportUsage("user", "task", 2, 15, true));
        assertEquals("2", connector.requests.get(1).get("seq"));
        assertEquals("15", connector.requests.get(1).get("seconds"));
        assertEquals("true", connector.requests.get(1).get("final"));
        connector.response = REPLENISHED;
        assertEquals(10L, client.getQuotaForStatus("user").leftSeconds());
    }

    public void testExplicitRejectionBlocksLaunchAndStatusCanRecover()
    {
        StubConnector connector = new StubConnector();
        connector.response = "{\"type\":\"unauthorized\"}";
        AnalysisQuotaClient client = new AnalysisQuotaClient(connector, "old-secret");
        assertNull(client.getQuotaForStatus("user"));
        assertNull(client.getQuotaForStatus("user"));
        assertEquals(1, connector.requests.size());
        try
        {
            client.getQuota("user");
            fail("An explicit authorization failure must reach the launch check");
        }
        catch( AnalysisQuotaClient.CredentialsRejectedException expected )
        {
            assertEquals(2, connector.requests.size());
        }

        assertEquals(AnalysisQuotaClient.UsageResult.UNAUTHORIZED, client.reportUsage("user", "task", 1, 15, false));
        client.updateSecret("new-secret");
        connector.response = "{\"type\":\"ok\"}";
        assertEquals(AnalysisQuotaClient.UsageResult.ACKNOWLEDGED, client.reportUsage("user", "task", 1, 15, false));
        Map<String, String> original = new java.util.HashMap<>(connector.requests.get(2));
        assertEquals("old-secret", original.put("serverSecret", "new-secret"));
        assertEquals(original, connector.requests.get(3));
    }

    private static final class StubConnector extends BiostoreConnector
    {
        private final List<Map<String, String>> requests = new ArrayList<>();
        private String response = EXHAUSTED;

        StubConnector()
        {
            super("https://example.test/permission");
        }

        @Override
        JsonObject askServerWithSecret(String action, Map<String, String> parameters)
        {
            requests.add(parameters);
            if( response == null )
                throw new IllegalStateException("BioStore unavailable");
            return Json.parse(response).asObject();
        }
    }
}
