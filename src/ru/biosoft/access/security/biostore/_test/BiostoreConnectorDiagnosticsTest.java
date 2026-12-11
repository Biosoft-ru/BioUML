package ru.biosoft.access.security.biostore;

import java.security.cert.CertPathValidatorException;
import java.util.concurrent.ExecutionException;

import javax.net.ssl.SSLHandshakeException;

import com.eclipsesource.json.JsonObject;

import junit.framework.TestCase;

public class BiostoreConnectorDiagnosticsTest extends TestCase
{
    public void testFailureSummaryIncludesNestedTlsCauseWithoutMessages()
    {
        var certificate = new CertPathValidatorException("token must stay private", null, null, -1,
                CertPathValidatorException.BasicReason.EXPIRED);
        var handshake = new SSLHandshakeException("secret must stay private");
        handshake.initCause(certificate);
        assertEquals("ExecutionException -> SSLHandshakeException -> CertPathValidatorException (EXPIRED)",
                BiostoreConnector.failureSummary(new ExecutionException(handshake)));
    }

    public void testResponseDiagnosticsIncludeOnlyRecognizedReasons()
    {
        assertNull(BiostoreConnector.responseRejection(new JsonObject().add("type", "ok")));
        assertEquals("Invalid or missing serverSecret", BiostoreConnector.responseRejection(
                new JsonObject().add("type", "unauthorized").add("message", "Invalid or missing serverSecret")));
        assertEquals("API returned type=error", BiostoreConnector.responseRejection(
                new JsonObject().add("type", "error").add("message", "secret must stay private")));
        assertEquals("API returned a missing or unexpected response type", BiostoreConnector.responseRejection(
                new JsonObject().add("type", "token must stay private")));
    }
}
