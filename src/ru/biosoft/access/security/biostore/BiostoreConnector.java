package ru.biosoft.access.security.biostore;

import java.io.DataOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.PKIXReason;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nonnull;
import javax.net.ssl.SSLContext;

import one.util.streamex.StreamEx;

import com.developmentontheedge.application.ApplicationUtils;
import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonObject;
import com.eclipsesource.json.JsonValue;

import ru.biosoft.access.exception.BiosoftNetworkException;
import ru.biosoft.util.NetworkConfigurator;
import ru.biosoft.util.TextUtil2;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Utility functions to communicate with biostore server
 */
public class BiostoreConnector
{
    protected static final Logger log = Logger.getLogger(BiostoreConnector.class.getName());

    protected Map<String, String> sessionCookies = new ConcurrentHashMap<>();

    protected String serverLink;
    
    protected String serverKey;
    
    public static final String BIOSTORE_DEFAULT_URL = "https://bio-store.org/biostore";

    public BiostoreConnector(String serverLink)
    {
        this.serverLink = serverLink;
    }

    public BiostoreConnector(String serverLink, String serverKey)
    {
        this.serverLink = serverLink;
        this.serverKey = serverKey;
    }

    private static final Duration SERVER_REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private HttpClient serverClient;

    private synchronized HttpClient serverClient() throws GeneralSecurityException
    {
        if( serverClient == null )
        {
            // Use the JVM trust store independently of the legacy connector's TLS settings.
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, null, null);
            serverClient = HttpClient.newBuilder().sslContext(tls).connectTimeout(SERVER_REQUEST_TIMEOUT).build();
        }
        return serverClient;
    }

    JsonObject askServerWithSecret(String action, Map<String, String> parameters)
    {
        AtomicInteger receivedStatus = new AtomicInteger(-1);
        try
        {
            URI uri = URI.create(serverLink);
            if( !"https".equalsIgnoreCase(uri.getScheme()) )
                throw new IllegalArgumentException("BioStore server authentication requires HTTPS");
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(SERVER_REQUEST_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(action, parameters))).build();
            var pending = serverClient().sendAsync(request, headers -> {
                receivedStatus.set(headers.statusCode());
                return HttpResponse.BodyHandlers.ofString().apply(headers);
            });
            HttpResponse<String> response;
            try
            {
                response = pending.get(SERVER_REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            }
            finally
            {
                if( !pending.isDone() )
                    pending.cancel(true);
            }
            int status = response.statusCode();
            if( status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN )
            {
                log.log(Level.WARNING, "BioStore server request {0} rejected (HTTP {1})",
                        new Object[] {action, Integer.toString(status)});
                return new JsonObject().add("type", RemoteSecurityProvider.TYPE_NEED_LOGIN);
            }
            if( status != HttpURLConnection.HTTP_OK )
                throw new IllegalStateException("Unexpected BioStore HTTP status");

            JsonObject result = Json.parse(response.body()).asObject();
            String rejection = responseRejection(result);
            if( rejection != null )
                log.log(Level.WARNING, "BioStore server request {0} rejected (HTTP {1}): {2}",
                        new Object[] {action, Integer.toString(status), rejection});
            return result;
        }
        catch( Exception e )
        {
            if( e instanceof InterruptedException )
                Thread.currentThread().interrupt();
            int status = receivedStatus.get();
            log.log(Level.WARNING, "BioStore server request {0} failed ({1}): {2}",
                    new Object[] {action, status < 0 ? "no HTTP response" : "HTTP " + status, failureSummary(e)});
            throw new BiosoftNetworkException(new IllegalStateException("BioStore request failed"), serverLink);
        }
    }

    static String failureSummary(Throwable failure)
    {
        StringJoiner causes = new StringJoiner(" -> ");
        // Exception messages can contain URLs or data from the request or response.
        for( int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause() )
        {
            String name = failure.getClass().getSimpleName();
            if( failure instanceof CertPathValidatorException certificateFailure )
            {
                var reason = certificateFailure.getReason();
                if( reason instanceof CertPathValidatorException.BasicReason || reason instanceof PKIXReason )
                    name += " (" + ((Enum<?>)reason).name() + ")";
            }
            causes.add(name);
        }
        return causes.toString();
    }

    static String responseRejection(JsonObject response)
    {
        String type = responseString(response, "type");
        if( "ok".equals(type) )
            return null;

        // Only include reviewed, fixed messages. Free-form responses may echo submitted credentials.
        String message = responseString(response, "message");
        return switch( message )
        {
            case "Invalid or missing serverSecret",
                    "User is not logged in and no valid serverSecret was provided",
                    "User not logged in",
                    "Parameter username must be specified",
                    "Session may only read its own user's quota",
                    "Parameters seq and seconds must be integers",
                    "seq must start at 1",
                    "seconds must be between 0 and 86400" -> message;
            default -> switch( type )
            {
                case "unauthorized" -> "API authorization failed (type=unauthorized)";
                case "error" -> "API returned type=error";
                default -> "API returned a missing or unexpected response type";
            };
        };
    }

    private static String responseString(JsonObject response, String name)
    {
        JsonValue value = response.get(name);
        return value != null && value.isString() ? value.asString() : "";
    }

    private String form(String action, Map<String, String> parameters)
    {
        StringBuilder urlParameters = new StringBuilder();
        urlParameters.append( "action=" ).append( TextUtil2.encodeURL( action ) );
        if( serverKey != null )
        {
            urlParameters.append( "&serverName=" ).append( TextUtil2.encodeURL( serverKey ) );
        }
        if( parameters != null )
        {
            for( Map.Entry<String, String> entry : parameters.entrySet() )
            {
                urlParameters.append( "&" ).append( entry.getKey() ).append( "=" ).append( TextUtil2.encodeURL( entry.getValue() ) );
            }
        }
        return urlParameters.toString();
    }

    /**
     * Check is session exist for user
     * @param username current user name
     * @return
     */
    public boolean checkSession(String username)
    {
        return sessionCookies.containsKey(username);
    }

    /**
     * Request biostore server using HTTPS protocol
     * @param username current user name
     * @param action name of biostore action
     * @param parameters action parameters
     * @return request result as JSON object
     */
    public @Nonnull JsonObject askServer(String username, String action, Map<String, String> parameters)
    {
        NetworkConfigurator.initNetworkConfiguration();
        String stringResponse = null;
        try
        {
            String urlParameters = form(action, parameters);

            HttpURLConnection urlc = (HttpURLConnection)new URL( serverLink ).openConnection();
            urlc.setRequestMethod( "POST" );

            urlc.setUseCaches(false); // Don't look at possibly cached data
            final int TIMEOUT_TEN_MINUTES = 10*60*1000;
            urlc.setConnectTimeout( TIMEOUT_TEN_MINUTES );
            urlc.setReadTimeout( TIMEOUT_TEN_MINUTES );
            String oldCookies = username == null ? null : sessionCookies.get(username);
            if( oldCookies != null )
            {
                //set cookie for session support
                urlc.setRequestProperty("Cookie", oldCookies);
            }
            urlc.setDoOutput( true );
            try( DataOutputStream wr = new DataOutputStream( urlc.getOutputStream() ) )
            {
                wr.writeBytes( urlParameters );
                wr.flush();
            }

            //read cookies from server response
            List<String> cookies = urlc.getHeaderFields().get("Set-Cookie");
            if( cookies != null )
            {
                String cookieHeader = StreamEx.of(cookies).map( cookie -> TextUtil2.split( cookie, ';' )[0] ).joining( "; " );
                if(username != null)
                    sessionCookies.put(username, cookieHeader);
            }

            stringResponse = ApplicationUtils.readAsString( urlc.getInputStream() ); 
            JsonObject jsonObj = Json.parse( stringResponse ).asObject();
            if( jsonObj == null )
            {   
                log.log(Level.SEVERE, "Cannot parse server response: " + stringResponse );
                throw new Exception( "Cannot parse server response: " + stringResponse );
            }
            return jsonObj;
        }
        catch( Exception e )
        {
            log.log( Level.SEVERE, "Unknown error (username: " + username + ", action: " + action + "). Response: " + stringResponse, e );
            throw new BiosoftNetworkException(e, serverLink);
        }
    }
}
