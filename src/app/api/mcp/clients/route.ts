import { createHash, randomBytes } from "node:crypto";
import { NextRequest, NextResponse } from "next/server";
import { getDeviceAccount, supabaseRest } from "@/lib/device-auth";
import { mcposAppOrigin } from "@/lib/app-origin";
import { MCP_RESOURCE_URL, readOAuthBody } from "@/lib/mcp-oauth";

export const dynamic = "force-dynamic";

export async function GET(request: NextRequest) {
  const auth = await getDeviceAccount(request);
  if ("response" in auth) return auth.response;
  const listPath = `mcpos_mcp_clients?select=id,client_name,scopes,created_at,last_used_at,revoked_at,token_expires_at&user_id=eq.${auth.account.userId}&order=created_at.desc`;
  let response = await supabaseRest(listPath + "&dashboard_removed_at=is.null");
  if (!response.ok && (await response.clone().json().catch(() => null))?.code === "42703") response = await supabaseRest(listPath);
  if (!response.ok) return NextResponse.json({ error: "Could not load MCP clients." }, { status: 503 });
  return NextResponse.json({ clients: await response.json() }, { headers: { "Cache-Control": "no-store" } });
}

export async function POST(request: NextRequest) {
  const origin = mcposAppOrigin();
  if (!origin || request.headers.get("origin") !== origin) return NextResponse.json({ error: "Origin not allowed." }, { status: 403, headers: { "Cache-Control": "no-store" } });
  const auth = await getDeviceAccount(request);
  if ("response" in auth) return auth.response;
  let body: { client_name?: unknown; scopes?: unknown };
  try { const raw = await readOAuthBody(request); if (raw === null) throw new Error("invalid"); body = JSON.parse(raw); if (!body || typeof body !== "object" || Array.isArray(body)) throw new Error("invalid"); } catch { return NextResponse.json({ error: "Invalid request body." }, { status: 400 }); }
  const clientName = typeof body.client_name === "string" ? body.client_name.trim() : "";
  if (clientName.length < 1 || clientName.length > 80) {
    return NextResponse.json({ error: "Client name must be between 1 and 80 characters." }, { status: 400 });
  }

  const requestedScopes = Array.isArray(body.scopes) ? body.scopes.filter((scope): scope is string => typeof scope === "string") : [];
  if (requestedScopes.some(scope => !["screen.capture", "screen.accessibility", "files.read", "input.pointer", "input.keyboard", "browser.control"].includes(scope))) {
    return NextResponse.json({ error: "Unsupported MCP scope requested." }, { status: 400 });
  }
  const scopes = ["workspace.read", "desktop.status", ...new Set(requestedScopes)];

  const token = "mcpos_" + randomBytes(32).toString("base64url");
  const tokenHash = createHash("sha256").update(token).digest("hex");
  const expiresAt = new Date(Date.now() + 90 * 24 * 60 * 60 * 1000).toISOString();
  const response = await supabaseRest("mcpos_mcp_clients", {
    method: "POST",
    headers: { Prefer: "return=representation" },
    body: JSON.stringify({
      user_id: auth.account.userId,
      client_name: clientName,
      token_hash: tokenHash,
      token_expires_at: expiresAt,
      token_resource: MCP_RESOURCE_URL,
      scopes,
    }),
  });
  if (!response.ok) {
    console.error("McpOS MCP client creation failed:", response.status, (await response.text()).slice(0, 300));
    return NextResponse.json({ error: "Could not create the MCP client. Try again." }, { status: 503 });
  }
  const [client] = await response.json();
  return NextResponse.json({
    client: { id: client.id, client_name: client.client_name, scopes: client.scopes, created_at: client.created_at, token_expires_at: expiresAt },
    token,
    warning: "Copy this token now. It will not be shown again. It expires in 90 days.",
  }, { headers: { "Cache-Control": "no-store" } });
}

export async function DELETE(request: NextRequest) {
  const origin = mcposAppOrigin();
  if (!origin || request.headers.get("origin") !== origin) return NextResponse.json({ error: "Origin not allowed." }, { status: 403, headers: { "Cache-Control": "no-store" } });
  const auth = await getDeviceAccount(request);
  if ("response" in auth) return auth.response;
  let body: { client_id?: unknown; revoke_all?: unknown };
  try { const raw = await readOAuthBody(request); if (raw === null) throw new Error("invalid"); body = JSON.parse(raw); if (!body || typeof body !== "object" || Array.isArray(body)) throw new Error("invalid"); } catch { return NextResponse.json({ error: "Invalid request body." }, { status: 400 }); }
  const revokedAt = new Date().toISOString();
  if (body.revoke_all === true) {
    const response = await supabaseRest(`mcpos_mcp_clients?user_id=eq.${auth.account.userId}&revoked_at=is.null`, {
      method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ revoked_at: revokedAt }),
    });
    if (!response.ok) return NextResponse.json({ error: "Could not revoke all AI clients." }, { status: 503 });
    await supabaseRest(`mcpos_device_commands?user_id=eq.${auth.account.userId}&mcp_client_id=not.is.null&status=in.(queued,claimed)`, {
      method: "PATCH", headers: { Prefer: "return=minimal" },
      body: JSON.stringify({ status: "denied", error_message: "AI client session revoked before execution.", completed_at: revokedAt }),
    });
    await supabaseRest(`mcpos_device_commands?user_id=eq.${auth.account.userId}&mcp_client_id=not.is.null&status=eq.completed`, { method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ result: { consumed: true } }) });
    await supabaseRest(`mcpos_oauth_refresh_tokens?user_id=eq.${auth.account.userId}&revoked_at=is.null`, { method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ revoked_at: revokedAt }) });
    await supabaseRest("mcpos_device_audit", { method: "POST", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ user_id: auth.account.userId, event_type: "mcp.clients.revoked_all", outcome: "success", metadata: {} }) });
    return NextResponse.json({ ok: true, revokedAll: true });
  }
  if (typeof body.client_id !== "string" || !/^[0-9a-f-]{36}$/i.test(body.client_id)) {
    return NextResponse.json({ error: "A valid client_id is required." }, { status: 400 });
  }
  const response = await supabaseRest(`mcpos_mcp_clients?id=eq.${body.client_id}&user_id=eq.${auth.account.userId}&revoked_at=is.null`, {
    method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ revoked_at: revokedAt }),
  });
  if (!response.ok) return NextResponse.json({ error: "Could not revoke the MCP client." }, { status: 503 });
  await supabaseRest(`mcpos_device_commands?user_id=eq.${auth.account.userId}&mcp_client_id=eq.${body.client_id}&status=in.(queued,claimed)`, {
    method: "PATCH", headers: { Prefer: "return=minimal" },
    body: JSON.stringify({ status: "denied", error_message: "AI client session revoked before execution.", completed_at: revokedAt }),
  });
  await supabaseRest(`mcpos_device_commands?user_id=eq.${auth.account.userId}&mcp_client_id=eq.${body.client_id}&status=eq.completed`, { method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ result: { consumed: true } }) });
  await supabaseRest(`mcpos_oauth_refresh_tokens?mcp_client_id=eq.${body.client_id}&user_id=eq.${auth.account.userId}&revoked_at=is.null`, { method: "PATCH", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ revoked_at: revokedAt }) });
  await supabaseRest("mcpos_device_audit", { method: "POST", headers: { Prefer: "return=minimal" }, body: JSON.stringify({ user_id: auth.account.userId, event_type: "mcp.client.revoked", outcome: "success", metadata: { client_id: body.client_id } }) });
  return NextResponse.json({ ok: true });
}

export async function PATCH(request: NextRequest) {
  const origin = mcposAppOrigin();
  if (!origin || request.headers.get("origin") !== origin) return NextResponse.json({error:"Origin not allowed."},{status:403});
  const auth = await getDeviceAccount(request);
  if ("response" in auth) return auth.response;
  let body: {action?:unknown;client_id?:unknown};
  try { const raw=await readOAuthBody(request); if(raw===null)throw new Error("invalid"); body=JSON.parse(raw); if(!body||typeof body!=="object"||Array.isArray(body))throw new Error("invalid"); }
  catch { return NextResponse.json({error:"Invalid request body."},{status:400}); }
  if(body.action!=="remove_revoked"||typeof body.client_id!=="string"||!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(body.client_id))return NextResponse.json({error:"A revoked client ID is required."},{status:400});
  const response=await supabaseRest("rpc/remove_revoked_mcpos_connection",{method:"POST",body:JSON.stringify({p_user_id:auth.account.userId,p_connection_id:body.client_id,p_kind:"client"})});
  if(!response.ok)return NextResponse.json({error:"Could not remove revoked AI client."},{status:503});
  if(await response.json()!==true)return NextResponse.json({error:"AI client not found or not revoked."},{status:404});
  return NextResponse.json({ok:true},{headers:{"Cache-Control":"no-store"}});
}
