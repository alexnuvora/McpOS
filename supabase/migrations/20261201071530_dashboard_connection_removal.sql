-- Dashboard removal is an archive, never deletion of command or audit history.
begin;
alter table public.mcpos_devices add column dashboard_removed_at timestamptz;
alter table public.mcpos_devices add constraint mcpos_device_removed_only_if_revoked
  check (dashboard_removed_at is null or status = 'revoked');
alter table public.mcpos_mcp_clients add column dashboard_removed_at timestamptz;
alter table public.mcpos_mcp_clients add constraint mcpos_client_removed_only_if_revoked
  check (dashboard_removed_at is null or revoked_at is not null);

create function public.remove_revoked_mcpos_connection(p_user_id uuid,p_connection_id uuid,p_kind text)
returns boolean language plpgsql security invoker set search_path='' as $$
declare v_removed timestamptz;
begin
  if p_kind='device' then
    select dashboard_removed_at into v_removed from public.mcpos_devices
      where id=p_connection_id and user_id=p_user_id and status='revoked' for update;
    if not found then return false; end if;
    if v_removed is not null then return true; end if;
    update public.mcpos_devices set dashboard_removed_at=pg_catalog.now()
      where id=p_connection_id and user_id=p_user_id and status='revoked';
    update public.mcpos_device_credentials set revoked_at=pg_catalog.now()
      where device_id=p_connection_id and revoked_at is null;
    update public.mcpos_device_permissions set enabled=false,updated_at=pg_catalog.now()
      where device_id=p_connection_id and enabled;
    insert into public.mcpos_device_audit(user_id,device_id,event_type,outcome,metadata)
      values(p_user_id,p_connection_id,'device.dashboard_removed','success','{}'::jsonb);
  elsif p_kind='client' then
    select dashboard_removed_at into v_removed from public.mcpos_mcp_clients
      where id=p_connection_id and user_id=p_user_id and revoked_at is not null for update;
    if not found then return false; end if;
    if v_removed is not null then return true; end if;
    update public.mcpos_mcp_clients set dashboard_removed_at=pg_catalog.now()
      where id=p_connection_id and user_id=p_user_id and revoked_at is not null;
    insert into public.mcpos_device_audit(user_id,event_type,outcome,metadata)
      values(p_user_id,'mcp.client.dashboard_removed','success',pg_catalog.jsonb_build_object('client_id',p_connection_id));
  else return false;
  end if;
  return true;
end;
$$;
revoke all on function public.remove_revoked_mcpos_connection(uuid,uuid,text) from public,anon,authenticated;
grant execute on function public.remove_revoked_mcpos_connection(uuid,uuid,text) to service_role;
notify pgrst, 'reload schema';
commit;
