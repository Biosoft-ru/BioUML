package ru.biosoft.access.security.biostore;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;

import com.eclipsesource.json.JsonObject;

public final class AnalysisQuotaClient
{
    private static final Logger log = Logger.getLogger(AnalysisQuotaClient.class.getName());
    private static final long CACHE_NANOS = Duration.ofSeconds(60).toNanos();
    private static final int MAX_CACHE_ENTRIES = 4096;

    public record Quota(boolean unlimited, boolean exhausted, long leftSeconds, String paymentUrl) {}
    private record CachedQuota(Quota quota, long loadedAt) {}

    private final BiostoreConnector connector;
    private final String serverSecret;
    private final LinkedHashMap<String, CachedQuota> cache = new LinkedHashMap<>();
    private long cacheRevision;

    AnalysisQuotaClient(BiostoreConnector connector, String serverSecret)
    {
        this.connector = connector;
        this.serverSecret = serverSecret;
    }

    /** Returns true only after BioStore acknowledges this sequence. */
    public boolean reportUsage(String username, String taskId, long sequence, long seconds, boolean last)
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
                return true;
            }
            log.warning("BioStore did not acknowledge analysis usage");
        }
        catch( RuntimeException e )
        {
            // The caller retries the same sequence after a transport failure.
        }
        return false;
    }

    /** Returns null when BioStore does not provide a usable quota. */
    public Quota getQuota(String username)
    {
        long revision;
        synchronized( cache )
        {
            CachedQuota entry = cache.get(username);
            // Refresh exhausted results so a completed purchase takes effect immediately.
            if( entry != null && !entry.quota().exhausted() && System.nanoTime() - entry.loadedAt() < CACHE_NANOS )
                return entry.quota();
            revision = cacheRevision;
        }

        try
        {
            JsonObject response = connector.askServerWithSecret("getQuota", Map.of("username", username, "serverSecret", serverSecret));
            if( !"ok".equals(response.getString("type", "")) || response.get("quota") == null )
            {
                log.warning("BioStore did not return an analysis quota");
                return null;
            }
            JsonObject value = response.get("quota").asObject();
            Quota quota = new Quota(value.get("unlimited").asBoolean(), value.get("exhausted").asBoolean(),
                    value.get("leftSeconds").asLong(), value.getString("paymentUrl", null));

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
        catch( RuntimeException e )
        {
            return null;
        }
    }
}
