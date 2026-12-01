import { NextRequest, NextResponse } from "next/server";
import { getDeviceAccount, supabaseRest } from "@/lib/device-auth";
import { mcposAppOrigin } from "@/lib/app-origin";

export const dynamic = "force-dynamic";

export async function DELETE(
  request: NextRequest,
  context: { params: Promise<{ deviceId: string }> },
) {
  const result = await getDeviceAccount(request);
  if ("response" in result) return result.response;
  const { deviceId } = await context.params;
  if (!/^[0-9a-f-]{36}$/i.test(deviceId)) return NextResponse.json({ error: "Invalid device ID." }, { status: 400 });

  const revokedAt = new Date().toISOString();
  const device = await supabaseRest(
    `mcpos_devices?id=eq.${deviceId}&user_id=eq.${result.account.userId}&status=neq.revoked`,
    {
      method: "PATCH",
      headers: { Prefer: "return=representation" },
      body: JSON.stringify({ status: "revoked", revoked_at: revokedAt }),
    },
  );
  if (!device.ok) return NextResponse.json({ error: "Could not revoke this device." }, { status: 503 });
  const rows = await device.json();
  if (!rows.length) return NextResponse.json({ error: "Device not found or already revoked." }, { status: 404 });

  const credentials = await supabaseRest(`mcpos_device_credentials?device_id=eq.${deviceId}&revoked_at=is.null`, {
    method: "PATCH",
    headers: { Prefer: "return=minimal" },
    body: JSON.stringify({ revoked_at: revokedAt }),
  });
  if (!credentials.ok) return NextResponse.json({ error: "Device status was revoked, but credential invalidation failed. Retry immediately." }, { status: 503 });
  const audit = await supabaseRest("mcpos_device_audit", {
    method: "POST",
    headers: { Prefer: "return=minimal" },
    body: JSON.stringify({
      user_id: result.account.userId, device_id: deviceId,
      event_type: "device.revoked", outcome: "success", metadata: {},
    }),
  });
  if (!audit.ok) return NextResponse.json({ error: "Device was revoked, but the audit event could not be saved." }, { status: 503 });
  return NextResponse.json({ ok: true });
}

export async function PATCH(request: NextRequest, context: { params: Promise<{ deviceId: string }> }) {
  const origin = mcposAppOrigin();
  if (!origin || request.headers.get("origin") !== origin) return NextResponse.json({error:"Origin not allowed."},{status:403});
  const result = await getDeviceAccount(request);
  if ("response" in result) return result.response;
  const { deviceId } = await context.params;
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(deviceId)) return NextResponse.json({error:"Invalid device ID."},{status:400});
  const body = await request.json().catch(() => null);
  if (body?.action !== "remove_revoked") return NextResponse.json({error:"Unsupported action."},{status:400});
  const response = await supabaseRest("rpc/remove_revoked_mcpos_connection", {
    method:"POST",body:JSON.stringify({p_user_id:result.account.userId,p_connection_id:deviceId,p_kind:"device"}),
  });
  if (!response.ok) return NextResponse.json({error:"Could not remove revoked device."},{status:503});
  if (await response.json() !== true) return NextResponse.json({error:"Device not found or not revoked."},{status:404});
  return NextResponse.json({ok:true},{headers:{"Cache-Control":"no-store"}});
}
