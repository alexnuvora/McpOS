"use client";

import { useCallback, useEffect, useState } from "react";
import Link from "next/link";
import { ArrowLeft, Copy, KeyRound, Plus, RefreshCw, ShieldCheck, Trash2 } from "lucide-react";

type Client = { id: string; client_name: string; scopes: string[]; created_at: string; last_used_at: string | null; revoked_at: string | null; token_expires_at: string | null };

export default function IntegrationsPage() {
  const [clients, setClients] = useState<Client[]>([]);
  const [name, setName] = useState("Claude Desktop");
  const [allowScreenCapture, setAllowScreenCapture] = useState(false);
  const [allowAccessibility, setAllowAccessibility] = useState(false);
  const [allowFilesRead, setAllowFilesRead] = useState(false);
  const [allowPointer, setAllowPointer] = useState(false);
  const [allowKeyboard, setAllowKeyboard] = useState(false);
  const [allowBrowser, setAllowBrowser] = useState(false);
  const [token, setToken] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");

  const load = useCallback(async () => {
    setBusy(true); setError("");
    try {
      const response = await fetch("/api/mcp/clients", { cache: "no-store" });
      const data = await response.json();
      if (!response.ok) throw new Error(data.error ?? "Could not load MCP clients.");
      setClients(data.clients as Client[]);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not load MCP clients.");
    } finally { setBusy(false); }
  }, []);

  useEffect(() => { const initial = window.setTimeout(() => void load(), 0); return () => window.clearTimeout(initial); }, [load]);

  async function createClient() {
    setBusy(true); setError(""); setMessage(""); setToken("");
    try {
      const response = await fetch("/api/mcp/clients", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ client_name: name, scopes: [...(allowScreenCapture ? ["screen.capture"] : []), ...(allowAccessibility ? ["screen.accessibility"] : []), ...(allowFilesRead ? ["files.read"] : []), ...(allowPointer ? ["input.pointer"] : []), ...(allowKeyboard ? ["input.keyboard"] : []), ...(allowBrowser ? ["browser.control"] : [])] }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(data.error ?? "Could not create MCP client.");
      setToken(data.token);
      setMessage("Client created. Copy the token now; it will not be shown again. It expires in 90 days.");
      await load();
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not create MCP client.");
    } finally { setBusy(false); }
  }

  async function revokeClient(id: string) {
    if (!window.confirm("Revoke this AI client? It will immediately lose access to McpOS.")) return;
    setBusy(true); setError(""); setMessage("");
    try {
      const response = await fetch("/api/mcp/clients", {
        method: "DELETE",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ client_id: id }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(data.error ?? "Could not revoke MCP client.");
      setMessage("AI client revoked.");
      await load();
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not revoke MCP client.");
    } finally { setBusy(false); }
  }

  async function removeClient(id: string) {
    if(!window.confirm("Remove this revoked AI connection from the dashboard? Its security history will be retained."))return;
    setBusy(true);setError("");setMessage("");
    try{
      const response=await fetch("/api/mcp/clients",{method:"PATCH",headers:{"Content-Type":"application/json"},body:JSON.stringify({action:"remove_revoked",client_id:id})});
      const data=await response.json();
      if(!response.ok)throw new Error(data.error??"Could not remove AI connection.");
      await load();setMessage("Revoked AI connection removed.");
    }catch(reason){setError(reason instanceof Error?reason.message:"Could not remove AI connection.");}
    finally{setBusy(false);}
  }

  async function revokeAllClients() {
    if (!window.confirm("Revoke every active AI client key? All connected AI clients will immediately lose McpOS access.")) return;
    setBusy(true); setError(""); setMessage("");
    try {
      const response = await fetch("/api/mcp/clients", { method: "DELETE", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ revoke_all: true }) });
      const data = await response.json();
      if (!response.ok) throw new Error(data.error ?? "Could not revoke AI sessions.");
      setMessage("All active AI client keys have been revoked.");
      await load();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not revoke AI sessions."); }
    finally { setBusy(false); }
  }

  async function copyToken() {
    try { await navigator.clipboard.writeText(token); setMessage("Token copied. Store it securely in your AI client."); }
    catch { setMessage("Select and copy the token manually."); }
  }

  return <main className="min-h-screen bg-[#0a0e15] px-4 py-8 text-slate-100 sm:px-8">
    <div className="mx-auto max-w-4xl">
      <Link href="/" className="mb-7 inline-flex items-center gap-2 text-sm text-slate-400 hover:text-white"><ArrowLeft size={15}/> Back to dashboard</Link>
      <div className="mb-8 flex items-start gap-3">
        <div className="rounded-xl bg-indigo-500/15 p-3 text-indigo-300"><KeyRound size={22}/></div>
        <div><div className="text-xs font-semibold uppercase tracking-widest text-indigo-300">Integrations</div><h1 className="mt-1 text-3xl font-semibold">AI client connections</h1><p className="mt-2 max-w-2xl text-sm leading-6 text-slate-400">Connect ChatGPT Enterprise through OAuth 2.1, or create separate revocable bearer keys for Claude Desktop and other compatible MCP clients.</p></div>
      </div>

      <section className="mb-6 rounded-2xl border border-[#293345] bg-[#111824] p-5">
        <div className="mb-4 flex items-center gap-2 text-sm font-semibold"><ShieldCheck size={17} className="text-emerald-300"/> Permission-first access</div>
        <p className="text-sm leading-6 text-slate-400">Each client starts with workspace.read and desktop.status. Screen capture, Windows application discovery, approved-folder reading, pointer clicks, text entry and isolated browser automation are optional per-client scopes. Sensitive actions also require the relevant Windows-local consent switch; pointer, keyboard and browser interactions require a separate local approval for each action. Folder access is read-only and limited to folders explicitly selected on the paired PC.</p>
        <div className="mt-4 grid gap-2 text-xs text-slate-400 sm:grid-cols-2">
          <div className="rounded-lg bg-[#0c121c] p-3">Default: workspace.read, desktop.status</div>
          <div className="rounded-lg bg-[#0c121c] p-3">Optional: screen.capture / screen.accessibility / files.read / input.pointer / input.keyboard / browser.control</div>
        </div>
      </section>

      <section className="mb-6 rounded-2xl border border-indigo-400/30 bg-[#111824] p-5">
        <div className="mb-2 flex items-center gap-2 text-sm font-semibold"><ShieldCheck size={17} className="text-indigo-300"/> ChatGPT Enterprise connection</div>
        <p className="text-sm leading-6 text-slate-400">ChatGPT connects using OAuth 2.1 + PKCE. It registers itself automatically, then asks you to sign in to McpOS and approve the requested permissions. You do not need to generate or paste a bearer key for ChatGPT.</p>
        <div className="mt-4 rounded-lg bg-[#0c121c] p-3">
          <div className="text-[11px] uppercase tracking-wider text-slate-500">Remote MCP endpoint</div>
          <code className="mt-1 block break-all text-xs text-indigo-200">{(process.env.NEXT_PUBLIC_APP_URL || "https://mcpos-dashboard.netlify.app").replace(/\/$/, "") + "/api/mcp"}</code>
        </div>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-xs leading-5 text-slate-400">
          <li>In your Enterprise workspace, make sure your account has permission to create custom MCP connectors.</li>
          <li>In ChatGPT on the web, open Plugins → + → Add custom MCP server (or Workspace Settings → Apps → Create).</li>
          <li>Enter the endpoint above, name it McpOS Desktop, and select OAuth authentication.</li>
          <li>Scan tools, create the app, then sign in to McpOS when ChatGPT opens the authorisation page.</li>
          <li>Review the permissions and approve. Test the app in a new chat.</li>
        </ol>
        <p className="mt-3 text-xs text-slate-500">OAuth discovery is published at /.well-known/oauth-protected-resource and /.well-known/oauth-authorization-server. Access tokens expire after one hour and refresh tokens rotate. Revoke the session below at any time.</p>
        <a href="https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt" target="_blank" rel="noreferrer" className="mt-3 inline-flex text-xs font-medium text-indigo-300 hover:text-indigo-200">Open ChatGPT connection instructions ↗</a>
      </section>

      <section className="mb-6 rounded-2xl border border-[#293345] bg-[#111824] p-5">
        <h2 className="text-base font-semibold">Create a bearer key (Claude Desktop / other MCP clients)</h2>
        <p className="mt-1 text-xs text-slate-500">Use one key per client so you can revoke access independently. New bearer keys expire after 90 days; create a replacement before expiry. Existing legacy keys should be rotated manually. ChatGPT Enterprise uses the OAuth connection below and does not need a copied key.</p>
        <div className="mt-4 flex flex-col gap-3 sm:flex-row">
          <input value={name} onChange={event=>setName(event.target.value)} maxLength={80} placeholder="Client name" className="min-w-0 flex-1 rounded-lg border border-[#30394a] bg-[#0c121c] px-3 py-2.5 text-sm outline-none focus:border-indigo-400"/>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowScreenCapture} onChange={event=>setAllowScreenCapture(event.target.checked)} className="accent-indigo-500"/> Allow screen capture for this key</label>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowAccessibility} onChange={event=>setAllowAccessibility(event.target.checked)} className="accent-indigo-500"/> Allow Windows application understanding</label>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowFilesRead} onChange={event=>setAllowFilesRead(event.target.checked)} className="accent-indigo-500"/> Allow read-only access to locally approved folders</label>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowPointer} onChange={event=>setAllowPointer(event.target.checked)} className="accent-indigo-500"/> Allow pointer clicks (local approval every time)</label>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowKeyboard} onChange={event=>setAllowKeyboard(event.target.checked)} className="accent-indigo-500"/> Allow text entry (local approval every time)</label>
          <label className="flex items-center gap-2 rounded-lg border border-[#30394a] px-3 py-2 text-xs text-slate-300"><input type="checkbox" checked={allowBrowser} onChange={event=>setAllowBrowser(event.target.checked)} className="accent-indigo-500"/> Allow isolated browser automation (local approval every action)</label>
          <button disabled={busy||!name.trim()} onClick={()=>void createClient()} className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-semibold text-white hover:bg-indigo-400 disabled:opacity-50"><Plus size={15}/> Generate key</button>
        </div>
        {token&&<div className="mt-4 rounded-xl border border-emerald-400/30 bg-emerald-400/5 p-4">
          <div className="mb-2 text-xs font-semibold text-emerald-300">New client token — copy it now</div>
          <div className="flex flex-col gap-2 sm:flex-row"><code className="min-w-0 flex-1 break-all rounded-lg bg-[#080d14] p-3 text-xs text-slate-200">{token}</code><button onClick={()=>void copyToken()} className="inline-flex items-center justify-center gap-2 rounded-lg border border-emerald-400/30 px-3 py-2 text-xs text-emerald-200"><Copy size={14}/> Copy token</button></div>
          <p className="mt-2 text-xs text-slate-400">Do not share this key in chat or commit it to GitHub. If lost, revoke it and generate another.</p>
        </div>}
        {message&&<p className="mt-3 text-xs text-emerald-300">{message}</p>}
        {error&&<p className="mt-3 text-xs text-rose-300">{error}</p>}
      </section>

      <section className="rounded-2xl border border-[#293345] bg-[#111824] p-5">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3"><div><h2 className="text-base font-semibold">Registered AI clients</h2><p className="mt-1 text-xs text-slate-500">Revoke one key or all active AI sessions instantly.</p></div><div className="flex items-center gap-2"><button onClick={()=>void revokeAllClients()} disabled={busy||!clients.some(client=>!client.revoked_at)} className="rounded-lg border border-rose-400/30 px-3 py-2 text-xs text-rose-300 hover:bg-rose-400/10 disabled:opacity-40">Revoke all sessions</button><button onClick={()=>void load()} disabled={busy} aria-label="Refresh" className="rounded-lg border border-[#30394a] p-2 text-slate-400 hover:text-white"><RefreshCw size={15}/></button></div></div>
        {clients.length===0?<p className="rounded-lg border border-dashed border-[#30394a] p-5 text-center text-sm text-slate-500">No AI clients created yet.</p>:<div className="space-y-2">{clients.map(client=><div key={client.id} className="flex flex-col justify-between gap-3 rounded-xl border border-[#252d3a] bg-[#0c121c] p-4 sm:flex-row sm:items-center"><div className="min-w-0"><div className="font-medium">{client.client_name}</div><div className="mt-1 text-xs text-slate-500">Created {new Date(client.created_at).toLocaleString()} · {client.scopes.join(", ")}</div><div className="mt-1 text-xs text-slate-500">{client.revoked_at?"Revoked":client.last_used_at?"Last used "+new Date(client.last_used_at).toLocaleString():"Never used"}</div>{!client.revoked_at&&<div className="mt-1 text-xs text-slate-500">{client.token_expires_at?"Access credential expiry: "+new Date(client.token_expires_at).toLocaleString()+" (OAuth may renew automatically)":"Legacy credential without expiry — rotate or revoke"}</div>}</div>{client.revoked_at?<button disabled={busy} onClick={()=>void removeClient(client.id)} className="text-xs text-slate-300 hover:text-white disabled:opacity-40">Remove</button>:<button disabled={busy} onClick={()=>void revokeClient(client.id)} className="inline-flex items-center justify-center gap-2 self-start rounded-lg border border-rose-400/20 px-3 py-2 text-xs text-rose-300 hover:bg-rose-400/10 disabled:opacity-50"><Trash2 size={13}/> Revoke</button>}</div>)}</div>}
      </section>
      <section className="mt-6 rounded-2xl border border-[#293345] bg-[#111824] p-5">
        <h2 className="font-semibold">MCP server address</h2>
        <code className="mt-3 block break-all rounded-lg bg-[#080d14] p-3 text-sm text-indigo-200">{(process.env.NEXT_PUBLIC_APP_URL || "https://mcpos-dashboard.netlify.app").replace(/\/$/, "") + "/api/mcp"}</code>
        <p className="mt-2 text-xs leading-5 text-slate-500">Use OAuth from ChatGPT Enterprise. For Claude Desktop, generate a separate bearer key above and follow the setup guide.</p>
      </section>
    </div>
  </main>;
}
