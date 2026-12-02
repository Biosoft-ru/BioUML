package biouml.plugins.mcp.support;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import junit.framework.TestCase;
import ru.biosoft.access.security.biostore.AnalysisQuotaClient.UsageResult;

public class McpAnalysisUsageRetryTest extends TestCase
{
    private record Report(String taskId, long sequence, long seconds, boolean last) {}

    public void testRetryAndUnauthorizedPreservePendingReport() throws Exception
    {
        var clock = new AtomicLong();
        var attempts = new AtomicInteger();
        var reports = new LinkedBlockingQueue<Report>();

        try( var usage = new McpAnalysisUsage((user, taskId, sequence, seconds, last) -> {
            reports.add(new Report(taskId, sequence, seconds, last));
            return switch( attempts.getAndIncrement() )
            {
                case 0 -> UsageResult.RETRY;
                case 1 -> UsageResult.UNAUTHORIZED;
                default -> UsageResult.ACKNOWLEDGED;
            };
        }, "test-user", null, clock::get) )
        {
            advance(clock, 61);
            usage.report();
            Report first = reports.remove();
            assertEquals(1L, first.sequence());
            assertEquals(61L, first.seconds());
            assertFalse(first.last());

            advance(clock, 29);
            usage.report();
            assertTrue(reports.isEmpty());
            advance(clock, 1);
            usage.report();
            assertEquals(first, reports.remove());

            advance(clock, 599);
            usage.report();
            assertTrue(reports.isEmpty());
            advance(clock, 1);
            usage.report();
            assertEquals(first, reports.remove());

            usage.close();
            assertEquals(new Report(first.taskId(), 2, 630, true), reports.poll(5, TimeUnit.SECONDS));
        }
    }

    private static void advance(AtomicLong clock, long seconds)
    {
        clock.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }
}
