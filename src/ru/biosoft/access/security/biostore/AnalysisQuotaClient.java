package ru.biosoft.access.security.biostore;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import com.eclipsesource.json.JsonObject;
import com.eclipsesource.json.JsonValue;

public final class AnalysisQuotaClient
{
    private static final Logger log = Logger.getLogger(AnalysisQuotaClient.class.getName());
    private static final long CACHE_NANOS = Duration.ofSeconds(60).toNanos();
    private static final long STATUS_CACHE_NANOS = Duration.ofSeconds(15).toNanos();
    private static final int MAX_CACHE_ENTRIES = 4096;

    public enum UsageResult { ACKNOWLEDGED, RETRY, UNAUTHORIZED }

    public record HourPackage(String id, long hours, String price, String currency, String purchaseUrl) {}

    public record Quota(boolean unlimited, boolean exhausted, long leftSeconds, String paymentUrl, List<HourPackage> packages)
    {
        public Quota
        {
            packages = List.copyOf(packages);
        }

        public Quota(boolean unlimited, boolean exhausted, long leftSeconds, String paymentUrl)
        {
            this(unlimited, exhausted, leftSeconds, paymentUrl, List.of());
        }
    }

    private record CachedQuota(Quota quota, long loadedAt) {}

    private final BiostoreConnector connector;
    private volatile String serverSecret;
    private final LinkedHashMap<String, CachedQuota> cache = new LinkedHashMap<>();
    private long cacheRevision;

    AnalysisQuotaClient(BiostoreConnector connector, String serverSecret)
    {
        this.connector = connector;
        this.serverSecret = serverSecret;
    }

    void updateSecret(String secret)
    {
        synchronized( cache )
        {
            if( !serverSecret.equals(secret) )
            {
                serverSecret = secret;
                cache.clear();
                cacheRevision++;
            }
        }
    }

    public static final class CredentialsRejectedException extends SecurityException
    {
        private CredentialsRejectedException()
        {
            super("BioStore rejected the analysis quota credentials");
        }
    }

    /** Reports one sequence and indicates whether it should be retried. */
    public UsageResult reportUsage(String username, String taskId, long sequence, long seconds, boolean last)
    {
        try
        {
            JsonObject response = connector.askServerWithSecret("reportUsage", Map.of(
                    "username", username, "serverSecret", serverSecret, "taskId", taskId,
                    "seq", Long.toString(sequence), "seconds", Long.toString(seconds),
                    "taskType", "analysis", "final", Boolean.toString(last)));
            if( "ok".equals(response.getString("type", "")) )
            {
                synchronized( cache )
                {
                    cache.remove(username);
                    cacheRevision++;
                }
                return UsageResult.ACKNOWLEDGED;
            }
            if( "unauthorized".equals(response.getString("type", "")) )
            {
                log.warning("BioStore rejected analysis usage credentials; the report will be retried");
                return UsageResult.UNAUTHORIZED;
            }
            log.warning("BioStore did not acknowledge analysis usage");
        }
        catch( RuntimeException e )
        {
            // The caller retries the same sequence after a transport failure.
        }
        return UsageResult.RETRY;
    }

    /** Returns null when BioStore does not provide a usable quota. */
    public Quota getQuota(String username)
    {
        return getQuota(username, false);
    }

    public Quota getQuotaForStatus(String username)
    {
        return getQuota(username, true);
    }

    private Quota getQuota(String username, boolean status)
    {
        long revision;
        synchronized( cache )
        {
            CachedQuota entry = cache.get(username);
            // Refresh exhausted results so a completed purchase takes effect immediately.
            if( entry != null )
            {
                boolean available = entry.quota() != null && !entry.quota().exhausted();
                long age = System.nanoTime() - entry.loadedAt();
                if( available ? age < CACHE_NANOS : status && age < STATUS_CACHE_NANOS )
                    return entry.quota();
            }
            revision = cacheRevision;
        }

        Quota quota;
        try
        {
            quota = fetchQuota(username);
        }
        catch( CredentialsRejectedException e )
        {
            if( !status )
                throw e;
            quota = null;
        }
        synchronized( cache )
        {
            if( revision == cacheRevision )
            {
                if( cache.size() == MAX_CACHE_ENTRIES && !cache.containsKey(username) )
                    cache.pollFirstEntry();
                cache.put(username, new CachedQuota(quota, System.nanoTime()));
            }
        }
        return quota;
    }

    private static List<HourPackage> readPackages(JsonValue value)
    {
        if( value == null || !value.isArray() )
            return List.of();

        List<HourPackage> packages = new ArrayList<>();
        for( JsonValue item : value.asArray() )
        {
            if( !item.isObject() )
                continue;
            JsonObject entry = item.asObject();
            try
            {
                String id = entry.getString("id", "");
                long hours = entry.getLong("hours", 0);
                String price = entry.getString("price", "");
                String currency = entry.getString("currency", "");
                String purchaseUrl = entry.getString("purchaseUrl", "");
                if( id.isBlank() || hours <= 0 || !price.matches("[0-9]+(?:[.][0-9]+)?")
                        || new BigDecimal(price).signum() <= 0 || !currency.matches("[A-Z]{3}") )
                    continue;

                URI uri = URI.create(purchaseUrl);
                if( "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null )
                    packages.add(new HourPackage(id, hours, price, currency, purchaseUrl));
            }
            catch( IllegalArgumentException | UnsupportedOperationException e )
            {
                // A malformed offer must not invalidate an otherwise usable quota.
            }
        }
        return packages;
    }

    private Quota fetchQuota(String username)
    {
        JsonObject response;
        try
        {
            response = connector.askServerWithSecret("getQuota", Map.of("username", username, "serverSecret", serverSecret));
        }
        catch( RuntimeException e )
        {
            return null;
        }
        if( response.get("type") != null && response.get("type").isString()
                && "unauthorized".equals(response.get("type").asString()) )
        {
            log.warning("BioStore rejected analysis quota credentials");
            throw new CredentialsRejectedException();
        }
        try
        {
            if( !"ok".equals(response.getString("type", "")) || response.get("quota") == null )
            {
                log.warning("BioStore did not return an analysis quota");
                return null;
            }
            JsonObject value = response.get("quota").asObject();
            return new Quota(value.get("unlimited").asBoolean(), value.get("exhausted").asBoolean(),
                    value.get("leftSeconds").asLong(), value.getString("paymentUrl", null), readPackages(value.get("packages")));
        }
        catch( RuntimeException e )
        {
            log.warning("BioStore returned a malformed analysis quota");
            return null;
        }
    }
}
