# Enable geneXplain MCP in Gemini Enterprise

**Runbook for platform and Google administrators** · Tested 22 December 2026 on platform.genexplain.com (BioUML `gxp_stable`)

Install the connector once in Gemini Enterprise. Each employee signs in with their own BioStore account. The organization’s OAuth client identifies the connector. BioStore controls each employee’s license and project access.

**Verified in the pilot** — The administrator completed **Verify** and a second employee received a separate BioUML sign-in prompt. Test project isolation and analysis execution before wider rollout.

## 1. Prepare a pilot

- The Google administrator needs permission to add an MCP server. Choose a second employee with Gemini Enterprise access. Limit rollout to the pilot group where possible.
- The BioStore administrator should confirm both users can sign in to [geneXplain Platform](https://platform.genexplain.com/) and have the required licenses. Identify a harmless private project for each user to check access.
- The platform administrator supplies a dedicated OAuth client ID and secret for this installation. Use the registration procedure below if needed. Store the pair in an approved password manager and share it securely with the Google administrator.

**Keep credentials separate.** Never enter an employee password, personal token or BioStore quota `serverSecret` in the connector settings.

## 2. Configure Gemini Enterprise

In the Google administration interface, open **Add MCP server**. Use these values.

| Field | Setting |
|---|---|
| Server URL | `https://platform.genexplain.com/biouml/mcp` |
| Authentication method | OAuth 2.0 |
| Client ID | Registered client ID beginning with `mcp_cl_` |
| Client secret | Matching OAuth client secret |
| Authorisation URL | `https://platform.genexplain.com/biouml/oauth/authorize` |
| Authorisation URL parameters | Leave blank |
| Token URL | `https://platform.genexplain.com/biouml/oauth/token` |
| Scopes | Leave blank |
| Enable PKCE support | **Checked** (S256) |
| Use HTTP basic authentication | **Checked** (OAuth client authentication) |
| Skills | Leave empty for the pilot |

1. Click **Verify**. Allow the popup and sign in to BioUML with your own BioStore account.
2. After verification succeeds, click **Create**. Confirm that the pilot employee can access the connector.
3. Keep the saved OAuth credentials available for administration. Employees never need to enter them.

## 3. Verify employee access

1. Have the employee open Gemini Enterprise in a separate browser profile with their own Google account and no existing BioUML session.
2. Start a new conversation and select the geneXplain connector if needed. Try this read-only prompt.

   > Use the geneXplain connector to list the names of my available projects. Do not change any data.

3. The employee should receive a BioUML sign-in prompt. Have them sign in with their own BioStore account. Compare the returned projects with their account in the web platform.
4. Confirm the employee sees their private test project and cannot see the administrator’s private test project. Shared projects may appear for both users.
5. If analysis access is required, run a small approved analysis on sample data in the employee’s test project. Confirm the job owner, completion and output location. This may consume computation time.

**Stop rollout** if the employee sees the administrator’s private data. Disable or restrict the connector and investigate session ownership. If no prompt appears, repeat with a clean browser profile and check actual project access.

## 4. Troubleshoot

| Symptom | Action |
|---|---|
| Verify is disabled | Fill in both client fields and all required URLs. |
| Unknown client ID | Check the ID against the registration on this exact platform. A made-up ID fails. |
| Redirect URI not registered | Compare the decoded `redirect_uri` in the popup with the registered value. Match it exactly, including any trailing slash. Never share the full popup URL. |
| PKCE error | Enable PKCE and start a fresh verification. BioUML requires S256. |
| Login succeeds but token exchange fails | Check the matching secret, token URL and HTTP basic checkbox. Retry from Verify. |
| Employee cannot find connector | Check the Google account, Gemini entitlement and connector assignment. |
| Employee lacks expected projects | Check the signed-in BioStore account, license membership and project permissions. |
| “BioStore rejected the quota credentials” | Follow the platform check below. Changing the employee’s quota will not resolve this error. |

### Platform check after migration

For quota-enabled installations, compare the platform’s `conf/security.properties` settings with the corresponding BioStore server record. For this deployment, `securityProviderServer` is `platform.genexplain.com` and `securityProviderLink` is `https://store.genexplain.com`. Confirm that both sides have the same `serverSecret` without printing it. A missing BioStore-side secret caused this incident after migration.

If the problem persists, check BioStore’s `getQuota` rejection logs and whether the application recognizes the request as HTTPS. An HTTP 200 response can still contain `type=unauthorized`. Retry the pilot analysis after correcting the server configuration.

## Appendix — Register a confidential OAuth client

**Platform administrator only.** Skip this step if you already have the pair for this installation. Each successful registration creates another client. The callback observed in the Google pilot was exactly

`https://vertexaisearch.cloud.google.com/oauth-redirect`

Check the [live OAuth metadata](https://platform.genexplain.com/biouml/oauth/.well-known/oauth-authorization-server) before registering. Confirm the platform host, registration endpoint, authorization code grant, S256 and `client_secret_basic`. This procedure uses per-user authorization codes. The client secret alone does not grant access to projects.

Run the following on a trusted Linux workstation with Python 3. It generates a random secret and saves the returned credentials in a private temporary file. Only the filename is printed. The JSON file contains a live secret.

```bash
python3 - <<'PY'
import json, secrets, tempfile, urllib.request

base = "https://platform.genexplain.com/biouml/oauth"
callback = "https://vertexaisearch.cloud.google.com/oauth-redirect"
secret = secrets.token_urlsafe(36)
payload = {
    "client_name": "geneXplain Gemini Enterprise",
    "redirect_uris": [callback],
    "client_secret": secret,
}
request = urllib.request.Request(
    base + "/register", data=json.dumps(payload).encode(),
    headers={"Content-Type": "application/json"})
with urllib.request.urlopen(request, timeout=20) as response:
    client = json.load(response)
if (client.get("token_endpoint_auth_method") != "client_secret_basic"
        or client.get("client_secret") != secret
        or client.get("redirect_uris") != [callback]
        or not client.get("client_id", "").startswith("mcp_cl_")):
    raise SystemExit("Unexpected registration response. Check with admin.")
with tempfile.NamedTemporaryFile(
        mode="w", prefix="gemini-mcp-", suffix=".json",
        delete=False) as output:
    json.dump({"client_id": client["client_id"],
               "client_secret": secret}, output, indent=2)
print(output.name)
PY
```

Open the file locally, transfer both values to the password manager, and remove the temporary file once saved. Keep secrets out of tickets, chat, source control and screenshots.

**Maintenance.** Production code on `gxp_stable` stores dynamic client registrations in the BioUML support database table `mcp_oauth_clients` with a secret hash. Preserve this database during migrations. Restart persistence was confirmed in source only. After a migration or scheduled restart, repeat verification and the employee test. For a lost or exposed secret, coordinate retirement of the old client and grants with the platform administrator, register a replacement and update Gemini. Creating a replacement alone leaves the old registration in place.
