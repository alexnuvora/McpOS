-- Disposable local test only. All fixtures roll back.
begin;
insert into auth.users(id) values ('a1111111-1111-4111-8111-111111111111'),('a2222222-2222-4222-8222-222222222222');
insert into public.mcpos_pairing_codes(user_id,code_hash,device_name,platform,expires_at) values
('a1111111-1111-4111-8111-111111111111','ci-android-pair','CI Android','android',now()+interval '5 minutes'),
('a2222222-2222-4222-8222-222222222222','ci-windows-pair','CI Windows','windows',now()+interval '5 minutes'),
('a1111111-1111-4111-8111-111111111111','ci-expired-pair','Expired Android','android',now()-interval '1 minute');
set local role service_role;
do $$
declare a uuid; w uuid; code_used timestamptz;
begin
  begin
    perform public.complete_mcpos_android_pairing('ci-windows-pair','ci-invalid-android');
    raise exception 'Android consumed Windows code' using errcode='P0002';
  exception when sqlstate 'P0001' then null; end;
  begin
    perform public.complete_mcpos_pairing('ci-android-pair','ci-invalid-windows');
    raise exception 'Windows consumed Android code' using errcode='P0002';
  exception when sqlstate 'P0001' then null; end;
  begin
    perform public.complete_mcpos_android_pairing('ci-expired-pair','ci-invalid-expired');
    raise exception 'Expired code accepted' using errcode='P0002';
  exception when sqlstate 'P0001' then null; end;
  select consumed_at into code_used from public.mcpos_pairing_codes where code_hash='ci-android-pair';
  if code_used is not null then raise exception 'Failed attempt consumed code'; end if;
  a := (public.complete_mcpos_android_pairing('ci-android-pair','ci-android-token')->>'device_id')::uuid;
  w := (public.complete_mcpos_pairing('ci-windows-pair','ci-windows-token')->>'device_id')::uuid;
  if a is null or w is null or a=w then raise exception 'Invalid device identities'; end if;
  if not exists(select 1 from public.mcpos_devices where id=a and platform='android' and user_id='a1111111-1111-4111-8111-111111111111') then raise exception 'Android ownership mismatch'; end if;
  if not exists(select 1 from public.mcpos_devices where id=w and platform='windows' and user_id='a2222222-2222-4222-8222-222222222222') then raise exception 'Windows ownership mismatch'; end if;
  if (select count(*) from public.mcpos_device_permissions where device_id=a and not enabled) <> 9 then raise exception 'Unexpected initial permissions'; end if;
  if not exists(select 1 from public.mcpos_device_credentials where device_id=a and token_hash='ci-android-token') then raise exception 'Android credential missing'; end if;
  begin
    perform public.complete_mcpos_android_pairing('ci-android-pair','ci-replayed-token');
    raise exception 'Code replay accepted' using errcode='P0002';
  exception when sqlstate 'P0001' then null; end;
  if public.claim_mcpos_device_command('ci-android-token') is not null then raise exception 'Unexpected command'; end if;
  update public.mcpos_devices set status='revoked',revoked_at=now() where id=a;
  begin
    perform public.claim_mcpos_device_command('ci-android-token');
    raise exception 'Revoked device accepted' using errcode='P0002';
  exception when sqlstate 'P0001' then null; end;
  if has_function_privilege('anon','public.complete_mcpos_android_pairing(text,text)','EXECUTE') or has_function_privilege('authenticated','public.complete_mcpos_android_pairing(text,text)','EXECUTE') then raise exception 'Android RPC publicly executable'; end if;
  raise notice 'Android and Windows platform isolation, one-time pairing, credential ownership, default permissions and revocation passed';
end $$;
rollback;
