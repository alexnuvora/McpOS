import test from "node:test";
import assert from "node:assert/strict";
import { createHash, randomBytes, randomUUID } from "node:crypto";
import { createClient } from "@supabase/supabase-js";
const base=process.env.MCPOS_TEST_APP_URL, db=process.env.MCPOS_TEST_SUPABASE_URL, key=process.env.MCPOS_TEST_SERVICE_ROLE_KEY;
for(const v of [base,db]){const u=new URL(v);assert.equal(u.hostname,"127.0.0.1");assert.equal(u.protocol,"http:");}
assert.equal(process.env.MCPOS_ENFORCE_SUBSCRIPTIONS,"false");
const admin=createClient(db,key,{auth:{persistSession:false,autoRefreshToken:false}});
const hash=t=>createHash("sha256").update(t).digest("hex");
test("Android status and capture require a local session; Windows remains the default",async()=>{
 const created=await admin.auth.admin.createUser({email:"billing-ci@example.invalid",password:"fixture-"+randomUUID(),email_confirm:true});
 assert.ifError(created.error);
 const uid=created.data.user.id, phone=randomUUID(), pc=randomUUID();
 const token="mcpos_"+randomBytes(32).toString("base64url"), deviceToken=randomBytes(32).toString("base64url");
 try{
  assert.ifError((await admin.from("mcpos_mcp_clients").insert({user_id:uid,client_name:"Android CI",token_hash:hash(token),scopes:["workspace.read","desktop.status","screen.capture","screen.accessibility","input.pointer","input.keyboard"]})).error);
  assert.ifError((await admin.from("mcpos_devices").insert([{id:phone,user_id:uid,device_name:"Phone fixture",platform:"android",status:"online",last_seen_at:new Date().toISOString()},{id:pc,user_id:uid,device_name:"PC fixture",platform:"windows",status:"online",last_seen_at:new Date().toISOString()}])).error);
  assert.ifError((await admin.from("mcpos_device_credentials").insert({device_id:phone,token_hash:hash(deviceToken)})).error);
  assert.ifError((await admin.from("mcpos_device_permissions").insert([{device_id:phone,capability:"desktop.status",enabled:false},{device_id:pc,capability:"desktop.status",enabled:true},...["screen.capture","screen.accessibility","input.pointer","input.keyboard","apps.launch"].map(capability=>({device_id:phone,capability,enabled:false}))])).error);
  async function call(name,args={}){
   const r=await fetch(base+"/api/mcp",{method:"POST",headers:{Authorization:"Bearer "+token,"Content-Type":"application/json",Accept:"application/json, text/event-stream","MCP-Protocol-Version":"2025-06-18"},body:JSON.stringify({jsonrpc:"2.0",id:1,method:"tools/call",params:{name,arguments:args}})});
   assert.equal(r.status,200);const b=await r.json();assert.ok(b.result);return b.result;
  }
  async function beat(body){
   const r=await fetch(db+"/functions/v1/device-heartbeat",{method:"POST",headers:{apikey:key,Authorization:"Bearer "+deviceToken,"Content-Type":"application/json"},body:JSON.stringify(body)});
   assert.equal(r.status,200);assert.equal((await r.json()).device_id,phone);
  }
  assert.equal((await call("mcpos_request_desktop_status",{deviceId:phone})).isError,true);
  assert.equal((await call("mcpos_capture_screen",{deviceId:phone})).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1});
  const status=await call("mcpos_request_desktop_status",{deviceId:phone});assert.notEqual(status.isError,true);
  const capture=await call("mcpos_capture_screen",{deviceId:phone});assert.notEqual(capture.isError,true);
  assert.equal((await call("mcpos_capture_screen",{deviceId:phone,displayId:0})).isError,true);
  const defaultStatus=await call("mcpos_request_desktop_status");assert.notEqual(defaultStatus.isError,true);
  const rows=await admin.from("mcpos_device_commands").select("id,device_id,command").eq("user_id",uid);
  assert.ifError(rows.error);assert.equal(rows.data.length,3);
  assert.equal(rows.data.find(x=>x.id===JSON.parse(status.content[0].text).commandId).device_id,phone);
  assert.equal(rows.data.find(x=>x.id===JSON.parse(capture.content[0].text).commandId).device_id,phone);
  assert.equal(rows.data.find(x=>x.id===JSON.parse(defaultStatus.content[0].text).commandId).device_id,pc);
  const advertised=await call("mcpos_status");
  assert.ok(JSON.parse(advertised.content[0].text).availableTools.includes("mcpos_android_action"));
  const pkg="com.example.testapp";
  const action=(args)=>call("mcpos_android_action",{deviceId:phone,packageName:pkg,waitMs:0,...args});
  assert.equal((await action({action:"snapshot"})).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true});
  assert.equal((await action({action:"tap",x:0.4})).isError,true);
  assert.equal((await action({action:"swipe",x:0.4,y:0.4,endX:0.6})).isError,true);
  assert.equal((await action({action:"snapshot",deviceId:pc})).isError,true);
  assert.equal((await action({action:"launch",packageName:"com.android.settings"})).isError,true);
  assert.equal((await action({action:"launch",packageName:"com.azure.authenticator"})).isError,true);
  assert.equal((await action({action:"snapshot",afterScreenshot:true})).isError,true);
  const expected=[
    [{action:"snapshot"},"desktop.accessibility"],
    [{action:"tap",x:0.4,y:0.5,afterScreenshot:true},"input.pointer.click"],
    [{action:"tap",x:0.4,y:0.5,afterScreenshot:false},"input.pointer.click"],
    [{action:"swipe",x:0.4,y:0.5,endX:0.6,endY:0.6},"input.pointer.scroll"],
    [{action:"scroll",direction:"down"},"input.pointer.scroll"],
    [{action:"text",text:"CI test"},"input.keyboard.type"],
    [{action:"key",key:"back"},"input.keyboard.shortcut"],
    [{action:"launch"},"desktop.launch"]
  ];
  for(const [args,command] of expected){
    const res=await action(args);assert.notEqual(res.isError,true,JSON.stringify(res.content));
    const id=JSON.parse(res.content[0].text).commandId;
    const q=await admin.from("mcpos_device_commands").select("command,device_id,payload").eq("id",id).single();
    assert.ifError(q.error);assert.equal(q.data.command,command);assert.equal(q.data.device_id,phone);
    assert.equal(q.data.payload.android,true);assert.equal(q.data.payload.package,pkg);
    assert.equal(q.data.payload.after,args.action!=="snapshot"&&args.afterScreenshot!==false);
  }
  const drag={action:"drag",x:0.4,y:0.5,endX:0.6,endY:0.6,durationMs:900};
  const batch={action:"batch",steps:[{action:"tap",x:0.4,y:0.5},drag,{action:"scroll",direction:"down",gestureFallback:true}],afterScreenshot:true};
  assert.equal((await action(drag)).isError,true);
  assert.equal((await action(batch)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true,android_control_version:2});
  const version=await admin.from("mcpos_devices").select("relay_version").eq("id",phone).single();assert.ifError(version.error);assert.equal(version.data.relay_version,5);
  for(const args of [drag,batch,{action:"scroll",direction:"down",gestureFallback:true}]){
    const res=await action(args);assert.notEqual(res.isError,true,JSON.stringify(res.content));
    const id=JSON.parse(res.content[0].text).commandId;
    const q=await admin.from("mcpos_device_commands").select("command,device_id,payload").eq("id",id).single();
    assert.ifError(q.error);assert.equal(q.data.command,"input.pointer.scroll");assert.equal(q.data.device_id,phone);assert.equal(q.data.payload.action,args.action);
    if(args.steps)assert.deepEqual(q.data.payload.steps,args.steps);
  }
  for(const args of [{action:"drag",x:0.5,y:0.5},{...drag,durationMs:200},{action:"batch",steps:[{action:"tap",x:0.5}]},{action:"batch",steps:[]},{action:"batch",steps:Array(7).fill(drag)},{action:"batch",steps:[{action:"text",text:"no"}]},{...batch,deviceId:pc}]){
    assert.equal((await action(args)).isError,true,JSON.stringify(args));
  }
  const observe={action:"observe",afterScreenshot:true};
  const region={left:0.1,top:0.2,right:0.6,bottom:0.8,minChanged:0.12};
  const visualBatch={action:"visual_batch",steps:[{...drag,verifyRegion:region}],afterScreenshot:true};
  assert.equal((await action(observe)).isError,true);
  assert.equal((await action(visualBatch)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true,android_control_version:3});
  async function queuedCount(){
    const result=await admin.from("mcpos_device_commands").select("id",{count:"exact",head:true}).eq("device_id",phone);
    assert.ifError(result.error);return result.count;
  }
  // Simulate a companion completing a tap while the original MCP request is open.
  const tap=action({action:"tap",x:0.314,y:0.271,waitMs:undefined});
  let command;
  for(let i=0;i<60&&!command;i++){
    await new Promise(resolve=>setTimeout(resolve,50));
    const lookup=await admin.from("mcpos_device_commands").select("id,payload").eq("device_id",phone).contains("payload",{x:0.314,y:0.271}).maybeSingle();
    assert.ifError(lookup.error);command=lookup.data;
  }
  assert.ok(command?.payload.after);
  const image="/9j/2Q==";
  const done=await admin.from("mcpos_device_commands").update({status:"completed",claimed_at:new Date().toISOString(),completed_at:new Date().toISOString(),result:{platform:"android",action:"tap",image_base64:image,mime_type:"image/jpeg"}}).eq("id",command.id);
  assert.ifError(done.error);
  const inline=await tap;
  assert.equal(JSON.parse(inline.content[0].text).commandId,command.id);
  assert.deepEqual(inline.content.filter(item=>item.type==="image"),[{type:"image",data:image,mimeType:"image/jpeg"}]);
  const priorCount=await queuedCount();
  const waiting=await action({...observe,waitMs:400});
  assert.equal(await queuedCount(),priorCount+1,"polling must not duplicate commands");
  const pending=JSON.parse(waiting.content[0].text);
  assert.equal(pending.status,"pending");
  const pendingRow=await admin.from("mcpos_device_commands").select("payload,status").eq("id",pending.commandId).single();
  assert.ifError(pendingRow.error);assert.equal(pendingRow.data.status,"queued");
  assert.equal(pendingRow.data.payload.waitMs,undefined);
  const v6=await admin.from("mcpos_devices").select("relay_version").eq("id",phone).single();assert.ifError(v6.error);assert.equal(v6.data.relay_version,6);
  for(const [args,expectedCommand] of [[observe,"desktop.accessibility"],[visualBatch,"input.pointer.scroll"]]){
    const res=await action(args);assert.notEqual(res.isError,true,JSON.stringify(res.content));
    const id=JSON.parse(res.content[0].text).commandId;
    const q=await admin.from("mcpos_device_commands").select("command,payload").eq("id",id).single();
    assert.ifError(q.error);assert.equal(q.data.command,expectedCommand);assert.equal(q.data.payload.action,args.action);assert.equal(q.data.payload.after,true);
    if(args.steps)assert.deepEqual(q.data.payload.steps,args.steps);
  }
  for(const args of [{...observe,afterScreenshot:false},{...visualBatch,afterScreenshot:false},{...visualBatch,steps:[drag]},{...visualBatch,steps:[{...drag,verifyRegion:{...region,right:0.11}}]},{...visualBatch,steps:[{...drag,verifyRegion:{...region,minChanged:0}}]},{...visualBatch,action:"batch"},{...visualBatch,deviceId:pc}]){
    assert.equal((await action(args)).isError,true,JSON.stringify(args));
  }
  const extended={...visualBatch,steps:Array(30).fill({...drag,durationMs:400,verifyRegion:region})};
  assert.equal((await action(extended)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true,android_control_version:4});
  const v7=await admin.from("mcpos_devices").select("relay_version").eq("id",phone).single();assert.ifError(v7.error);assert.equal(v7.data.relay_version,7);
  const extendedResult=await action(extended);assert.notEqual(extendedResult.isError,true,JSON.stringify(extendedResult.content));
  const extendedId=JSON.parse(extendedResult.content[0].text).commandId;
  const extendedRow=await admin.from("mcpos_device_commands").select("payload").eq("id",extendedId).single();
  assert.ifError(extendedRow.error);assert.deepEqual(extendedRow.data.payload.steps,extended.steps);
  for(const args of [{...extended,steps:Array(31).fill(extended.steps[0])},{...extended,steps:[{...extended.steps[0],durationMs:250}]},{...extended,action:"batch",steps:Array(7).fill(drag)}]){
    assert.equal((await action(args)).isError,true,JSON.stringify(args));
  }
  const guardedRegion={...region,beforeColor:"#2299EE",afterColor:"#667788",minColorMatch:0.6,colorTolerance:50};
  const checkpointTap={x:0.2,y:0.9,beforeRegion:{...region,beforeColor:"#77BBDD"},afterRegion:{...region,afterColor:"#FFDD55"}};
  const fast={...visualBatch,fastMode:true,checkpointTap,steps:[{...drag,durationMs:200,verifyRegion:guardedRegion,alsoVerifyRegion:{...region,beforeColor:"#667788",afterColor:"#2299EE"}}]};
  assert.equal((await action(fast)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true,android_control_version:5});
  const v8=await admin.from("mcpos_devices").select("relay_version").eq("id",phone).single();assert.ifError(v8.error);assert.equal(v8.data.relay_version,8);
  const fastResult=await action(fast);assert.notEqual(fastResult.isError,true,JSON.stringify(fastResult.content));
  const fastId=JSON.parse(fastResult.content[0].text).commandId;
  const fastRow=await admin.from("mcpos_device_commands").select("payload").eq("id",fastId).single();
  assert.ifError(fastRow.error);assert.deepEqual(fastRow.data.payload.steps,fast.steps);assert.equal(fastRow.data.payload.fastMode,true);assert.deepEqual(fastRow.data.payload.checkpointTap,checkpointTap);
  for(const args of [{...fast,fastMode:false},{...fast,action:"batch"},{...fast,checkpointTap:{...checkpointTap,beforeRegion:region}},{...fast,steps:[{...fast.steps[0],alsoVerifyRegion:{...region,right:0.11}}]},{...fast,steps:[{...fast.steps[0],verifyRegion:{...region,beforeColor:"blue"}}]},{...fast,afterScreenshot:false}]){
    assert.equal((await action(args)).isError,true,JSON.stringify(args));
  }
  const letter={action:"key",key:"character",text:"a",packageName:"com.sec.android.app.sbrowser"};
  assert.equal((await action(letter)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:1,android_controls_enabled:true,android_control_version:6});
  const v9=await admin.from("mcpos_devices").select("relay_version").eq("id",phone).single();assert.ifError(v9.error);assert.equal(v9.data.relay_version,9);
  for(const args of [letter,{action:"key",key:"space",packageName:letter.packageName},{action:"key",key:"backspace",packageName:letter.packageName}]){
    const res=await action(args);assert.notEqual(res.isError,true,JSON.stringify(res.content));
    const id=JSON.parse(res.content[0].text).commandId;
    const q=await admin.from("mcpos_device_commands").select("command,payload").eq("id",id).single();
    assert.ifError(q.error);assert.equal(q.data.command,"input.keyboard.shortcut");assert.equal(q.data.payload.key,args.key);
    assert.equal(q.data.payload.package,letter.packageName);
    if(args.text)assert.equal(q.data.payload.text,args.text);
  }
  for(const args of [{...letter,text:"ab"},{...letter,text:" "},{...letter,packageName:pkg},{...letter,key:"space"}]){
    assert.equal((await action(args)).isError,true);
  }
  await beat({android_status_enabled:true,android_capture_version:0,android_controls_enabled:true,android_control_version:5});
  assert.equal((await action(fast)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:0,android_controls_enabled:true,android_control_version:4});
  assert.equal((await action(extended)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:0,android_controls_enabled:true,android_control_version:3});
  assert.equal((await action(observe)).isError,true);
  assert.equal((await action(visualBatch)).isError,true);
  await beat({android_status_enabled:true,android_capture_version:0,android_controls_enabled:true,android_control_version:2});
  assert.equal((await action(batch)).isError,true);
  const noCapture=await action({action:"tap",x:0.5,y:0.4});
  const noCaptureRow=await admin.from("mcpos_device_commands").select("payload").eq("id",JSON.parse(noCapture.content[0].text).commandId).single();
  assert.ifError(noCaptureRow.error);assert.equal(noCaptureRow.data.payload.after,false);
  await beat({android_status_enabled:true,android_capture_version:0,android_controls_enabled:false});
  assert.equal((await action({action:"snapshot"})).isError,true);
  await beat({android_status_enabled:false});
  assert.equal((await call("mcpos_request_desktop_status",{deviceId:phone})).isError,true);
  const p=await admin.from("mcpos_device_permissions").select("enabled").eq("device_id",phone).eq("capability","desktop.status").single();
  assert.ifError(p.error);assert.equal(p.data.enabled,false);
 }finally{await admin.auth.admin.deleteUser(uid);}
});
