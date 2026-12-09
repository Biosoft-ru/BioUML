package biouml.plugins.mcp.support;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import junit.framework.TestCase;
import ru.biosoft.access.security.biostore.AnalysisQuotaClient.Quota;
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

    public void testQuotaWaitIsNotBilledAndRequiresConfirmedBalance() throws Exception
    {
        var clock = new AtomicLong();
        var reports = new LinkedBlockingQueue<Report>();
        var quota = new AtomicReference<>(new Quota(false, true, 0, "https://example.test/buy"));

        try( var usage = new McpAnalysisUsage((user, taskId, sequence, seconds, last) -> {
            reports.add(new Report(taskId, sequence, seconds, last));
            return UsageResult.ACKNOWLEDGED;
        }, "test-user", null, clock::get) )
        {
            var gate = usage.createWorkflowQuota(quota::get);
            assertTrue(gate.allowsSteps());
            gate.refresh();
            assertFalse(gate.allowsSteps());
            advance(clock, 12);
            usage.report();
            gate.setWaiting(true);
            Report first = reports.poll(5, TimeUnit.SECONDS);
            assertNotNull(first);
            assertEquals(12L, first.seconds());

            advance(clock, 3600);
            quota.set(null);
            gate.refresh();
            assertFalse(gate.allowsSteps());
            assertNotNull(McpAnalysisQuota.exhausted(gate.exhaustedQuota()));

            quota.set(new Quota(false, false, 3600, null));
            gate.refresh();
            assertTrue(gate.awaitSteps());
            gate.setWaiting(false);
            advance(clock, 7);
            usage.close();
            assertEquals(new Report(first.taskId(), 2, 7, true), reports.poll(5, TimeUnit.SECONDS));
        }
    }

    public void testQuotaRefreshRetriesAfterUncheckedFailure()
    {
        var clock = new AtomicLong();
        var attempts = new AtomicInteger();
        try( var usage = new McpAnalysisUsage((user, taskId, sequence, seconds, last) -> UsageResult.ACKNOWLEDGED,
                "test-user", null, clock::get) )
        {
            var gate = usage.createWorkflowQuota(() -> {
                if( attempts.getAndIncrement() == 0 )
                    throw new IllegalStateException();
                return new Quota(false, true, 0, null);
            });
            assertTrue(gate.allowsSteps());
            usage.tick();
            assertTrue(gate.allowsSteps());
            usage.tick();
            assertFalse(gate.allowsSteps());
        }
    }

    private static void advance(AtomicLong clock, long seconds)
    {
        clock.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }
}
