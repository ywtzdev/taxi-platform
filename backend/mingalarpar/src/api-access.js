// Explicit primary API maintenance switch; account/session auth remains independent.
export async function publicApiAllowed(headers,{env=process.env}={}){return env.PUBLIC_API_ENABLED==='true';}
