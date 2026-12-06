// Bounded process-local abuse controls. Domain/session ACLs remain authoritative.
export function installSecurity(app) {
  const windows=new Map();
  const MAX_UPLOADS = 32, MAX_UPLOAD_BYTES = 128 * 1024 * 1024;
  let uploads = 0, uploadBytes = 0;
  const releaseUpload = (req) => {
    if (!req.mingalarUploadBytes) return;
    uploads = Math.max(0, uploads - 1);
    uploadBytes = Math.max(0, uploadBytes - req.mingalarUploadBytes);
    req.mingalarUploadBytes = 0;
  };
  app.addHook('onRequest', async (req, reply) => {
    if (req.method === 'POST' && req.url.startsWith('/v1/storage/')) {
      const est = Math.min(32 * 1024 * 1024, Math.max(4096, Number(req.headers['content-length'] || 0)));
      if (uploads >= MAX_UPLOADS || uploadBytes + est > MAX_UPLOAD_BYTES) return reply.code(503).send({ ok: false, code: 'UPLOAD_BUSY' });
      uploads++; uploadBytes += est; req.mingalarUploadBytes = est;
    }
  });
  app.addHook('onResponse', async (req) => releaseUpload(req));
  app.addHook('onRequestAbort', async (req) => releaseUpload(req));
  function allow(key,limit,period) {
    const now=Date.now();let w=windows.get(key);
    if(!w || now-w.at>=period){w={at:now,n:0};windows.set(key,w);}
    if(windows.size>20000)windows.delete(windows.keys().next().value);
    return ++w.n<=limit;
  }
  function refund(key) {
    const w=windows.get(key);
    if(w && w.n>0) w.n--;
  }
  app.addHook('preHandler',async(req,reply)=>{
    if(!req.url.startsWith('/v1/'))return;
    // Public OSM tiles/fonts are not anonymous account APIs. Give map pans a
    // separate bounded budget so a shared mobile-carrier IP cannot starve login.
    if(req.method==='GET'&&req.url.startsWith('/v1/geo/')) {
      if(!allow(`map-assets:${req.ip}`,1200,60000))return reply.code(429).header('Retry-After','60').send({ok:false,code:'MAP_RATE_LIMITED'});
      return;
    }
    let body=req.body;
    if(req.params.functionId && typeof body?.body==='string')try{body=JSON.parse(body.body);}catch{body={};}
    const action=String(body?.action||'').toUpperCase();
    if(['ISSUE_SESSION','PUBLIC_REGISTRATION_STATUS'].includes(action)) {
      const ipKey=`login-ip:${req.ip}`;
      const phoneKey=`login-phone:${String(body.phone||'').slice(0,50)}`;
      if(!allow(ipKey,300,900000) || !allow(phoneKey,10,900000))
        return reply.code(429).send({ok:false,code:'LOGIN_RATE_LIMITED',message:'Please wait before trying again'});
      if(action==='ISSUE_SESSION') {
        let refunded=false;
        req.mingalarRefundLogin=()=>{
          if(refunded)return;
          refunded=true;
          refund(ipKey);
          refund(phoneKey);
        };
      }
    } else if(['PUBLIC_CUSTOMER_REGISTER','PUBLIC_REGISTRATION_SUBMIT'].includes(action) && !allow(`register:${req.ip}`,10,3600000)) {
      return reply.code(429).send({ok:false,code:'REGISTRATION_RATE_LIMITED'});
    }
    if(!req.headers['x-callme-session'] && !req.headers.cookie && !allow(`anonymous:${req.ip}`,200,60000))
      return reply.code(429).send({ok:false,code:'RATE_LIMITED'});
  });
}
