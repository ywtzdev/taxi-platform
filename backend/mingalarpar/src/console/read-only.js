export function consolePublicPath(env=process.env){
 const value=env.CONSOLE_PUBLIC_PATH||'/console';
 if(!/^(?:\/[a-z0-9-]+)*\/console$/.test(value))throw Error('Invalid console public path');
 return value;
}
export function consoleCookieName(env=process.env){
 const value=env.CONSOLE_COOKIE_NAME||'callme_console';
 if(!/^[a-z][a-z0-9_]{0,63}$/.test(value))throw Error('Invalid console cookie name');
 return value;
}
export const readOnlyConsole=()=>process.env.CONSOLE_READ_ONLY==='true';
export function readOnlyRouteAllowed(method,url){
 const path=url.split('?')[0];
 if(method==='POST')return ['/console/api/login','/console/api/logout'].includes(path);
 return method==='GET'&&/^\/console\/api\/(?:me|overview|collections\/[A-Za-z0-9_-]+(?:\/documents(?:\/[A-Za-z0-9._-]+)?)?)$/.test(path);
}
export function redactConsoleValue(value){
 if(Array.isArray(value))return value.map(redactConsoleValue);
 if(value&&typeof value==='object')return Object.fromEntries(Object.entries(value).map(([key,item])=>
  [key,/passcode|password|token|secret|proof|deviceid/i.test(key)?'[redacted]':redactConsoleValue(item)]));
 return value;
}
