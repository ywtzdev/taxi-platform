'use strict';
(()=>{
 const base=new URL(document.currentScript.src).pathname.replace(/\/app\.js$/,'');
 const root=document.getElementById('dashboard');let generation=0,offset=0,total=0,collection='',search='',timer,controller;
 const element=(tag,text,cls)=>{const node=document.createElement(tag);if(text!==undefined)node.textContent=text;if(cls)node.className=cls;return node;};
 const button=(text,action)=>{const node=element('button',text);node.type='button';node.addEventListener('click',action);return node;};
 async function api(path,body,signal){
  const response=await fetch(base+'/api/'+path,{method:body?'POST':'GET',credentials:'same-origin',cache:'no-store',signal,
   headers:body?{'Content-Type':'application/json','X-Console':'1'}:{},body:body?JSON.stringify(body):undefined});
  const value=await response.json();if(!response.ok)throw Object.assign(Error(value.message||'Request failed'),{status:response.status});return value;
 }
 function login(){
  generation++;controller?.abort();root.replaceChildren();
  const form=element('form'),title=element('h1','Database Dashboard'),note=element('p','Read-only access. Account credentials and tokens are hidden.','muted');
  const label=element('label','Dashboard password'),input=element('input');input.type='password';input.autocomplete='current-password';input.required=true;label.append(input);
  const submit=element('button','Sign in');submit.type='submit';const error=element('p','','error');
  form.append(title,note,label,submit,error);root.append(form);
  form.addEventListener('submit',async event=>{event.preventDefault();submit.disabled=true;error.textContent='';try{await api('login',{password:input.value});input.value='';await dashboard();}catch(e){error.textContent=e.message;submit.disabled=false;}});input.focus();
 }
 async function dashboard(){
  try{
   const overview=await api('overview');root.replaceChildren();
   const header=element('header');header.append(element('h1',overview.databaseName||'Database Dashboard'),element('span','READ ONLY','badge'),button('Sign out',async()=>{try{await api('logout',{});}finally{login();}}));root.append(header);
   root.append(element('p',`${overview.collections.length} collections · ${(overview.databaseBytes/1048576).toFixed(1)} MiB · approximate overview counts; document results are paginated.`,'muted'));
   const panel=element('section',undefined,'panel'),toolbar=element('div',undefined,'toolbar'),select=element('select');select.setAttribute('aria-label','Collection');
   for(const item of overview.collections){const option=element('option',`${item.id} (~${item.rows})`);option.value=item.id;select.append(option);}
   if(!overview.collections.length){panel.append(element('p','No collections available.'));root.append(panel);return;}
   collection=overview.collections.some(x=>x.id===collection)?collection:overview.collections[0].id;select.value=collection;
   const input=element('input');input.placeholder='Search this collection';input.setAttribute('aria-label','Search collection');input.value=search;input.className='grow';
   const status=element('p','','muted'),error=element('p','','error'),table=element('div',undefined,'table-scroll'),pages=element('div',undefined,'toolbar');
   const previous=button('Previous',()=>{offset=Math.max(0,offset-25);load();}),next=button('Next',()=>{offset+=25;load();});pages.append(previous,next,status);
   toolbar.append(select,input,button('Refresh',()=>load()));panel.append(toolbar,error,table,pages);root.append(panel);
   const dialog=element('dialog'),detail=element('pre');dialog.append(button('Close',()=>dialog.close()),detail);root.append(dialog);
   async function load(){
    const current=++generation;controller?.abort();controller=new AbortController();error.textContent='';status.textContent='Loading…';previous.disabled=true;next.disabled=true;
    try{
     const data=await api('collections/'+encodeURIComponent(collection)+'/documents?limit=25&offset='+offset+'&search='+encodeURIComponent(search),undefined,controller.signal);
     if(current!==generation)return;total=data.total;table.replaceChildren();
     const rows=data.documents||[];const preferred=['$id','userId','name','role','status','phone','cost','timestamp'];
     const keys=[...new Set([...preferred.filter(k=>rows.some(row=>k in row)),...rows.flatMap(row=>Object.keys(row))])].filter(k=>!k.startsWith('$')||k==='$id').slice(0,9);
     const grid=element('table'),head=element('tr');for(const key of keys)head.append(element('th',key));grid.append(head);
     const body=element('tbody');for(const row of rows){const tr=element('tr');for(const key of keys){const value=row[key];tr.append(element('td',typeof value==='object'?JSON.stringify(value):String(value??'')));}tr.tabIndex=0;const open=()=>{detail.textContent=JSON.stringify(row,null,2);dialog.showModal();};tr.addEventListener('click',open);tr.addEventListener('keydown',e=>{if(e.key==='Enter')open();});body.append(tr);}grid.append(body);table.append(grid);
     if(!rows.length)table.append(element('p','No records found.'));
     status.textContent=`${offset+1}–${offset+rows.length} of ${total}${data.totalCapped?'+ (count capped)':''}`;previous.disabled=offset===0;next.disabled=rows.length<25||(!data.totalCapped&&offset+rows.length>=total);
    }catch(e){if(e.name==='AbortError'||current!==generation)return;if(e.status===401){login();return;}error.textContent=e.message;status.textContent='Unable to load';previous.disabled=offset===0;}
   }
   select.addEventListener('change',()=>{collection=select.value;offset=0;load();});
   input.addEventListener('input',()=>{search=input.value;offset=0;clearTimeout(timer);timer=setTimeout(load,180);});await load();
  }catch(e){if(e.status===401){login();return;}root.replaceChildren(element('p',e.message,'error'),button('Retry',dashboard));}
 }
 api('me').then(me=>me.authed?dashboard():login()).catch(()=>login());
})();
